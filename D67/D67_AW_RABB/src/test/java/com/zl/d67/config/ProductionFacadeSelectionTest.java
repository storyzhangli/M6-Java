/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D67_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   （按 R3 裁决统一为 MCP 封板，不再保留上一代字样，避免阅读时的代际混淆）。
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */package com.zl.d67.config;

import com.zl.d67.mcp.McpLocalProperties;
import com.zl.d67.tool.meta.ToolDescriptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 代际归属：M5-Java / R2-①（生产装配位的门面集合筛选，用户裁决①备选）。
 *
 * <p>要闭合的两个事实：①此前 {@code McpLocalServerMain} 只在 device-tool 开启时走生产装配，
 * native-tools 开启态在生产进程路径<b>根本没接门面集合</b>；②{@code expose-disabled} 键已读取
 * 却无装配方过滤（D260），开启态会把三态已关的工具写进 {@code tools/list}，调用必然回
 * {@code DISABLED}——即"暴露一支假能力"。本件锁住筛选真值。</p>
 *
 * <p>落 config 包的原因：{@code selectFacadeDescriptors} 是包私有静态决策函数，
 * 跨包不可见即测试也拿不到——同包是唯一能机检它的位置。</p>
 */
class ProductionFacadeSelectionTest {

    private static final String SOURCE = "d67-r2-selection";

    /** 三态开关环境夹具：只放显式给值的键，其余走 getProperty 的 false 默认。 */
    private static StandardEnvironment env(Boolean t3, Boolean t4, Boolean t5, Boolean draft) {
        Map<String, Object> m = new HashMap<>();
        if (t3 != null) {
            m.put(ToolDescriptor.T3_ENABLED_KEY, t3);
        }
        if (t4 != null) {
            m.put(ToolDescriptor.T4_ENABLED_KEY, t4);
        }
        if (t5 != null) {
            m.put(ToolDescriptor.T5_ENABLED_KEY, t5);
        }
        if (draft != null) {
            m.put(ToolDescriptor.T6_ENABLED_KEY, draft);
        }
        StandardEnvironment e = new StandardEnvironment();
        e.getPropertySources().addFirst(new MapPropertySource(SOURCE, m));
        return e;
    }

    private static McpLocalProperties.NativeTools nt(boolean enabled, boolean exposeDisabled) {
        McpLocalProperties.NativeTools n = new McpLocalProperties.NativeTools();
        n.setEnabled(enabled);
        n.setExposeDisabled(exposeDisabled);
        return n;
    }

    private static List<String> names(List<ToolDescriptor> picked) {
        return picked.stream().map(ToolDescriptor::name).toList();
    }

    /** s1：配置段缺席＝不装配（禁把 null 当"默认全开"）。 */
    @Test
    @DisplayName("s1 nt=null：空集合（缺配置不猜默认）")
    void nullConfigSelectsNothing() {
        assertEquals(0, McpServerProductionAssembly.selectFacadeDescriptors(null, false, env(null, null, null, null)).size());
    }

    /** s2：总闸关闭＝空集合，与 ServerMain 的旁路分支同判据。 */
    @Test
    @DisplayName("s2 enabled=false：空集合（生产入口不会装配门面）")
    void disabledSelectsNothing() {
        List<ToolDescriptor> picked =
                McpServerProductionAssembly.selectFacadeDescriptors(nt(false, true), true, env(true, true, true, true));
        assertEquals(0, picked.size());
    }

    /** s3：开启态但三态全关且不暴露禁用态＝只留无开关键的两支（T1/T2）。 */
    @Test
    @DisplayName("s3 D260 结案：三态全关时禁用工具不进 tools/list")
    void disabledToolsAreNotExposed() {
        List<String> got = names(McpServerProductionAssembly
                .selectFacadeDescriptors(nt(true, false), false, env(null, null, null, null)));
        assertEquals(2, got.size(), "实测口径：仅 T1/T2 无三态开关键");
        assertTrue(got.contains(ToolDescriptor.T1.name()));
        assertTrue(got.contains(ToolDescriptor.T2.name()));
        assertTrue(!got.contains(ToolDescriptor.T5.name()), "T5 默认关且 expose-disabled=false，不得暴露");
    }

    /** s4：显式要求暴露禁用态＝六支全进（运维可见性优先，调用回 DISABLED）。 */
    @Test
    @DisplayName("s4 expose-disabled=true：六支全进（运维形态由调用方显式选）")
    void exposeDisabledKeepsAllSix() {
        List<String> got = names(McpServerProductionAssembly
                .selectFacadeDescriptors(nt(true, true), false, env(null, null, null, null)));
        assertEquals(6, got.size(), "口径：ToolDescriptor.all() 六支");
    }

    /** s5：device-tool 已代表 T1＝门面侧去重（否则撞 McpLocalServer 的重复名拒启）。 */
    @Test
    @DisplayName("s5 T1 去重：device-tool 开启时门面不含 T1，避免重名拒启")
    void t1IsDeduplicatedWhenDeviceToolEnabled() {
        List<String> withDt = names(McpServerProductionAssembly
                .selectFacadeDescriptors(nt(true, true), true, env(null, null, null, null)));
        assertEquals(5, withDt.size());
        assertTrue(!withDt.contains(ToolDescriptor.T1.name()), "重叠必须由装配方去重，禁依赖 SDK 覆盖行为");
    }

    /** s6：单支开闸即入选（三态键的唯一读取口生效）。 */
    @Test
    @DisplayName("s6 app.tool.t5.enabled=true：T5 入选，其余禁用态仍不进")
    void singleEnabledKeyAdmitsThatTool() {
        List<String> got = names(McpServerProductionAssembly
                .selectFacadeDescriptors(nt(true, false), false, env(null, null, true, null)));
        assertEquals(3, got.size());
        assertTrue(got.contains(ToolDescriptor.T5.name()));
        assertTrue(!got.contains(ToolDescriptor.T3.name()));
    }

    /** s7：保序——注册面顺序恒等于描述符登记序，禁出现装配相关的顺序漂移。 */
    @Test
    @DisplayName("s7 保序：入选顺序＝ToolDescriptor.all() 顺序")
    void selectionKeepsDescriptorOrder() {
        List<String> got = names(McpServerProductionAssembly
                .selectFacadeDescriptors(nt(true, true), false, env(null, null, null, null)));
        List<String> all = ToolDescriptor.all().stream().map(ToolDescriptor::name).toList();
        assertEquals(all, got);
    }

    /** s8：阳性对照——若描述符面不再有 4 支带开关键，本件的筛选断言形同虚设，必须报警。 */
    @Test
    @DisplayName("s8 阳性对照：带三态键的描述符恰 4 支（尺的有效性前提）")
    void fourDescriptorsHaveEnabledKeys() {
        long withKey = ToolDescriptor.all().stream().filter(ToolDescriptor::hasEnabledKey).count();
        assertEquals(4, withKey, "口径：ToolDescriptor 中 hasEnabledKey()==true 的支数（T3/T4/T5/T6）");
    }

    /**
     * s9（R2 回归锁）：拒装消息必须以<b>实际触发生产装配的开关名</b>起始。
     * 缘起——R2-① 把身份前提从 device-tool 独享扩为三闸或，我随后把消息改成中文起句，
     * 全量跑时撞断迁入件 McpConfigAbsenceMatrixTest.k3 格13 的既有判据（expected true but false）。
     * 该判据不是文案偏好：运维与测试都按"前缀＝开关名"定位是哪一路开了装配，故本臂把它锁成契约。
     */
    @Test
    @DisplayName("s9 拒装前缀契约：三种触发源各自以本开关名起始（禁中文起句破坏机器判读）")
    void refusalMessageStartsWithTriggeringSwitch() {
        assertRefusalPrefix("device-tool.enabled=true", true, false, false);
        assertRefusalPrefix("native-tools.enabled=true", false, true, false);
        assertRefusalPrefix("resource.enabled=true", false, false, true);
    }

    /** 身份键留空即命中闸（闸在容器启动之前，零 Spring 成本）。 */
    private static void assertRefusalPrefix(String expect, boolean dt, boolean nt, boolean res) {
        McpLocalProperties p = new McpLocalProperties();
        p.setEnabled(true);
        p.getDeviceTool().setEnabled(dt);
        p.getNativeTools().setEnabled(nt);
        p.getResource().setEnabled(res);
        p.getDeviceTool().setBindUserId("");
        p.getDeviceTool().setBindTenantId("");
        McpServerProductionAssembly.AssemblyRefusal ex = org.junit.jupiter.api.Assertions.assertThrows(
                McpServerProductionAssembly.AssemblyRefusal.class,
                () -> McpServerProductionAssembly.assemble(p),
                "开关开启而身份未绑必须拒装（fail-closed）: dt=" + dt + " nt=" + nt + " res=" + res);
        assertTrue(ex.getMessage().startsWith(expect),
                "拒装消息须以 " + expect + " 起始，实际: " + ex.getMessage());
    }
}