package com.zl.d72.execution;

import com.zl.d72.execution.WorkflowExecutionRecovery;

/**
 * 存储面<b>不可用</b>异常（本代 新增：把「查不了」与「没有」彻底分开）。
 *
 * <p><b>它存在的唯一理由</b>：{@code StateMachineStore#find} 的契约写着
 * 「不存在时返回 {@code empty}，<b>空不等于失败</b>」。落库以后这句话必须可执行——
 * 表不存在、连接超时、行指纹自相矛盾，三种情况如果都被翻译成「没有这条记录」，
 * 引擎的 {@code open()} 会立刻去登记一个新版本，于是：</p>
 * <ul>
 *   <li>表不存在 → 登记再抛一次库层错误，排障者只看到两张表的报错，看不到根因；</li>
 *   <li>连接抖动 → 同一条记录被当成不存在，恢复流程会把它当成「未开始的新技术」重跑；</li>
 *   <li>行被改坏 → 更糟，指纹失配的行被忽略后新行覆盖上去，历史断链且无人知晓。</li>
 * </ul>
 *
 * <p>本异常让这三类都走<b>显式失败</b>路径。{@link WorkflowExecutionRecovery} 据此把记录判为
 * {@code ROW_CORRUPT}／需要人工，而<b>不是</b>自动重放——恢复动作的边界是「宁可停，不可猜」。</p>
 *
 * <p>不引入新错误码枚举位（线规 6.3：禁新增错误码）：本异常只在持久层与恢复层之间传递，
 * 不进 HTTP 契约面；对外仍由既有编排件的异常映射给出结果。</p>
 */
public class ExecutionRowUnavailableException extends RuntimeException {

    /** 不可用的成因类别（只用于分支与日志，不进对外契约）。 */
    public enum Reason {
        /** 表或通道不存在（未执行 DDL、文件缺失）。 */
        CHANNEL_MISSING,
        /** 连接与语句失败（网络、超时、权限、方言不兼容）。 */
        ACCESS_DENIED,
        /** 行存在但指纹与内容不自洽（被人改过或跨代口径漂移）。 */
        ROW_CORRUPT,
        /** 读回的行出现本代类型面不接受的取值（列位错位、枚举名换人）。 */
        SHAPE_VIOLATION,
        /** 写入侧的约束冲突需要上层回查判定。 */
        WRITE_CONFLICT
    }

    private final Reason reason;
    private final String recordId;

    /**
     * @param reason   成因类别
     * @param recordId 相关记录标识（可空；扫描类失败无单一归属）
     * @param message  人话描述（禁含敏感正文）
     * @param cause    底层异常
     */
    public ExecutionRowUnavailableException(Reason reason, String recordId, String message, Throwable cause) {
        super(message + " [reason=" + reason.name() + (recordId == null ? "" : ", recordId=" + recordId) + "]", cause);
        this.reason = reason;
        this.recordId = recordId;
    }

    /** 成因类别。 */
    public Reason reason() {
        return reason;
    }

    /** 相关记录标识（可空）。 */
    public String recordId() {
        return recordId;
    }

    /** 是否为「行存在但不可信」（恢复层据此判人工，禁自动重放）。 */
    public boolean rowUntrusted() {
        return reason == Reason.ROW_CORRUPT || reason == Reason.SHAPE_VIOLATION;
    }
}
