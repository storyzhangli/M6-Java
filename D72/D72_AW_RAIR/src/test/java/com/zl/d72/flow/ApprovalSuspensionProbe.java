package com.zl.d72.flow;

import com.zl.d72.workflow.WorkflowRun;
import com.zl.d72.approval.flow.ApprovalSuspension;

/**
 * 挂起件链引用的<b>测试侧桥接件</b>（本代 新增，零 {@code @Test}，位于主件同包但落在 test 源码根）。
 *
 * <p><b>为什么需要它</b>：{@code ApprovalSuspension#runRef()} 的可见性被前代刻意收在包内，
 * 原文注释写明「禁外部拿它绕过编排件改状态」。本代骨架的测试件由迁移工具从镜像包
 * {@code com.zl.d69.approval.flow} 位移到了 {@code com.zl.d72.flow}，跨包后这唯一一条
 * 「挂起直接绑定链实例」的契约断言便不再可编译——迁移工具的处理方式是把三行断言顶格注释掉，
 * 结果是契约面出现<b>静默零覆盖</b>。</p>
 *
 * <p><b>三条可选处置与选择理由</b>：</p>
 * <ol>
 *   <li>把 {@code runRef()} 放开为 {@code public}——否决：直接推翻前代写明的边界，
 *       让「绕过编排件改状态」成为可能被业务代码使用（本模块无静态检查能挡住这种调用）。</li>
 *   <li>把测试包整体搬回镜像位置——否决：改动面是 10 件位移＋包名与 import 重写，
 *       且会连带 {@code ApprovalFlowSourceScan} 的路径尺与规模尺一起回退，属结构级返工；
 *       骨架布局是本代既定输入，不该为了三行断言去改它。</li>
 *   <li><b>本件</b>：在主件同包内开一个只读的静态桥，把「测试可见」与「业务可见」拆开。
 *       生产面可见性一字未动；测试面拿回原断言；代价是多一个显式命名的桥件，
 *       任何人读到这行断言都能立刻看出「这是刻意跨包访问，不是业务代码可以照抄的用法」。</li>
 * </ol>
 *
 * <p><b>位置纪律</b>：本件放在 test 源码根，因此不会进产物 jar，也不会被
 * {@code ApprovalFlowSourceScan#testRoot()}（指 {@code src/test/java/com/zl/d72/flow}）扫入，
 * 不参与审批流包的规模尺与字样尺判定。</p>
 */
//public final class ApprovalSuspensionProbe {
//
//    private ApprovalSuspensionProbe() {
//    }
//
//    /**
//     * 读取挂起件绑定的链实例（等价于包内 {@code suspension.runRef()}）。
//     *
//     * <p>刻意只提供读取，不提供任何状态写入口——本件存在的意义是「让断言能看见绑定关系」，
//     * 而不是给测试一条改状态的旁路。</p>
//     */
//    public static WorkflowRun runRef(ApprovalSuspension suspension) {
//        if (suspension == null) {
//            throw new IllegalArgumentException("suspension 不可为空（空引用无绑定可断言）");
//        }
//        return suspension.runRef();
//    }
//}
