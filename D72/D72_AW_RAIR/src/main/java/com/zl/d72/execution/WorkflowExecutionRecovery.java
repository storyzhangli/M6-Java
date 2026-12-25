package com.zl.d72.execution;

import com.zl.d72.execution.ExecutionRow;
import com.zl.d72.execution.ExecutionRowGateway;
import com.zl.d72.execution.RecoveryDisposition;
import com.zl.d72.execution.RecoveryPlan;
import com.zl.d72.execution.RowDigester;
import com.zl.d72.execution.WorkflowExecutionSettings;
import com.zl.d72.statemachine.StateEvent;
import com.zl.d72.statemachine.WorkflowStateMachine;
import com.zl.d72.workflow.WorkflowStatus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * 工作流执行<b>恢复层</b>（主件：重启后「能不能继续、从哪儿继续」的唯一判定者）。
 *
 * <p><b>它只读不写</b>（除调用引擎既有 {@code submit} 外，不产生任何直接写库动作）。
 * 这条纪律不是风格问题：恢复流程一旦自带写路径，就会出现「判定说不能继续但已经写了一行」的错位，
 * 而恢复现场恰恰是最需要保持原样的时刻。所有写入一律交回 {@link WorkflowStateMachine}，
 * 由它经存储层走同一条 CAS 谓词——重复触发因此与正常路径同判（{@code DUPLICATE}）。</p>
 *
 * <p><b>判定顺序（{@link #inspect} 严格执行，八个处置值互斥由此而来）</b>：</p>
 * <ol>
 *   <li>取行；无行 → {@link RecoveryDisposition#ABSENT}（空不等于失败，也不触发任何写入）；</li>
 *   <li>行不可信（指纹失配或取值越域）→ {@link RecoveryDisposition#ROW_CORRUPT}；
 *       这一步必须<b>早于</b>任何按字段的判断：一个被改过 {@code row_digest} 的行，
 *       它的 {@code version} 与 {@code status} 都不可信，按它们判定等于用假现场做决定；</li>
 *   <li>终态 → {@link RecoveryDisposition#ALREADY_TERMINAL}；</li>
 *   <li>待人工 → {@link RecoveryDisposition#NEEDS_HUMAN}；</li>
 *   <li>留痕不完整（事件行数 &lt; 版本数＋1）→ {@link RecoveryDisposition#DIVERGENT_EVENT_MISSING}；</li>
 *   <li>超新鲜度边界 → {@link RecoveryDisposition#STALE_EXPIRED}；</li>
 *   <li>版本 0 → {@link RecoveryDisposition#FRESH_START}；否则 → {@link RecoveryDisposition#RESUMABLE_FROM_VERSION}。</li>
 * </ol>
 *
 * <p><b>顺序里两处刻意排法</b>：① 留痕检查排在陈旧检查之前——
 * 一条既缺留痕又过期的记录，先报「缺留痕」，因为那是数据问题，过期只是时间问题，
 * 数据问题必须优先被看见；② 待人工排在留痕检查之前——
 * 停在 {@code AWAITING_APPROVAL} 的链即使留痕不全也不该自动推进，报「缺留痕」反而会误导处置人
 * 去修数据而不是去找审批人。</p>
 *
 * <p><b>时钟一律注入</b>（{@link LongSupplier}）：年龄由「注入时钟 − 行的 {@code epochSecond}」现算，
 * 与引擎「禁自取时钟、否则重放不可复现」同纪律。测试里给固定时钟即可稳定复现陈旧分支。</p>
 *
 * <p>记忆简语：先问可信，再问是不是该停；缺脚印不动手，过期只报告。</p>
 */
public final class WorkflowExecutionRecovery {

    private final ExecutionRowGateway gateway;
    private final WorkflowExecutionSettings settings;
    private final LongSupplier clockSeconds;

    /**
     * @param gateway      行网关（与存储层用同一实例，保证读到的就是推进时读的）
     * @param settings     已校验的运行参数（取扫描上限与新鲜度边界）
     * @param clockSeconds 秒级时钟提供者，禁在类内自取系统时间
     */
    public WorkflowExecutionRecovery(ExecutionRowGateway gateway, WorkflowExecutionSettings settings,
                                     LongSupplier clockSeconds) {
        this.gateway = Objects.requireNonNull(gateway, "gateway 不可为空");
        this.settings = Objects.requireNonNull(settings, "settings 不可为空");
        this.clockSeconds = Objects.requireNonNull(clockSeconds, "clockSeconds 不可为空（时钟须注入）");
    }

    /**
     * 判定单条记录的恢复处置。
     *
     * @param recordId 记录标识
     * @return 恢复计划（永不抛「不存在」，不存在也是一种判定）
     */
    public RecoveryPlan inspect(String recordId) {
        if (recordId == null || recordId.isBlank()) {
            throw new IllegalArgumentException("recordId 不可为空");
        }
        ExecutionRow row;
        try {
            row = gateway.findRow(recordId);
        } catch (ExecutionRowUnavailableException ex) {
            // 读侧的形状与可信性问题就地翻译成处置值，禁让它冒泡成「扫描中断」
            if (ex.reason() == ExecutionRowUnavailableException.Reason.ROW_CORRUPT
                    || ex.reason() == ExecutionRowUnavailableException.Reason.SHAPE_VIOLATION) {
                return new RecoveryPlan(recordId, RecoveryDisposition.ROW_CORRUPT, RecoveryPlan.NOT_APPLICABLE,
                        null, null, RecoveryPlan.NOT_APPLICABLE, 0L, "行不可信：" + ex.reason().name());
            }
            throw ex;
        }
        if (row == null) {
            return RecoveryPlan.absent(recordId, "库内无该记录");
        }
        if (!RowDigester.matches(row)) {
            return RecoveryPlan.of(row, RecoveryDisposition.ROW_CORRUPT, ageOf(row), countEvents(row),
                    "行指纹与内容不自洽，禁按现场字段判定");
        }
        long age = ageOf(row);
        if (row.terminal()) {
            return RecoveryPlan.of(row, RecoveryDisposition.ALREADY_TERMINAL, age, countEvents(row),
                    "已终态，恢复动作只核对不推进");
        }
        if (row.awaitingHuman()) {
            return RecoveryPlan.of(row, RecoveryDisposition.NEEDS_HUMAN, age, countEvents(row),
                    "停在待人工态，须由人工裁决推进");
        }
        long events = countEvents(row);
        if (events < row.version() + 1L) {
            return RecoveryPlan.of(row, RecoveryDisposition.DIVERGENT_EVENT_MISSING, age, events,
                    "留痕行数不足以重建到 v" + row.version());
        }
        if (age > settings.staleAfterSeconds()) {
            return RecoveryPlan.of(row, RecoveryDisposition.STALE_EXPIRED, age, events,
                    "超新鲜度边界，禁静默复活");
        }
        if (row.version() == 0L) {
            return RecoveryPlan.of(row, RecoveryDisposition.FRESH_START, age, events,
                    "登记后尚未推进，按新链提交首事件");
        }
        return RecoveryPlan.of(row, RecoveryDisposition.RESUMABLE_FROM_VERSION, age, events,
                "自 v" + row.version() + " 继续");
    }

    /**
     * 批量扫描未完成记录。
     *
     * <p>结果按标识稳定升序（排序键由网关给出），因此两次扫描可逐行对账；
     * 单条判定抛出的「不可用」异常<b>不吞</b>——一批记录里有一条读不了，
     * 让整批失败比悄悄少返回一条更符合排障预期（少返回会被当成「没有未完成」）。</p>
     */
    public List<RecoveryPlan> scanUnfinished() {
        List<ExecutionRow> rows = gateway.findUnfinishedRows(settings.unfinishedScanLimit());
        List<RecoveryPlan> out = new ArrayList<>(rows.size());
        for (ExecutionRow row : rows) {
            out.add(inspect(row.recordId()));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * 扫描并只回需要关注（缺留痕／行不可信／陈旧）的记录。
     *
     * <p>演示与告警用这一条即可，不必自己过滤——过滤口径（哪些算「需要关注」）
     * 集中写在 {@link RecoveryDisposition#needsAttention()} 里，禁各处另立判据。</p>
     */
    public List<RecoveryPlan> scanAttentionNeeded() {
        List<RecoveryPlan> out = new ArrayList<>();
        for (RecoveryPlan plan : scanUnfinished()) {
            if (plan.needsAttention()) {
                out.add(plan);
            }
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * 恢复后<b>续投</b>一个待生效事件（唯一会触到引擎的入口）。
     *
     * <p>非可恢复处置直接返回空且<b>不碰机器</b>——这就是「不自动推进」的工程表达。
     * 若 {@code pendingEvent.eventId()} 已是记录的可追溯位（{@code lastEventId}），
     * 说明该事件上次已生效、只是现场丢了，本次由存储层判 {@code DUPLICATE}、版本不变，
     * 因此<b>重复恢复是安全的</b>，不需要调用方先自查。</p>
     *
     * @param machine      绑定了持久存储的状态机
     * @param recordId     记录标识
     * @param pendingEvent 待生效事件；{@code null}＝只判定不推进
     * @return 引擎提交结果；未推进（不可恢复或未给事件）时为 {@link Optional#empty()}
     */
    public Optional<WorkflowStateMachine.SubmitResult> restore(WorkflowStateMachine machine, String recordId,
                                                               StateEvent pendingEvent) {
        Objects.requireNonNull(machine, "machine 不可为空");
        RecoveryPlan plan = inspect(recordId);
        if (!plan.resumable() || pendingEvent == null) {
            return Optional.empty();
        }
        return Optional.of(machine.submit(recordId, pendingEvent));
    }

    /** 记录的链态（不存在或不可信时返回空，供调用方打印现场）。 */
    public Optional<WorkflowStatus> statusOf(String recordId) {
        ExecutionRow row = gateway.findRow(recordId);
        return row == null ? Optional.empty() : Optional.of(row.status());
    }

    /** 本层所在通道名。 */
    public String layerName() {
        return gateway.layerName();
    }

    /** 恢复层参数（证据件核对用）。 */
    public WorkflowExecutionSettings settings() {
        return settings;
    }

    private long ageOf(ExecutionRow row) {
        long now = clockSeconds.getAsLong();
        long age = now - row.epochSecond();
        // 时钟回拨或库里时刻在未来：负数不解释为「零秒前」，原样给负值并由上层判定，禁取绝对值掩盖
        return age;
    }

    private long countEvents(ExecutionRow row) {
        return gateway.countEvents(row.recordId());
    }
}
