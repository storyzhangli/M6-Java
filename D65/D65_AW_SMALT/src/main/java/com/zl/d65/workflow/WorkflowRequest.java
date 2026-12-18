package com.zl.d65.workflow;

import com.zl.d65.workflow.WorkflowPorts;

/**
 * 工作流入参：一次设备问题处理的请求事实。
 *
 * <p><b>本 record 刻意不含任何身份字段</b>（无 {@code userId}/{@code tenantId}/{@code deptId}/
 * {@code role}）。这不是疏忽，而是把「Agent 侧不得自证身份」这条边界做成结构性事实：
 * 若这里有 {@code userId} 位，调用方（含模型）就能自带身份进来，鉴权节点立刻失去意义。
 * 身份只能经 {@link WorkflowPorts#resolvePrincipal} 由服务端产出。
 * 该约束由 {@code WorkflowBoundaryGuardTest} 以反射方式锁住（枚举本 record 的组件名，
 * 命中身份类字段名即判红），比注释可靠。</p>
 *
 * <p>{@code epochSecond} 由调用方注入而非引擎取系统时钟：使「窗口桶/时限」类边界可测
 * （沿本线既有 KP36 时钟注入范式），否则同一用例在不同秒会给出不同幂等键。</p>
 *
 * @param runId        本次执行标识（仅用于追溯，不参与去重）
 * @param deviceSerial 设备编号（可见域判定对象）
 * @param deviceModel  设备型号，可空
 * @param rawFaultCode 故障码原文，可空（由 {@code IdempotencyKeyFactory.normalizeFaultCode} 归一为 NA）
 * @param symptomText  症状描述，可空；与故障码/型号全空时入参违规
 * @param requestKey   调用方自持幂等键，可空；给出即优先于派生键
 * @param epochSecond  Unix 秒（注入时钟）
 */
public record WorkflowRequest(String runId,
                              String deviceSerial,
                              String deviceModel,
                              String rawFaultCode,
                              String symptomText,
                              String requestKey,
                              long epochSecond) {

    /** 业务事实是否全空（三者全空则分类与建单都无依据，须入参拒绝而非猜测）。 */
    public boolean hasNoFacts() {
        return isBlank(rawFaultCode) && isBlank(symptomText) && isBlank(deviceModel);
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }
}
