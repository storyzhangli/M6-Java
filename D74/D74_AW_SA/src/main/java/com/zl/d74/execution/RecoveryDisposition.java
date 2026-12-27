package com.zl.d74.execution;

import com.zl.d74.execution.WorkflowExecutionRecovery;

/**
 * 恢复处置类别（本代 新增：重启后面对一条未完成记录，<b>允许做什么</b>的封闭答案集）。
 *
 * <p><b>为什么要把「恢复」做成枚举而不是布尔</b>：一个 {@code canResume} 字段迟早会长出
 * 「为什么不能」的第二个字段，两处判断一旦不一致就出现「报告说不能、代码却推进了」。
 * 八个值是按<b>判定顺序</b>互斥切出来的，每条记录一次扫描只会落到一个值上
 * （顺序见 {@link WorkflowExecutionRecovery#inspect}）。恢复动作只允许由本枚举驱动。</p>
 *
 * <p><b>唯一的「可以继续」是前两个</b>；其余六个都是「停下来报告」。这个方向不是保守——
 * 状态记录一旦落库，就有三种我们控制不了的事实：被人手工改过、被上一版程序写过、
 * 被别的服务同名写过。对这三种情况自动重放，等于用猜出来的位置去覆盖现场。</p>
 */
public enum RecoveryDisposition {

    /** 可自当前版本继续：非终态、留痕完整、未过期。 */
    RESUMABLE_FROM_VERSION(true, "自当前版本继续推进"),

    /** 可继续，但记录停在版本 0（登记后尚未推进任何一步）——等价新链。 */
    FRESH_START(true, "从首节点正常提交"),

    /** 链停在待人工态（待审批／待澄清）：恢复动作属人工，禁自动推进。 */
    NEEDS_HUMAN(false, "等人工裁决，不由重启推进"),

    /** 已终态：无恢复动作，只核对结果。 */
    ALREADY_TERMINAL(false, "已终态，仅核对"),

    /** 留痕不完整（事件行数 &lt; 版本数＋1）：无法重建历史，禁自动继续。 */
    DIVERGENT_EVENT_MISSING(false, "留痕缺失，历史不可重建"),

    /** 行不可信（指纹与内容不自洽，或取值越出类型面）。 */
    ROW_CORRUPT(false, "行指纹失配或形状非法"),

    /** 陈旧：超新鲜度边界未推进，只报告不复活。 */
    STALE_EXPIRED(false, "超新鲜度边界，禁静默复活"),

    /** 记录不存在：库里没有这条链（空不等于失败）。 */
    ABSENT(false, "无该记录，无恢复对象");

    /** 是否允许由恢复流程继续推进。 */
    private final boolean resumable;
    /** 人话处置说明（进演示输出与证据表，禁含正文）。 */
    private final String actionNote;

    RecoveryDisposition(boolean resumable, String actionNote) {
        this.resumable = resumable;
        this.actionNote = actionNote;
    }

    /** 是否允许继续推进。 */
    public boolean resumable() {
        return resumable;
    }

    /** 处置说明。 */
    public String actionNote() {
        return actionNote;
    }

    /** 是否属「发现了不该自动处理的东西」（恢复层据此计数上报）。 */
    public boolean needsAttention() {
        return this == DIVERGENT_EVENT_MISSING || this == ROW_CORRUPT || this == STALE_EXPIRED;
    }

    /** 值个数（守卫尺，禁各处硬编码 8）。 */
    public static int vocabularySize() {
        return values().length;
    }
}
