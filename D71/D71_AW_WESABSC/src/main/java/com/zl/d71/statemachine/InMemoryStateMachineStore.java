package com.zl.d71.statemachine;

import com.zl.d71.statemachine.ExecutionRecord;
import com.zl.d71.statemachine.StateMachineStore;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link StateMachineStore} 的<b>内存实现</b>（本代唯一实现；落库属 DDL 授权范围外）。
 *
 * <p>CAS 用 {@code ConcurrentHashMap.compute(key, fn)} 落地：同一 key 的 {@code fn} 串行执行，
 * 因此「比较版本—写入新值—登记事件标识」三步在实现内部是<b>一个原子步骤</b>，
 * 不存在写了两遍或去重位漏登的中间态。这是接口第 3 条约定的唯一实现点。</p>
 *
 * <p>与 {@code DeviceIssueWorkflow} 的迁入实例登记（进程内 {@code LinkedHashMap}＋上限 512）
 * 刻意<b>不共用</b>：那份登记无并发保护、按插入序淘汰，语义是「同键重放对账」；
 * 本实现语义是「版本化状态机存储」。把两种语义混进一个容器，会让淘汰规则同时承担两套契约，
 * 任一侧改动都可能悄悄破坏另一侧（本代 {@code ConcurrentUpdateCasTest} 锁的是本实现）。</p>
 */
public final class InMemoryStateMachineStore implements StateMachineStore {

    /** 单记录去重窗口（超出后旧事件标识不再被识别为重复，见接口 {@code isEventApplied} 注）。 */
    public static final int MAX_EVENT_WINDOW = 64;

    /** 单记录留痕窗口（版本快照条数上限；本链合法路径最长 3 步，64 已远超实际需要）。 */
    public static final int MAX_HISTORY_WINDOW = 64;

    /** 记录槽：状态记录＋该记录已生效的事件标识窗口（两者必须同步更新，故同槽）。 */
    private static final class Slot {
        private final ExecutionRecord record;
        private final ArrayDeque<String> eventIds;
        private final ArrayDeque<ExecutionRecord> history;

        private Slot(ExecutionRecord record, ArrayDeque<String> eventIds) {
            this(record, eventIds, new ArrayDeque<>());
        }

        private Slot(ExecutionRecord record, ArrayDeque<String> eventIds,
                     ArrayDeque<ExecutionRecord> history) {
            this.record = record;
            this.eventIds = eventIds;
            this.history = history;
        }
    }

    private final ConcurrentHashMap<String, Slot> slots = new ConcurrentHashMap<>();
    private final AtomicInteger casSuccess = new AtomicInteger();
    private final AtomicInteger casConflict = new AtomicInteger();

    /** 校验入参后写入初始记录；标识已存在则返回 {@code false}（重复登记）。 */
    @Override
    public boolean register(ExecutionRecord initial) {
        Objects.requireNonNull(initial, "initial");
        if (initial.version() != 0L) {
            throw new IllegalArgumentException("register 只接受版本 0 的记录，实为 v" + initial.version());
        }
        ArrayDeque<ExecutionRecord> seeded = new ArrayDeque<>(4);
        // 留痕自 v0 起算：排障时能看到「登记」这一格，而不是从第一次推进才开始有痕
        seeded.addLast(initial);
        Slot fresh = new Slot(initial, new ArrayDeque<>(), seeded);
        return slots.putIfAbsent(initial.recordId(), fresh) == null;
    }

    /** 读取；不存在返回空（空不等于失败）。 */
    @Override
    public Optional<ExecutionRecord> find(String recordId) {
        if (recordId == null) {
            return Optional.empty();
        }
        Slot slot = slots.get(recordId);
        return slot == null ? Optional.empty() : Optional.of(slot.record);
    }

    /**
     * 版本条件写。
     *
     * <p>比较基准是 {@code expected.version()}（乐观锁位）；{@code next} 的版本必须恰为
     * {@code expected.version() + 1}，否则本方法直接抛异常——版本跳号意味着引擎之外的写入路径存在，
     * 这属于装配缺陷，不该被静默当成并发冲突吞掉。</p>
     */
    @Override
    public boolean compareAndSwap(ExecutionRecord expected, ExecutionRecord next, String newEventId) {
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(next, "next");
        if (!expected.recordId().equals(next.recordId())) {
            throw new IllegalArgumentException("CAS 两侧 recordId 不一致");
        }
        if (next.version() != expected.version() + 1L) {
            throw new IllegalArgumentException("CAS 版本必须 +1：expected v" + expected.version()
                    + " next v" + next.version());
        }
        boolean[] written = new boolean[1];
        slots.compute(expected.recordId(), (key, current) -> {
            if (current == null || current.record.version() != expected.version()) {
                return current;
            }
            ArrayDeque<String> ids = new ArrayDeque<>(current.eventIds);
            if (newEventId != null && !newEventId.isBlank()) {
                ids.addLast(newEventId.trim());
                while (ids.size() > MAX_EVENT_WINDOW) {
                    ids.removeFirst();
                }
            }
            // 留痕与记录同槽更新：生效一次追加一条，淘汰最旧，保证「重放不增痕」可被断言
            ArrayDeque<ExecutionRecord> hist = new ArrayDeque<>(current.history);
            hist.addLast(next);
            while (hist.size() > MAX_HISTORY_WINDOW) {
                hist.removeFirst();
            }
            written[0] = true;
            return new Slot(next, ids, hist);
        });
        if (written[0]) {
            casSuccess.incrementAndGet();
        } else {
            casConflict.incrementAndGet();
        }
        return written[0];
    }

    /** 去重位读侧（无锁读；读到的窗口状态至多滞后一次生效写入，方向保守：宁可多判重放）。 */
    @Override
    public boolean isEventApplied(String recordId, String eventId) {
        if (recordId == null || eventId == null || eventId.isBlank()) {
            return false;
        }
        Slot slot = slots.get(recordId);
        if (slot == null) {
            return false;
        }
        for (String applied : slot.eventIds) {
            if (applied.equals(eventId.trim())) {
                return true;
            }
        }
        return false;
    }

    /** 记录条数。 */
    @Override
    public int size() {
        return slots.size();
    }

    /** CAS 成功次数（供测试断言「确实发生过竞争」，而非只看最终态）。 */
    public int casSuccessCount() {
        return casSuccess.get();
    }

    /** CAS 失败（版本冲突）次数。 */
    public int casConflictCount() {
        return casConflict.get();
    }

    /** 留痕读侧（版本升序；记录不存在返回空列表，空不等于失败）。 */
    @Override
    public List<ExecutionRecord> history(String recordId) {
        if (recordId == null) {
            return List.of();
        }
        Slot slot = slots.get(recordId);
        if (slot == null) {
            return List.of();
        }
        return List.copyOf(slot.history);
    }

    /** 全部记录的当前链态快照（按 recordId 字典序，导出与核对用，不含任何正文）。 */
    public List<String> describeAll() {
        List<String> lines = new ArrayList<>(slots.size());
        List<String> ids = new ArrayList<>(slots.keySet());
        ids.sort(null);
        for (String id : ids) {
            Slot slot = slots.get(id);
            if (slot != null) {
                lines.add(slot.record.toString());
            }
        }
        return lines;
    }
}
