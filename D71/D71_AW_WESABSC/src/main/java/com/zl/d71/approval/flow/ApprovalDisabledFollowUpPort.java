package com.zl.d71.approval.flow;

import com.zl.d71.approval.flow.ApprovalFollowUpPort;

/**
 * 续办动作位的<b>默认禁用实现</b>。
 *
 * <p>本阶段没有「批准后自动建正式单」的需求（正式工单面自 D18 起恒禁用），
 * 但「批准继续」这一段必须在链上留下明确结论，不能因为「没有后续动作」就在审计里空着——
 * 空着的后果是事后无法区分「当时没配续办」与「续办被漏调」。</p>
 *
 * <p>与 D18 {@code DisabledFormalTicketPort} 的分工：那是一口的<b>写库禁用</b>（抛异常，
 * 确保任何调用都暴露出来）；本件是<b>本代动作位的显式未启用</b>（返回 {@code DISABLED}，
 * 确保裁决结论不被误伤）。两者都遵守同一条底线：<b>不静默成功</b>。</p>
 *
 * <p>装配方接入真实后续动作时，提供自己的 {@link ApprovalFollowUpPort} Bean 覆盖本件即可，
 * 本代不预设 Bean 装配（生产上下文里没有工作流 Bean，沿 {@code ServiceBackedWorkflowPorts}
 * 原文注释的既有决策）。</p>
 */
public final class ApprovalDisabledFollowUpPort implements ApprovalFollowUpPort {

    @Override
    public FollowUpResult execute(FollowUpCommand command) {
        return FollowUpResult.disabled();
    }
}
