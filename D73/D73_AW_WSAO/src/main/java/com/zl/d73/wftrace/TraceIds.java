package com.zl.d73.wftrace;

import com.zl.d73.logging.TraceIdFilter;
import org.slf4j.MDC;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 流程实例的 TraceId 取值与形状闸门（跨请求关联的唯一入口）。
 *
 * <p><b>关联规则只有一条：能复用就复用</b>。HTTP 请求线程上，
 * {@link TraceIdFilter} 已经把请求标识写进 MDC（键名与本类共用同一个常量，不另立键），
 * 流程实例必须取用它，而不是自己再发一个号——否则「一次用户请求」在服务端会留下两个互不相干的
 * 标识，跨请求关联当场失效，而这在功能面上完全看不出来（链路照常跑通）。</p>
 *
 * <p>无请求上下文的场景（定时扫描、跨进程恢复、批处理）才由本类生成新号，
 * 且形态与 {@link TraceIdFilter} 保持一致：32 位无横线十六进制。</p>
 *
 * <p><b>形状闸门 {@value #MAX_LENGTH} 的上界来自字段宽度而非审美</b>：
 * 轨迹行的可观测面最终要与 D70 的关联列（
 * {@code ExecutionRecord.MAX_CORRELATION_LENGTH}）共处一张表，
 * 采集端先卡住长度，导出端就不必在日志里做二次截断（截断会把两个不同请求压成同一个前缀，
 * 关联反而更假）。</p>
 */
public final class TraceIds {

    /** 与请求层共用的 MDC 键（引用常量，禁在此重写字符串）。 */
    public static final String MDC_KEY = TraceIdFilter.MDC_REQUEST_ID;

    /** 标识最大长度。 */
    public static final int MAX_LENGTH = 64;

    /** 允许字符集：字母、数字、中划线、下划线（与 {@code LogMaskingUtils} 的入站规整同源）。 */
    public static final Pattern SHAPE = Pattern.compile("[A-Za-z0-9_-]{1," + MAX_LENGTH + "}");

    /** 新生成标识的十六进制长度（与请求层一致）。 */
    private static final int GENERATED_HEX_LENGTH = 32;

    private TraceIds() {
    }

    /** 是否为合法形状（null／空／含非法字符／超长均为 false）。 */
    public static boolean isValid(String value) {
        return value != null && SHAPE.matcher(value).matches();
    }

    /**
     * 入站标识规整：剔除非法字符后校验长度，不合格返回 {@code null} 由调用方另发号。
     *
     * <p>与 {@code LogMaskingUtils.sanitizeInboundRequestId} 的字符集刻意保持一致，
     * 并由 {@code TraceCorrelationTest} 用同一批输入交叉断言——两处字符集若分叉，
     * 会出现「过滤器放过、审计面拒收」这种无法从单侧日志解释的现象。</p>
     */
    public static String normalize(String inbound) {
        if (inbound == null) {
            return null;
        }
        String cleaned = inbound.trim().replaceAll("[^A-Za-z0-9_-]", "");
        if (cleaned.isEmpty() || cleaned.length() > MAX_LENGTH) {
            return null;
        }
        return cleaned;
    }

    /** 新发一个 32 位无横线十六进制标识。 */
    public static String newTraceId() {
        String id = UUID.randomUUID().toString().replace("-", "");
        if (id.length() != GENERATED_HEX_LENGTH) {
            throw new IllegalStateException("生成标识长度异常：" + id.length());
        }
        return id;
    }

    /** 读当前线程的请求标识；无上下文返回 {@code null}（不抛，观测层不得因取号失败打断业务）。 */
    public static String current() {
        try {
            return MDC.get(MDC_KEY);
        } catch (RuntimeException unavailable) {
            // MDC 后端异常（如无 SLF4J 绑定）不得冒泡到业务：按「无请求上下文」处理。
            return null;
        }
    }

    /** 复用当前请求标识，缺失则新发（不改写 MDC）。 */
    public static String currentOrNew() {
        String existing = current();
        return isValid(existing) ? existing : newTraceId();
    }

    /**
     * 在流程实例执行期间绑定标识：请求上下文已有则复用，没有则临时发号。
     *
     * <p>返回的 {@link Scope} 关闭时<b>恢复原值而不是删除键</b>——
     * 若本层直接 {@code MDC.remove}，会把请求层的标识一起清掉，
     * 同一请求后续的访问日志就断了号（这正是「清理 MDC」最常见的过度清理）。</p>
     */
    public static Scope bind(String preferred) {
        String before = current();
        // 复用顺序：请求上下文已有标识优先，其次业务侧携带的 preferred，最后才新发。
        // 反过来的话，一次带外传标识就能把当前请求换成别的号，跨请求关联当场失效。
        String effective = isValid(before) ? before
                : (isValid(preferred) ? preferred : newTraceId());
        putSafely(effective);
        return new Scope(before, effective);
    }

    /** 绑定结果：有效标识 ＋ 关闭时恢复现场。 */
    public static final class Scope implements AutoCloseable {

        private final String previous;
        private final String effective;

        Scope(String previous, String effective) {
            this.previous = previous;
            this.effective = effective;
        }

        /** 本次绑定生效的标识。 */
        public String traceId() {
            return effective;
        }

        /** 是否复用了请求层已有标识（跨请求关联成立的直接证据）。 */
        public boolean reusedRequestContext() {
            return effective.equals(previous);
        }

        @Override
        public void close() {
            if (previous == null) {
                try {
                    MDC.remove(MDC_KEY);
                } catch (RuntimeException ignored) {
                    // 关闭失败不影响业务，但不得反向抛。
                }
                return;
            }
            putSafely(previous);
        }
    }

    private static void putSafely(String value) {
        try {
            MDC.put(MDC_KEY, value);
        } catch (RuntimeException unavailable) {
            // 同上：MDC 不可用时流程照常，轨迹仍带采集端算出的标识。
        }
    }
}
