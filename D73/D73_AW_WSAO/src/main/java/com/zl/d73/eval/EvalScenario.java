package com.zl.d73.eval;

/**
 * 评测场景（封闭集，本代 eval 面的唯一分类轴）。
 *
 * <p><b>为什么自建一套而不复用既有枚举</b>：{@code ChainVerdict}（18 值）是<b>链的业务结论</b>，
 * {@code RouteOutcome}（6 值）是<b>路由处置</b>，{@code WorkflowStatus}（9 值）是<b>实例状态</b>。
 * 三者都是「一次执行的结果位」，而评测集需要的是「<b>我打算注入什么故障</b>」的输入位。
 * 用结果枚举当输入分类，会导致同一结果（如 {@code ANSWERED}）既可能来自正常案也可能来自
 * 降级案，评测集就失去了按场景统计通过率的能力。本枚举因此独立存在，且
 * <b>不新增任何错误码</b>（线规 §6.3），只做场景标签。</p>
 *
 * <p>前五个值与当日需求「正常、无证据、权限失败、工具错误、审批拒绝」<b>一一对应</b>
 * （{@link #coreScenario()} 为 {@code true}）；后两个是补齐闭环所必需：
 * 只有拒绝没有通过的审批集无法证明工单能办成（{@link #APPROVAL_GRANTED}），
 * 而澄清与越界是路由面的常态出口，缺席会让评测集偏向「一切都能答」
 * （{@link #REFUSAL_OR_CLARIFY}）。</p>
 *
 * <p>枚举声明序即导出序与统计序，<b>禁 ordinal 参与判定</b>（沿 {@code RouteTable} 的同一禁令）；
 * 需要稳定字面时用 {@link #name()}，需要人读时用 {@link #label()}。</p>
 */
public enum EvalScenario {

    /** 正常闭环：主链成立、分支放行、业务面有产出。 */
    NORMAL_ANSWER("正常闭环作答", true),

    /** 无证据／证据失效：检索合法空集或来源全部被剔除，禁凭空作答。 */
    NO_EVIDENCE("无证据与证据失效", true),

    /** 权限失败：缺身份、身份不可信、错主装配、设备不可见、非管理员裁决。 */
    PERMISSION_DENIED("权限失败", true),

    /** 工具面错误：分支已放行但工具返回超时／禁用／参数非法／后端故障。 */
    TOOL_ERROR("工具面错误", true),

    /** 审批拒绝：草稿进入人工审批后被驳回，终态不可逆且理由留档。 */
    APPROVAL_REJECTED("审批拒绝终态", true),

    /** 审批通过：待审实例经管理员批准后闭环（与拒绝成对，证明正向路径可达）。 */
    APPROVAL_GRANTED("审批通过闭环", false),

    /** 越界拒绝与低置信度澄清：不入业务面，但必须给出可执行的追问或拒绝口径。 */
    REFUSAL_OR_CLARIFY("越界拒绝与低置信度澄清", false);

    private final String label;
    private final boolean coreScenario;

    EvalScenario(String label, boolean coreScenario) {
        this.label = label;
        this.coreScenario = coreScenario;
    }

    /** 人读名称（进导出表与文档，不参与判定）。 */
    public String label() {
        return label;
    }

    /** 是否为当日需求点名的核心场景（覆盖率尺的分子只数本位为真的值）。 */
    public boolean coreScenario() {
        return coreScenario;
    }

    /** 核心场景个数（现算，供数据集覆盖率断言引用，禁手写常量）。 */
    public static int coreCount() {
        int n = 0;
        for (EvalScenario scenario : values()) {
            if (scenario.coreScenario) {
                n++;
            }
        }
        return n;
    }

    /**
     * 宽松解析（<b>恒不抛</b>）：未知字面返回 {@code null}，由调用方按「场景不在册」处置。
     *
     * <p>沿 {@code BusinessBranch.fromValue} 的同一手法——评测数据一旦来自外部文件，
     * 解析层抛异常会把整批回放打断在第一个错字上，反而看不到全集问题。本代数据集虽以
     * Java 花名册为唯一事实源，仍保留本方法给后续外部化留通道。</p>
     */
    public static EvalScenario fromValue(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String key = raw.trim();
        for (EvalScenario scenario : values()) {
            if (scenario.name().equals(key)) {
                return scenario;
            }
        }
        return null;
    }
}
