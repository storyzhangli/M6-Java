package com.zl.d72.mainchain;

import com.zl.d72.mainchain.ChainPorts;
import com.zl.d72.mainchain.ChainStage;
import com.zl.d72.mainchain.StageOutcome;

import java.util.Objects;

/**
 * 单阶段观测记录（本链「可验证固定顺序」的落盘位）。
 *
 * <p>为什么把每条记录做成<b>带构造期闸门的 record</b> 而不是 Map：本代的核心命题是
 * 「用固定输入验证各步骤顺序」，如果一条记录能自相矛盾（未执行却带耗时、
 * 未达却带命中数），顺序断言就变成了对噪声的断言。故：</p>
 * <ul>
 *   <li>四个阶段<b>恒有四条记录</b>（含 {@link StageOutcome#NOT_REACHED}），
 *       缺一条即「链被跳过」不可见；</li>
 *   <li>{@link #NOT_REACHED} 记录强制 {@code portInvoked=false}、{@code latencyMillis=0}、
 *       {@code hitCount=0}——这三条合起来才是「拒绝时 MCP Bridge 与业务查询均未执行」
 *       那类验收在链上的等价表达；</li>
 *   <li>{@link #reasonCode()} 只接受封闭字面形状（复用 {@link ChainPorts#requireCodeShape}），
 *       上游异常文本、Prompt 原文、身份原值一律进不来，
 *       因此本记录可安全落日志与证据件（沿 D65「不存不必要的敏感 Prompt」口径，
 *       但用<b>白名单</b>实现，比事后脱敏更硬：没有自由文本位，就没有漏脱敏的可能）。</li>
 * </ul>
 *
 * @param sequence     执行序号（1 起，恒等于 {@code stage.index()+1}，由引擎写入）
 * @param stage        阶段
 * @param outcome      阶段结论
 * @param reasonCode   封闭字面原因码，可空
 * @param hitCount     该阶段的命中/产出计数（非检索阶段为 0）
 * @param latencyMillis 该阶段耗时（{@code NOT_REACHED} 恒为 0）
 * @param portInvoked  本阶段端口是否被实际调用（顺序与零副作用断言的唯一计数源）
 */
public record StageTrace(int sequence,
                         ChainStage stage,
                         StageOutcome outcome,
                         String reasonCode,
                         int hitCount,
                         long latencyMillis,
                         boolean portInvoked) {

    public StageTrace {
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(outcome, "outcome");
        if (sequence < 1) {
            throw new IllegalArgumentException("sequence 须为正: " + sequence);
        }
        if (sequence != stage.index() + 1) {
            throw new IllegalArgumentException("sequence 与阶段声明序不符: " + stage + "=" + sequence);
        }
        if (hitCount < 0) {
            throw new IllegalArgumentException("hitCount 禁为负: " + hitCount);
        }
        if (latencyMillis < 0) {
            throw new IllegalArgumentException("latencyMillis 禁为负: " + latencyMillis);
        }
        ChainPorts.requireCodeShape("reasonCode", reasonCode);
        if (outcome == StageOutcome.NOT_REACHED && (portInvoked || latencyMillis != 0L || hitCount != 0)) {
            throw new IllegalArgumentException("未达阶段禁有端口调用、耗时或计数: " + stage);
        }
    }

    /** 已执行阶段的记录（端口调用过）。 */
    public static StageTrace executed(ChainStage stage, StageOutcome outcome, String reasonCode,
                                      int hitCount, long latencyMillis) {
        if (outcome == StageOutcome.NOT_REACHED) {
            throw new IllegalArgumentException("executed 工厂禁用于 NOT_REACHED");
        }
        return new StageTrace(stage.index() + 1, stage, outcome, reasonCode, hitCount, latencyMillis, true);
    }

    /** 未达阶段的记录（零端口调用、零耗时、零计数）。 */
    public static StageTrace notReached(ChainStage stage, String reasonCode) {
        return new StageTrace(stage.index() + 1, stage, StageOutcome.NOT_REACHED, reasonCode, 0, 0L, false);
    }

    /** 本记录是否代表端口真的被调用过（与 {@link StageOutcome#isExecuted()} 交叉核对位）。 */
    public boolean consistent() {
        return portInvoked == outcome.isExecuted();
    }
}
