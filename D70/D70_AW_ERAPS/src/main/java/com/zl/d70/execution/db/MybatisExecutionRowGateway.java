package com.zl.d70.execution.db;

import com.zl.d70.execution.ExecutionEventRow;
import com.zl.d70.execution.ExecutionErrorFields;
import com.zl.d70.execution.ExecutionRow;
import com.zl.d70.execution.ExecutionRowGateway;
import com.zl.d70.execution.ExecutionRowUnavailableException;
import com.zl.d70.execution.RowDigester;
import com.zl.d70.statemachine.StateErrorKind;
import com.zl.d70.workflow.NodeOutcome;
import com.zl.d70.workflow.WorkflowNode;
import com.zl.d70.workflow.WorkflowStatus;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.NoTransactionException;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 真库行网关（本代 D70 新增：{@code one_workflow_execution} ＋ 事件表的 MyBatis 适配器）。
 *
 * <p><b>与前代 {@code MybatisTicketDraftStore} 同范式</b>：{@code @Repository} ＋ 构造注入 mapper ＋
 * 「先写、撞键、回查胜出者」处理并发首写。本件把该范式从「一行一写」扩到
 * 「一次生效写两表两行」，因此加了 {@code @Transactional}——
 * 这是需求「复用既有数据库、不默认引入队列」的直接后果：
 * 原子性必须由<b>已有</b>的事务能力给，而不是靠一条消息队列把两次写串起来。</p>
 *
 * <p><b>本件刻意不含任何判定逻辑</b>：去重、留痕上限、整值条件、恢复处置全在
 * {@code DurableStateMachineStore} 与 {@code WorkflowExecutionRecovery} 里；
 * 本件只做「行 ↔ 列」的翻译与「一条 UPDATE 谓词」的执行。理由很实际：
 * 判定若能落在 SQL 里，同一规则就会有两个实现（Java 一份、SQL 一份），
 * 而 SQL 那份在单测里根本跑不到（没有库），不一致只在真库上暴露。</p>
 *
 * <p><b>异常翻译纪律</b>（接口第 3 条）：库层失败一律翻成
 * {@link ExecutionRowUnavailableException}，并区分两种方向——</p>
 * <ul>
 *   <li>{@code DuplicateKeyException} 在 {@link #insertRow} 里是<b>正常业务结果</b>（重复登记），
 *       回查后返回 {@code false}，<b>不翻异常</b>；</li>
 *   <li>其余 {@code DataAccessException}（表不存在、连接断、权限、方言不兼容）翻成不可用异常，
 *       让上层能分辨「没有这条记录」与「查不了」——把它返回成空会导致重跑真实存在的链。</li>
 * </ul>
 *
 * <p><b>本代的运行前置</b>：两表已在授权轮（任务书 Q1，2026-12-23）按
 * {@code db/schema-one-workflow-execution.sql} 建于本机 {@code ai_db}，列面与索引面实证见
 * {@code docs/evidence/D70/D70-真库建表与列面实证.md}。真库行为用例是
 * {@code src/test/java/com/zl/d70/execution/MybatisGatewayExecutionTest}（17 项），
 * 带环境开关 {@code D70_DB_IT=true} 才执行——常规回归里本件仍整类跳过，
 * 单测一律走文件通道 {@code FileExecutionRowGateway}（库不可达时禁把「没库」写成「代码错」）。</p>
 */
@Repository
public class MybatisExecutionRowGateway implements ExecutionRowGateway {

    /** 通道名。 */
    public static final String LAYER = "REAL_DB";

    private final OneWorkflowExecutionMapper rowMapper;
    private final OneWorkflowExecutionEventMapper eventMapper;

    /**
     * @param rowMapper   记录行映射接口
     * @param eventMapper 事件行映射接口
     */
    public MybatisExecutionRowGateway(OneWorkflowExecutionMapper rowMapper,
                                      OneWorkflowExecutionEventMapper eventMapper) {
        this.rowMapper = rowMapper;
        this.eventMapper = eventMapper;
    }

    @Override
    public ExecutionRow findRow(String recordId) {
        try {
            return toRow(rowMapper.selectByRecordId(recordId));
        } catch (ExecutionRowUnavailableException | IllegalArgumentException ex) {
            throw ex;
        } catch (DataAccessException ex) {
            throw unavailable(recordId, ex);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean insertRow(ExecutionRow initial, ExecutionEventRow registerEvent) {
        if (initial == null || registerEvent == null) {
            throw new IllegalArgumentException("登记写入需要记录行与登记事件行同时给出");
        }
        if (!initial.recordId().equals(registerEvent.recordId())) {
            throw new IllegalArgumentException("记录行与登记事件行标识不一致，拒写");
        }
        try {
            rowMapper.insertRow(toPo(initial));
        } catch (DuplicateKeyException concurrentCreate) {
            // 重复登记：回查胜出者，让调用方按既有记录走幂等分支（前代同范式）
            ExecutionRow winner = toRow(rowMapper.selectByRecordId(initial.recordId()));
            if (winner == null) {
                throw new ExecutionRowUnavailableException(ExecutionRowUnavailableException.Reason.WRITE_CONFLICT,
                        initial.recordId(), "撞重键但回查无行（疑同事务内被删），拒绝静默当重复", concurrentCreate);
            }
            return false;
        } catch (DataAccessException ex) {
            throw unavailable(initial.recordId(), ex);
        }
        try {
            eventMapper.insertEvent(toEventPo(registerEvent));
        } catch (DuplicateKeyException alreadyThere) {
            return false;
        } catch (DataAccessException ex) {
            throw unavailable(registerEvent.recordId(), ex);
        }
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean applyCas(ExecutionRow expected, ExecutionRow next, ExecutionEventRow event) {
        if (expected == null || next == null) {
            throw new IllegalArgumentException("CAS 两端不可为空");
        }
        if (!RowDigester.matches(expected)) {
            // 基准行自身指纹与内容不符＝有人绕过写侧改过列。此时 WHERE 仍可能命中
            // （库里存的就是那串旧指纹），整值锁会误判「没人动过」，必须在入口拒掉。
            // 注意这不是「先查后改」的锁：锁依旧是下面那条三条件 WHERE，本步只是拒绝脏基准。
            throw new ExecutionRowUnavailableException(ExecutionRowUnavailableException.Reason.ROW_CORRUPT,
                    expected.recordId(), "CAS 基准行指纹与内容不自洽，拒绝作为基准", null);
        }
        if (event != null && !event.recordId().equals(next.recordId())) {
            throw new IllegalArgumentException("事件行与记录行标识不一致，拒写");
        }
        try {
            if (event != null) {
                // 事件行先写（与文件通道同方向）：它的唯一键就是去重位。
                // 撞键＝这次推进上次已生效过，什么都没改动，直接判冲突。
                eventMapper.insertEvent(toEventPo(event));
            }
        } catch (DuplicateKeyException repeated) {
            return false;
        } catch (DataAccessException ex) {
            throw unavailable(next.recordId(), ex);
        }
        int affected;
        try {
            affected = rowMapper.casUpdate(toPo(next), expected.recordId(), expected.version(),
                    expected.rowDigest());
        } catch (DataAccessException ex) {
            markRollbackOnly();
            throw unavailable(expected.recordId(), ex);
        }
        if (affected != 1) {
            // 整值条件不符或版本被抢。事务在（容器内）时事件行一起回滚，库里不留痕迹；
            // 事务不在（单测直连 mapper）时会留下「有脚印、位置没动」的残行——
            // 这个方向与文件通道的撕裂语义<b>刻意一致</b>：重放同一标识判 DUPLICATE、版本不动，
            // 收敛为「这次没发生过」，绝不出现双推进。
            markRollbackOnly();
            return false;
        }
        return true;
    }

    /**
     * 显式标记回滚（保留返回值语义：冲突要回滚数据，但接口约定是返回 {@code false} 而不是抛）。
     *
     * <p>无事务上下文时（不经 Spring 代理直接 new 本件）会抛 {@link NoTransactionException}，
     * 此处吞掉并继续——那种场景下本就没有事务可回滚，调用方按返回值自行处置。</p>
     */
    private static void markRollbackOnly() {
        try {
            org.springframework.transaction.interceptor.TransactionAspectSupport
                    .currentTransactionStatus().setRollbackOnly();
        } catch (NoTransactionException noTransaction) {
            // 无事务上下文：无回滚动作可做，禁为此另抛异常（会把一次正常冲突写成第二次失败）
        }
    }

    @Override
    public ExecutionEventRow findEvent(String recordId, String eventId) {
        try {
            return toEvent(eventMapper.selectEvent(recordId, eventId));
        } catch (ExecutionRowUnavailableException | IllegalArgumentException ex) {
            throw ex;
        } catch (DataAccessException ex) {
            throw unavailable(recordId, ex);
        }
    }

    @Override
    public List<ExecutionEventRow> listEvents(String recordId, int limit) {
        int size = limit > 0 ? limit : Integer.MAX_VALUE;
        try {
            List<OneWorkflowExecutionEventPO> poList = eventMapper.selectLatestEvents(recordId, size);
            List<ExecutionEventRow> out = new ArrayList<>(poList.size());
            for (OneWorkflowExecutionEventPO po : poList) {
                out.add(toEvent(po));
            }
            // SQL 侧按版本降序取「最新若干」，这里翻正为升序交回（存储层要求升序重建快照）
            Collections.reverse(out);
            return Collections.unmodifiableList(out);
        } catch (ExecutionRowUnavailableException | IllegalArgumentException ex) {
            throw ex;
        } catch (DataAccessException ex) {
            throw unavailable(recordId, ex);
        }
    }

    @Override
    public int countEvents(String recordId) {
        try {
            return (int) eventMapper.countByRecordId(recordId);
        } catch (DataAccessException ex) {
            throw unavailable(recordId, ex);
        }
    }

    @Override
    public List<ExecutionRow> findUnfinishedRows(int limit) {
        int size = limit > 0 ? limit : Integer.MAX_VALUE;
        try {
            List<OneWorkflowExecutionPO> poList = rowMapper.selectUnfinished(size);
            List<ExecutionRow> out = new ArrayList<>(poList.size());
            for (OneWorkflowExecutionPO po : poList) {
                out.add(toRow(po));
            }
            return Collections.unmodifiableList(out);
        } catch (ExecutionRowUnavailableException | IllegalArgumentException ex) {
            throw ex;
        } catch (DataAccessException ex) {
            throw unavailable(null, ex);
        }
    }

    @Override
    public int countRows() {
        try {
            return (int) rowMapper.countAll();
        } catch (DataAccessException ex) {
            throw unavailable(null, ex);
        }
    }

    @Override
    public String layerName() {
        return LAYER;
    }

    // ---------- 行 ↔ 列 翻译 ----------

    private static OneWorkflowExecutionPO toPo(ExecutionRow row) {
        OneWorkflowExecutionPO po = new OneWorkflowExecutionPO();
        po.setRecordId(row.recordId());
        po.setRunId(row.runId());
        po.setStatus(row.status().name());
        po.setCurrentStep(row.currentStep() == null ? null : row.currentStep().name());
        po.setLastOutcome(row.lastOutcome() == null ? null : row.lastOutcome().name());
        po.setSessionId(row.sessionId());
        po.setTicketDraftId(row.ticketDraftId());
        po.setVersion(row.version());
        po.setLastEventId(row.lastEventId());
        po.setLastEventSeq(row.lastEventSeq());
        fillError(row.error(), po);
        po.setEpochSecond(row.epochSecond());
        po.setRowDigest(row.rowDigest());
        return po;
    }

    private static void fillError(ExecutionErrorFields error, OneWorkflowExecutionPO po) {
        po.setErrorKind(error == null ? null : error.kind().name());
        po.setErrorDigest(error == null ? null : error.digest());
        po.setErrorRawCodePoints(error == null ? null : error.rawCodePoints());
        po.setErrorRawChars(error == null ? null : error.rawChars());
        po.setErrorRedacted(error == null ? null : (error.redacted() ? 1 : 0));
        po.setErrorFingerprint(error == null ? null : error.fingerprint());
    }

    private static ExecutionRow toRow(OneWorkflowExecutionPO po) {
        if (po == null) {
            return null;
        }
        try {
            return new ExecutionRow(po.getRecordId(), po.getRunId(), WorkflowStatus.valueOf(po.getStatus()),
                    named(po.getCurrentStep()), outcomeNamed(po.getLastOutcome()), po.getSessionId(),
                    po.getTicketDraftId(), nz(po.getVersion()), po.getLastEventId(), nz(po.getLastEventSeq()),
                    errorFields(po.getErrorKind(), po.getErrorDigest(), po.getErrorRawCodePoints(),
                            po.getErrorRawChars(), po.getErrorRedacted(), po.getErrorFingerprint()),
                    nz(po.getEpochSecond()), po.getRowDigest());
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new ExecutionRowUnavailableException(ExecutionRowUnavailableException.Reason.SHAPE_VIOLATION,
                    po.getRecordId(), "记录行取值越出类型面（列错位、枚举名换人或必填列为空）", ex);
        }
    }

    private static OneWorkflowExecutionEventPO toEventPo(ExecutionEventRow event) {
        OneWorkflowExecutionEventPO po = new OneWorkflowExecutionEventPO();
        po.setRecordId(event.recordId());
        po.setEventId(event.eventId());
        po.setEventSeq(event.seq());
        po.setVersion(event.version());
        po.setToStatus(event.toStatus().name());
        po.setToStep(event.toStep() == null ? null : event.toStep().name());
        po.setToOutcome(event.toOutcome() == null ? null : event.toOutcome().name());
        po.setSessionId(event.sessionId());
        po.setTicketDraftId(event.ticketDraftId());
        ExecutionErrorFields error = event.error();
        po.setErrorKind(error == null ? null : error.kind().name());
        po.setErrorDigest(error == null ? null : error.digest());
        po.setErrorRawCodePoints(error == null ? null : error.rawCodePoints());
        po.setErrorRawChars(error == null ? null : error.rawChars());
        po.setErrorRedacted(error == null ? null : (error.redacted() ? 1 : 0));
        po.setErrorFingerprint(error == null ? null : error.fingerprint());
        po.setEpochSecond(event.epochSecond());
        return po;
    }

    private static ExecutionEventRow toEvent(OneWorkflowExecutionEventPO po) {
        if (po == null) {
            return null;
        }
        try {
            return new ExecutionEventRow(po.getRecordId(), po.getEventId(), nz(po.getEventSeq()),
                    nz(po.getVersion()), WorkflowStatus.valueOf(po.getToStatus()), named(po.getToStep()),
                    outcomeNamed(po.getToOutcome()), po.getSessionId(), po.getTicketDraftId(),
                    errorFields(po.getErrorKind(), po.getErrorDigest(), po.getErrorRawCodePoints(),
                            po.getErrorRawChars(), po.getErrorRedacted(), po.getErrorFingerprint()),
                    nz(po.getEpochSecond()));
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new ExecutionRowUnavailableException(ExecutionRowUnavailableException.Reason.SHAPE_VIOLATION,
                    po.getRecordId(), "事件行取值越出类型面（列错位、枚举名换人或必填列为空）", ex);
        }
    }

    private static ExecutionErrorFields errorFields(String kind, String digest, Integer rawCodePoints,
                                                   Integer rawChars, Integer redacted, String fingerprint) {
        if (kind == null && digest == null) {
            return null;
        }
        if (kind == null || digest == null) {
            throw new IllegalArgumentException("摘要两列须同时给出或同时为空: kind=" + kind);
        }
        return new ExecutionErrorFields(StateErrorKind.valueOf(kind), digest, nz(rawCodePoints), nz(rawChars),
                redacted != null && redacted == 1, fingerprint);
    }

    private static long nz(Long value) {
        return value == null ? 0L : value;
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private static WorkflowNode named(String value) {
        return value == null || value.isBlank() ? null : WorkflowNode.valueOf(value);
    }

    private static NodeOutcome outcomeNamed(String value) {
        return value == null || value.isBlank() ? null : NodeOutcome.valueOf(value);
    }

    private static ExecutionRowUnavailableException unavailable(String recordId, DataAccessException ex) {
        return new ExecutionRowUnavailableException(ExecutionRowUnavailableException.Reason.ACCESS_DENIED,
                recordId, "执行记录表读写失败（表未创建、连接不可用或权限不足均在此收敛）", ex);
    }
}
