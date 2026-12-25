package com.zl.d72.execution;

import com.zl.d72.execution.ExecutionEventRow;
import com.zl.d72.execution.ExecutionRow;
import com.zl.d72.execution.ExecutionRowGateway;
import com.zl.d72.execution.RowDigester;
import com.zl.d72.execution.WorkflowExecutionSettings;
import com.zl.d72.statemachine.ExecutionRecord;
import com.zl.d72.statemachine.StateMachineStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 状态机存储的<b>持久实现</b>（主件：{@code StateMachineStore} 的第二个适配器，
 * 与内存实现 {@code InMemoryStateMachineStore} 平替，引擎与测试件不改一行）。
 *
 * <p><b>本件的设计底线：零业务内存态（取舍 K-1）</b>。
 * 全类字段只有网关、参数与<b>计数器</b>——没有任何 {@code Map}、没有缓存、没有「最近一条」。
 * 这不是洁癖：持久层一旦顺手加个内存影子，就会出现「进程内读到 A、重启后读到 B」的双面账，
 * 而这类不一致只有在重启后才暴露，测试最难过、线上最难查。所有判定都必须现问网关，
 * 于是「重启后行为与重启前一致」由结构本身保证，而不是靠某个恢复用例碰巧覆盖到。</p>
 *
 * <p><b>三条语义与前代不同，且都是有意为之</b>：</p>
 * <ol>
 *   <li><b>整值 CAS 靠行指纹</b>（接口第 1 条的落库解法）。内存实现比的是整个对象引用，
 *       库里比不了对象，于是把整行内容压成规范串取 sha-256 前 16 位存进 {@code row_digest}，
 *       谓词写成 {@code record_id + version + row_digest} 三位一体（见 {@link RowDigester}）。
 *       这样既守住「版本相等但内容被并发改写也必须拒收」，又不违反本线既有红线
 *       「禁先查后改」——判定仍在一条语句内完成。</li>
 *   <li><b>去重无窗口</b>（取舍 K-2）。内存实现每记录只记最近 64 个事件标识（{@code MAX_EVENT_WINDOW}），
 *       出窗后不再识别为重复；本实现的判重键是库内 {@code uk(record_id, event_id)} 行，
 *       <b>永不淘汰</b>。因此「重复触发」的判定严于内存版：出窗后的重放在内存实现里会走
 *       「序号单调位」被拒，而在这里直接判 DUPLICATE。差异不是缺陷，但必须被用例点名锁定，
 *       否则下代换实现时语义会静默漂移——见 {@code DurableVsMemorySemanticsTest}。</li>
 *   <li><b>留痕有上限，且超限不阻断推进</b>（取舍 K-3）。超过 {@code maxEventRows} 后
 *       {@link #compareAndSwap} 仍然写记录行、只是不再写事件行。
 *       方向选择：状态推进是业务事实，留痕是排障辅助——
 *       不能因为一条链跑了上万步就把它卡死。留痕是否完整不靠额外列标记，
 *       而由「事件行数 &lt; 版本数＋1」这一<b>可现算的算术关系</b>自证（{@link #historyComplete}），
 *       省一列就少一处会被人改坏的地方。</li>
 * </ol>
 *
 * <p><b>撕裂写入的方向</b>（{@link #history} 里的 {@code seq > version} 过滤即为此而设）：
 * 文件通道一次写两行（事件行先、记录行后），进程在中间崩掉会留下「事件已记、记录未推进」。
 * 本实现把这类超前事件<b>排除在快照序列之外</b>，而不是把它算进历史——
 * 于是该次推进在重启后表现为「没发生过」，同一事件标识重放时因去重位已存在判 DUPLICATE，
 * 版本停在原地。<b>宁可丢一次推进，不可推两次</b>：丢一次可由上层重新提交，
 * 双推进会让终态与审计彻底对不上且不可回退。</p>
 *
 * <p><b>不接入主链</b>：本代只交付存储层本身与两个适配器，
 * {@code ApprovalFlowLedger} 与编排主链继续用内存实现（接入需另轮授权，任务书 Q3）。
 * 因此本类当前没有生产调用方，属「已可装配但尚未接线」状态，非漏接线。</p>
 *
 * <p>记忆简语：不记内存账；版本锁第几版，指纹锁是不是这版；留痕满了先保推进。</p>
 */
public final class DurableStateMachineStore implements StateMachineStore {

    private final ExecutionRowGateway gateway;
    private final WorkflowExecutionSettings settings;

    /** 登记成功次数。 */
    private final AtomicLong registerSuccessCount = new AtomicLong();
    /** 登记撞重次数（重复触发第一道）。 */
    private final AtomicLong registerDuplicateCount = new AtomicLong();
    /** CAS 生效次数。 */
    private final AtomicLong casSuccessCount = new AtomicLong();
    /** CAS 冲突次数（并发抢先）。 */
    private final AtomicLong casConflictCount = new AtomicLong();
    /** 去重命中次数（重复事件）。 */
    private final AtomicLong duplicateEventHitCount = new AtomicLong();
    /** 留痕超限次数（不再写事件行的推进次数）。 */
    private final AtomicLong historyTruncationCount = new AtomicLong();
    /** 因指纹失配被拒的行数（读侧不可信行）。 */
    private final AtomicLong untrustedRowRejectCount = new AtomicLong();
    /** 规范串超警戒线的次数（结构异常告警，不阻断）。 */
    private final AtomicLong canonicalOverLimitCount = new AtomicLong();

    /**
     * @param gateway  行网关（真库或文件通道）
     * @param settings 已校验的运行参数
     */
    public DurableStateMachineStore(ExecutionRowGateway gateway, WorkflowExecutionSettings settings) {
        this.gateway = Objects.requireNonNull(gateway, "gateway 不可为空");
        this.settings = Objects.requireNonNull(settings, "settings 不可为空");
    }

    @Override
    public Optional<ExecutionRecord> find(String recordId) {
        requireRecordId(recordId);
        ExecutionRow row = gateway.findRow(recordId);
        if (row == null) {
            return Optional.empty();
        }
        return Optional.of(trusted(row).toRecord());
    }

    @Override
    public boolean register(ExecutionRecord initial) {
        Objects.requireNonNull(initial, "initial 不可为空");
        if (initial.version() != 0L) {
            throw new IllegalArgumentException("register 只接受版本 0 的记录，实为 v" + initial.version());
        }
        ExecutionRow row = ExecutionRow.of(initial);
        ExecutionEventRow registerEvent = ExecutionEventRow.ofRegister(initial);
        boolean ok = gateway.insertRow(row, registerEvent);
        if (ok) {
            registerSuccessCount.incrementAndGet();
        } else {
            registerDuplicateCount.incrementAndGet();
        }
        return ok;
    }

    @Override
    public boolean compareAndSwap(ExecutionRecord expected, ExecutionRecord next, String newEventId) {
        Objects.requireNonNull(expected, "expected 不可为空");
        Objects.requireNonNull(next, "next 不可为空");
        if (!expected.recordId().equals(next.recordId())) {
            throw new IllegalArgumentException("CAS 两端必须同记录: " + expected.recordId() + " vs " + next.recordId());
        }
        if (next.version() != expected.version() + 1L) {
            throw new IllegalArgumentException("CAS 版本须严格 +1，实为 v" + expected.version()
                    + " -> v" + next.version());
        }
        ExecutionRow expectedRow = ExecutionRow.of(expected);
        ExecutionRow nextRow = ExecutionRow.of(next);
        ExecutionEventRow event = newEventId == null ? null : ExecutionEventRow.ofAdvance(next);
        if (event != null && gateway.countEvents(next.recordId()) >= settings.maxEventRows()) {
            // 留痕超限：推进照写，事件行不再追加（方向选择见类注 K-3）
            event = null;
            historyTruncationCount.incrementAndGet();
        }
        boolean ok = gateway.applyCas(expectedRow, nextRow, event);
        if (ok) {
            casSuccessCount.incrementAndGet();
        } else {
            casConflictCount.incrementAndGet();
        }
        return ok;
    }

    @Override
    public boolean isEventApplied(String recordId, String eventId) {
        requireRecordId(recordId);
        if (eventId == null || eventId.isBlank()) {
            // 无标识即无从判重；本代把它当「不是重复」交回引擎（引擎侧已保证真实事件标识非空）
            return false;
        }
        boolean applied = gateway.findEvent(recordId, eventId.trim()) != null;
        if (applied) {
            duplicateEventHitCount.incrementAndGet();
        }
        return applied;
    }

    @Override
    public List<ExecutionRecord> history(String recordId) {
        requireRecordId(recordId);
        ExecutionRow row = gateway.findRow(recordId);
        if (row == null) {
            return Collections.emptyList();
        }
        ExecutionRow trusted = trusted(row);
        List<ExecutionEventRow> events = gateway.listEvents(recordId, settings.historyReadLimit());
        List<ExecutionRecord> out = new ArrayList<>(events.size());
        for (ExecutionEventRow event : events) {
            if (event.version() > trusted.version()) {
                // 超前事件＝撕裂写入的残行，不进快照序列（语义见类注「撕裂写入的方向」）
                continue;
            }
            out.add(event.toSnapshot(trusted.runId()));
        }
        return Collections.unmodifiableList(out);
    }

    @Override
    public int size() {
        return gateway.countRows();
    }

    /**
     * 该记录的留痕是否完整（自证式判定，不依赖额外标记列）。
     *
     * @return {@code true}＝每一步都有事件行可重建；{@code false}＝曾发生超限截断或发生过撕裂
     */
    public boolean historyComplete(String recordId) {
        requireRecordId(recordId);
        ExecutionRow row = gateway.findRow(recordId);
        if (row == null) {
            return false;
        }
        ExecutionRow trusted = trusted(row);
        return gateway.countEvents(recordId) >= trusted.version() + 1L;
    }

    /** 未完成（非终态）记录，供恢复扫描（按标识稳定升序，两次扫描可逐行对账）。 */
    public List<ExecutionRow> unfinishedRows() {
        return gateway.findUnfinishedRows(settings.unfinishedScanLimit());
    }

    /** 本存储所在通道名（进日志与证据表）。 */
    public String layerName() {
        return gateway.layerName();
    }

    /** 生效参数（只读回显，便于证据件核对）。 */
    public WorkflowExecutionSettings settings() {
        return settings;
    }

    /** 登记成功次数。 */
    public long registerSuccessCount() {
        return registerSuccessCount.get();
    }

    /** 登记撞重次数。 */
    public long registerDuplicateCount() {
        return registerDuplicateCount.get();
    }

    /** CAS 生效次数（与内存实现同名，便于两套实现同尺对照）。 */
    public long casSuccessCount() {
        return casSuccessCount.get();
    }

    /** CAS 冲突次数。 */
    public long casConflictCount() {
        return casConflictCount.get();
    }

    /** 去重命中次数。 */
    public long duplicateEventHitCount() {
        return duplicateEventHitCount.get();
    }

    /** 留痕超限次数。 */
    public long historyTruncationCount() {
        return historyTruncationCount.get();
    }

    /** 因指纹失配被拒的次数。 */
    public long untrustedRowRejectCount() {
        return untrustedRowRejectCount.get();
    }

    /** 规范串超警戒线次数（只观测，不改变行为）。 */
    public long canonicalOverLimitCount() {
        return canonicalOverLimitCount.get();
    }

    /** 计数器总览（一行文本，供证据件与演示输出直接打印）。 */
    public String describeCounters() {
        return "layer=" + gateway.layerName()
                + ", register=" + registerSuccessCount.get() + "/" + registerDuplicateCount.get()
                + ", cas=" + casSuccessCount.get() + "/" + casConflictCount.get()
                + ", dedupHit=" + duplicateEventHitCount.get()
                + ", truncated=" + historyTruncationCount.get()
                + ", untrusted=" + untrustedRowRejectCount.get()
                + ", overLimit=" + canonicalOverLimitCount.get()
                + ", rows=" + gateway.countRows();
    }

    /** 该记录的事件行数（含登记行；用例与演示直接核对留痕量）。 */
    public int countEventsFor(String recordId) {
        requireRecordId(recordId);
        return gateway.countEvents(recordId);
    }

    private ExecutionRow trusted(ExecutionRow row) {
        if (!RowDigester.matches(row)) {
            untrustedRowRejectCount.incrementAndGet();
            throw new ExecutionRowUnavailableException(ExecutionRowUnavailableException.Reason.ROW_CORRUPT,
                    row.recordId(),
                    "行指纹与内容不自洽（疑被绕过写侧改过任一列，或跨代规范串口径漂移），禁当正常记录返回", null);
        }
        if (RowDigester.canonicalBytes(row) > RowDigester.CANONICAL_WARN_LIMIT) {
            canonicalOverLimitCount.incrementAndGet();
        }
        return row;
    }

    private static void requireRecordId(String recordId) {
        if (recordId == null || recordId.isBlank()) {
            throw new IllegalArgumentException("recordId 不可为空（空标识既不是「没有」也不是「全部」）");
        }
    }
}
