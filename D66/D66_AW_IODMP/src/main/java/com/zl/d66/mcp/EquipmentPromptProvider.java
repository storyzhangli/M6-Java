package com.zl.d66.mcp;

import com.zl.d66.mcp.McpLocalSpec;
import com.zl.d66.prompt.PromptTemplateService;
import com.zl.d66.prompt.dto.PromptTemplateView;
import com.zl.d66.prompt.model.PromptTemplateEntity;
import com.zl.d66.prompt.model.TemplateStatus;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 设备诊断 Prompt 门面（「MCP 资源/Prompt 与工具边界」，任务书 §7.1/§7.3/§7.4）。
 *
 * <p><b>定位：纯门面，只依赖既有 service（G-2 纯度）</b>。取模板唯一入口=
 * {@link PromptTemplateService#detail(String)}（清单侧，含 deleted 过滤），渲染唯一入口=
 * {@link PromptTemplateService#render(PromptTemplateEntity, java.util.Map)}（任务书 §1.12
 * "渲染唯一入口，禁另写"）；get 侧实体取得走
 * {@link PromptTemplateService#resolveEnabledRoleTemplate(String)}——该入口自带
 * 三重过滤（CHAT_ROLE_SCENES 封闭集 ∩ 存在 ∩ ENABLED，§7.4-2 复用既有实现，本包零重写）。
 * 两支白名单模板实测 templateId==scene（F-17 探针逐字），两入口不对称风险为零；
 * 该同源假设若被未来数据破坏，get 将以既有 IAE"场景对应模板不存在"显性暴露（禁静默）。</p>
 *
 * <p><b>H81 映射纪律</b>：{@code Prompt.name} ← templateId；{@code description} ← 模板原文
 * （<b>禁改写文案</b>，"系统提示词"语义由契约件 §5.2 与文档 2 承担，不由运行时字段承担——
 * A-70/C4 裁决）；arguments 逐字映射 {@code TemplateVariable}→{@code PromptArgument}。
 * 形参陷阱处置（D189/陷阱二）：本类一律使用 <b>4 参构造</b>（{@code Prompt} 的
 * name/title/description/arguments、{@code PromptArgument} 的 name/title/description/required），
 * 第二参显式传 null（本代无 title），从形态上绕开"三参便捷构造第二参语义为推断"的未实测面
 * ——推断不进代码，反证只做在测试（KP118）。</p>
 *
 * <p><b>错误语义（H83，待实测定稿）</b>：name 未命中白名单 → {@code McpError}
 * 固定串（不回显输入；SDK 无 PROMPT_NOT_FOUND 码，实现取 INVALID_PARAMS=-32602，
 * 线路实际码由 t14 冻结，禁预填契约）。既有渲染异常（未声明变量/缺必填）
 * <b>原样透出 IAE 消息前缀</b>（§7.3：既有消息是被测对象的一部分，禁自造文案、禁包装）。</p>
 *
 * 判据来源：任务书 §5.2 H81／§5.4 H83／§7.3／§7.4；C3／C4／A-70 裁决。
 */
public final class EquipmentPromptProvider {

    private final PromptTemplateService service;

    public EquipmentPromptProvider(PromptTemplateService service) {
        if (service == null) {
            throw new IllegalStateException("EquipmentPromptProvider 需要既有 PromptTemplateService 实例"
                    + "（委派三重过滤与渲染链，禁 mcp 包自造装载/渲染，D183 同形态）");
        }
        this.service = service;
    }

    /**
     * H81 两支 Prompt 定义。清单顺序=name 字典序（确定性；契约件注记，同资源面口径）。
     * 数据漂移处置：白名单支在仓储中不存在/已删除/已停用 → <b>该支跳过并 WARN</b>，
     * 不带半成品上线路——这正是 R-8"DISABLED/deleted 不得出现在清单"的落码形态，
     * 属"表里有不等于该暴露"（§14 记忆简语第三句）。
     */
    public List<McpSchema.Prompt> promptDefinitions() {
        List<String> names = new ArrayList<>(McpLocalSpec.PROMPT_NAMES);
        names.sort(Comparator.naturalOrder());
        List<McpSchema.Prompt> defs = new ArrayList<>(names.size());
        for (String name : names) {
            PromptTemplateView view;
            try {
                view = service.detail(name);
            } catch (IllegalArgumentException missing) {
                System.err.println("[d66-mcp] prompt definition drift, skip: " + name
                        + " (" + missing.getClass().getSimpleName() + ")");
                continue;
            }
            if (!TemplateStatus.ENABLED.name().equals(view.status())) {
                System.err.println("[d66-mcp] prompt definition not ENABLED, skip: " + name
                        + " status=" + view.status());
                continue;
            }
            List<McpSchema.PromptArgument> args = new ArrayList<>(view.variables().size());
            for (var v : view.variables()) {
                // 4 参显式形态（name, title=null, description, required）——陷阱二规避，见类 javadoc。
                args.add(new McpSchema.PromptArgument(v.name(), null, v.description(), v.required()));
            }
            defs.add(new McpSchema.Prompt(name, null, view.description(), List.copyOf(args)));
        }
        return List.copyOf(defs);
    }

    /**
     * 协议入口（handler 第二参是 {@code GetPromptRequest} record——D187 同源陷阱）。
     *
     * <p>返回形态（C4/A-70 已裁）：单条 {@code Role.USER} + {@code TextContent(渲染后正文)}——
     * SDK {@code Role} 枚举无 SYSTEM（D190），系统提示词语义由契约承担不由字段承担。</p>
     *
     * @throws McpError name 未命中白名单（固定串）
     * @throws IllegalArgumentException 既有渲染链异常<b>原样透出</b>（未声明变量/缺必填/
     *         停用/不存在）；其线路信封形态由 t14 实测冻结后写入契约
     */
    public McpSchema.GetPromptResult get(McpSchema.GetPromptRequest request) {
        String name = request == null ? null : request.name();
        if (name == null || !McpLocalSpec.PROMPT_NAMES.contains(name)) {
            // 未命中：零下游触达。码取 INVALID_PARAMS（SDK 无专用码，D188；-32602 归属待 t14 实测复核）。
            throw McpError.builder(McpSchema.ErrorCodes.INVALID_PARAMS)
                    .message(McpLocalSpec.PROMPT_NOT_FOUND_MESSAGE)
                    .build();
        }
        // 实体+三重过滤：resolveEnabledRoleTemplate 内含封闭场景集/存在性/ENABLED 校验，
        // 白名单两支为其子集方向断言由 McpResourcePermissionTest 机检（G-7 方向尺）。
        PromptTemplateEntity entity = service.resolveEnabledRoleTemplate(name);
        String rendered = service.render(entity, request.arguments());
        McpSchema.PromptMessage message = new McpSchema.PromptMessage(McpSchema.Role.USER,
                new McpSchema.TextContent(rendered));
        return new McpSchema.GetPromptResult(entity.getDescription(), List.of(message));
    }
}
