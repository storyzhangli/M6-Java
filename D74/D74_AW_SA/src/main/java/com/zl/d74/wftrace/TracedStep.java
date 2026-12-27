package com.zl.d74.wftrace;

import com.zl.d74.wftrace.DataAccessKind;
import com.zl.d74.wftrace.FlowTraceRecorder;
import com.zl.d74.workflow.WorkflowNode;

import java.util.Locale;

/**
 * 可观测步骤名（封闭词表，五个端口步进）。
 *
 * <p>本词表是「流程实例上的<b>一次外部接触</b>」的单位：每个取值对应
 * {@code WorkflowPorts} 的一个方法，因此它天然携带三项安全语义——
 * 是否写（{@link #isWriteEffect()}）、数据访问性质（{@link #dataAccess()}）、
 * 归属哪个业务节点（{@link #node()}）。</p>
 *
 * <p><b>为什么不覆盖全部六个 {@link WorkflowNode}</b>：{@code CLASSIFY}（问题分类）与
 * {@code RISK}（风险判断）是引擎内的纯计算步，不经端口、不触数据源、不产生越权面，
 * 在本层为它们造记录只会得到「耗时＝一次方法调用」的无意义行，
 * 更糟的是它会占用一个本应表达「外部接触」的取值位。
 * 确需纳入轨迹时，正确动作是<b>新增取值并同时声明其访问性质与写属性</b>，
 * 而不是借现有值代记（代记会让导出表的 {@code node} 列说谎）。</p>
 */
public enum TracedStep {

    /** 身份解析（唯一身份入口）。 */
    PRINCIPAL("resolvePrincipal", WorkflowNode.AUTHZ, DataAccessKind.NONE, false),

    /** 可见域取源（同源自证防线所在地）。 */
    SCOPE("scopeOf", WorkflowNode.AUTHZ, DataAccessKind.NONE, false),

    /** 证据检索（读面，可见域须在其前下推）。 */
    EVIDENCE("retrieveEvidence", WorkflowNode.EVIDENCE, DataAccessKind.READ, false),

    /** 工单草稿落键（写面，幂等键生效处）。 */
    DRAFT("writeDraft", WorkflowNode.RESOLVE, DataAccessKind.WRITE, true),

    /** 人工裁决（终态不可逆处）。 */
    APPROVAL("decideApproval", WorkflowNode.APPROVAL, DataAccessKind.DECISION, true);

    private final String portMethod;
    private final WorkflowNode node;
    private final DataAccessKind dataAccess;
    private final boolean writeEffect;

    TracedStep(String portMethod, WorkflowNode node, DataAccessKind dataAccess, boolean writeEffect) {
        this.portMethod = portMethod;
        this.node = node;
        this.dataAccess = dataAccess;
        this.writeEffect = writeEffect;
    }

    /** 被装饰端口的方法名（日志与导出表的步骤名列取此值，禁在此拼业务标识）。 */
    public String portMethod() {
        return portMethod;
    }

    /** 该步骤归属的业务节点（与链层节点枚举同源，禁另造节点名）。 */
    public WorkflowNode node() {
        return node;
    }

    /** 该步骤的数据访问性质。 */
    public DataAccessKind dataAccess() {
        return dataAccess;
    }

    /** 是否写副作用（轮数预算与「写步必须留痕」两条闸门的判据）。 */
    public boolean isWriteEffect() {
        return writeEffect;
    }

    /** 业务侧中文步骤名（与链层节点标签同源，导出表第二列）。 */
    public String label() {
        return node().label();
    }

    /**
     * 该步骤的轮数上限：<b>直接取既有节点契约表的 {@code maxAttempts()}</b>，不在本代新造阈值。
     *
     * <p>理由：轮数预算属于节点契约的一部分（D64 已在册），观测层再造一个数字就会形成
     * 两个真相——契约说 1 次、观测按 3 次放行，越界既测不出来也追不回去。
     * 同一节点上的两个端口步（{@link #PRINCIPAL} 与 {@link #SCOPE} 同属 AUTHZ）
     * 共享该节点的预算，计数单位因此是节点而非端口（见 {@link FlowTraceRecorder#roundsOfNode}）。</p>
     */
    public int maxRounds() {
        return com.zl.d74.workflow.NodeContracts.of(node()).maxAttempts();
    }

    /**
     * 按端口方法名反查步骤；大小写不敏感，未知取值直接抛——
     * 观测面的取值缺失必须是响的，静默归到某个默认步骤会把「没接上」伪装成「接上了但没发生」。
     */
    public static TracedStep ofPortMethod(String method) {
        for (TracedStep s : values()) {
            if (s.portMethod.equalsIgnoreCase(method)) {
                return s;
            }
        }
        throw new IllegalArgumentException("未知端口步骤：" + (method == null ? "null" : method.toUpperCase(Locale.ROOT)));
    }

    /** 词表规模尺。 */
    public static int vocabularySize() {
        return values().length;
    }
}
