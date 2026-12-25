package com.zl.d72.resumable;

import com.zl.d72.execution.ExecutionRowUnavailableException;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.dao.PermissionDeniedDataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessException;

/**
 * 数据访问失败的真实成因归类（排障面，不改上报面）。
 *
 * <p><b>为什么需要它</b>：持久层对外的成因词表只有五值，且 D70 已在
 * {@code ExecutionRowUnavailableException} 的类注释里写明「不引入新错误码枚举位（线规 6.3）」。
 * 这条裁决是对的——契约面不该为排障便利而扩。但代价是：查询超时、连接瞬断、权限不足、
 * 方言不兼容都会收敛成同一个 {@code ACCESS_DENIED}，值班的人看到「权限不足」会去查账号，
 * 而真正该查的是库的等待时限。</p>
 *
 * <p><b>本枚举的处理方式</b>：不动上报词表，只在<b>诊断侧</b>把底层异常再分一次类。
 * 也就是说——上报仍然说「读不到行」，报告另外说「原因是超时」。</p>
 *
 * <p><b>为什么沿 cause 链找而不是只看最外层</b>：MyBatis 与 JDBC 驱动会把真实故障反复包装，
 * 最外层常是 {@code UncategorizedSQLException} 之类的不透明壳；只看外层等于永远归到 OTHER ，
 * 归类就白做了。链深上限 8 是护栏：环状 cause（有人手工拼异常链）不得让诊断本身挂死。</p>
 *
 * <p>记忆简语：上报照旧五值，诊断另分五类。</p>
 */
public enum DataAccessFailureKind {

    /** 查询或锁等待超时（该查语句时限、索引与负载）。 */
    TIMEOUT("查询/锁等待超时", true),
    /** 连接或资源瞬断（该查池与网络，重放同键可收敛）。 */
    CONNECTION("连接或资源瞬断", true),
    /** 权限不足（该查账号与表授权，重放无益）。 */
    PERMISSION("权限不足", false),
    /** 语句与对象不匹配（该查 DDL 与方言，重放无益）。 */
    GRAMMAR("语句或对象不匹配", false),
    /** 未归类（保守上报，禁据此推断业务结论）。 */
    OTHER("未归类", false);

    private static final int MAX_CHAIN_DEPTH = 8;

    private final String label;
    private final boolean transientFailure;

    DataAccessFailureKind(String label, boolean transientFailure) {
        this.label = label;
        this.transientFailure = transientFailure;
    }

    /** 中文名。 */
    public String label() {
        return label;
    }

    /** 是否属瞬时故障（瞬时才可谈「同键重放收敛」，永久故障重放只是放大事故）。 */
    public boolean transientFailure() {
        return transientFailure;
    }

    /** 词表尺寸（尺用）。 */
    public static int vocabularySize() {
        return values().length;
    }

    /**
     * 从任意抛出物归类（{@code null} 归 OTHER，禁抛）。
     *
     * <p>若传入的是 {@link ExecutionRowUnavailableException}，先取其 cause 再判——
     * 因为上报面的 Reason 不携带底层类型，直接看它会得到 {@code ACCESS_DENIED} 的假线索。</p>
     */
    public static DataAccessFailureKind of(Throwable thrown) {
        Throwable node = thrown;
        if (node instanceof ExecutionRowUnavailableException e && e.getCause() != null) {
            node = e.getCause();
        }
        for (int depth = 0; node != null && depth < MAX_CHAIN_DEPTH; depth++) {
            if (node instanceof QueryTimeoutException) {
                return TIMEOUT;
            }
            if (node instanceof CannotAcquireLockException) {
                return TIMEOUT;
            }
            if (node instanceof PermissionDeniedDataAccessException) {
                return PERMISSION;
            }
            if (node instanceof InvalidDataAccessResourceUsageException) {
                return GRAMMAR;
            }
            if (node instanceof TransientDataAccessException) {
                return CONNECTION;
            }
            if (isConnectionShape(node)) {
                return CONNECTION;
            }
            node = node.getCause() == node ? null : node.getCause();
        }
        return OTHER;
    }

    /**
     * 按类名兜底识别「拿不到连接」这一族。
     *
     * <p>刻意用名字而非 {@code instanceof}：{@code CannotGetJdbcConnectionException} 属 spring-jdbc，
     * 而本模块的编译期可见性由 starter 传递决定；诊断件不该为一个字符串判断去赌依赖树。</p>
     */
    private static boolean isConnectionShape(Throwable node) {
        String name = node.getClass().getName();
        return name.contains("CannotGetJdbcConnection") || name.contains("CannotCreateTransaction");
    }
}