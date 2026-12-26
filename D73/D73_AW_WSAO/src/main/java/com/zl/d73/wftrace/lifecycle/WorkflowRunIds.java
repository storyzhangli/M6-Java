package com.zl.d73.wftrace.lifecycle;

import com.zl.d73.wftrace.TraceIds;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * WorkflowRunId 的发号与形状闸（<b>与 TraceId 不是同一个标识</b>）。
 *
 * <p><b>为什么必须分两个标识</b>（D73-R3 整改任务单 P0-03）：{@code TraceId} 的职责是
 * 「把一次跨系统请求串起来」，天然可以被复用（同一请求重放、同一 requestId 二次进入、
 * 网关透传上游标识）；而一次工作流<b>执行</b>必须是唯一的观测单元。二者合一的直接后果是
 * 「同一 requestId 的两次执行共享一张轨迹表」——第二次的行要么被丢弃，要么混进第一次的实例，
 * 事后从轨迹上看不出这是两次执行还是一执行两次。这不是理论风险：R2 的
 * {@code WfTraceRegistry.begin()} 正是以 traceId 为主键，任务单据此判定为缺陷，成立。</p>
 *
 * <p><b>{@value #PREFIX} 前缀是刻意的</b>：两个标识共用同一字符域
 * （{@link TraceIds#SHAPE}，字母数字加 {@code -}{@code _}，上界 {@value #MAX_LENGTH}），
 * 只靠「别混用」的口头约定挡不住一次参数顺序写错。给出强制前缀后，
 * 传错的值会在形状闸当场判非法，且在导出件里肉眼可辨——
 * 可辨识的失败优于静默的成功。</p>
 *
 * <p><b>宽度上界与 {@link TraceIds#MAX_LENGTH} 同值</b>：R2 已实证 D70 关联列宽为 64 字符
 * （{@code ExecutionRecord.MAX_CORRELATION_LENGTH}），两个标识将来要同表共存，
 * 分别取不同上界只会让「哪一列会截断」变成需要重读 DDL 才能回答的问题。</p>
 */
public final class WorkflowRunIds {

    /** 强制前缀（把「执行标识」与「请求标识」在值域上分开）。 */
    public static final String PREFIX = "WR-";

    /** 标识最大长度（与 {@link TraceIds#MAX_LENGTH} 同值，由 {@code WfLifecycleGuardTest} 钉住）。 */
    public static final int MAX_LENGTH = TraceIds.MAX_LENGTH;

    /** 生成段的十六进制长度（与 {@code TraceIds}／{@code TraceIdFilter} 同形制）。 */
    private static final int GENERATED_HEX_LENGTH = 32;

    /** 完整形状：前缀 ＋ {@code [A-Za-z0-9_-]} 尾段，总长不超过 {@value #MAX_LENGTH}。 */
    public static final Pattern SHAPE = Pattern.compile(
            Pattern.quote(PREFIX) + "[A-Za-z0-9_-]{1," + (MAX_LENGTH - PREFIX.length()) + "}");

    private WorkflowRunIds() {
    }

    /** 是否合法（null／空／缺前缀／含非法字符／超长一律 false）。 */
    public static boolean isValid(String value) {
        return value != null && SHAPE.matcher(value).matches();
    }

    /** 新发一个执行标识。 */
    public static String newRunId() {
        String hex = UUID.randomUUID().toString().replace("-", "");
        if (hex.length() != GENERATED_HEX_LENGTH) {
            throw new IllegalStateException("执行标识尾段长度异常：" + hex.length());
        }
        return PREFIX + hex;
    }

    /**
     * 入站执行标识规整：非法即返回 {@code null} 由调用方另发号（<b>不抛</b>）。
     *
     * <p>观测面不能因为「客户端给了个怪 id」打断业务，这是 R1 定下的纪律；
     * 但也不能静默接受——调用方拿到 null 时必须发新号并计入 {@code replaced}，
     * 于是「被纠正过」这件事本身可观测。</p>
     */
    public static String normalize(String inbound) {
        if (inbound == null) {
            return null;
        }
        String trimmed = inbound.trim();
        return isValid(trimmed) ? trimmed : null;
    }
}
