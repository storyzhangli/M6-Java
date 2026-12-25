/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D72_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */// [D60-R01] 测试类 #1/11（§9.1）：客户端五键配置矩阵——值域落点必须 McpLocalProperties#validate()（D201）。
package com.zl.d72.mcp;

import com.zl.d72.mcp.McpClientAssemblyFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 代际归属：M5-Java / D60「Spring AI MCP Client 集成」（2026-12）。
 * 判据来源：任务书 §7.1 值域表、§9.1-#1、§9.2"非法超时须拒"反例守卫、C3 硬尺。
 * 断言纪律：全部经 {@code validate()} 出口裁决（禁在 Validator 上断值域——D201 定式）；
 * 越界异常只断类型与关键语义子串，不锁消息全文（消息全文入契约件用 R 系回填口径另记）。
 */
class McpClientConfigMatrixTest {

    /** 默认值等价现状（A-77 推荐形态：既有 12 s 常量降为默认值）。 */
    @Test
    @DisplayName("c1 默认值五键等价现状 12000/12000/5000/false/false")
    void defaultsMatchLegacyBehavior() {
        McpLocalProperties p = new McpLocalProperties();
        assertEquals(12000L, p.getClient().getRequestTimeoutMs());
        assertEquals(12000L, p.getClient().getInitializationTimeoutMs());
        assertEquals(5000L, p.getClient().getSpawnWaitMs());
        assertFalse(p.getClient().isToolsListChangedEnabled());
        assertFalse(p.getClient().isDialogBridgeEnabled());
        p.validate();
    }

    @Test
    @DisplayName("c2 request-timeout-ms=0 拒（下限 1000）")
    void zeroRequestTimeoutRejected() {
        McpLocalProperties p = McpClientAssemblyFixture.props(false, false, 0, 12000, false, false);
        assertThrows(IllegalStateException.class, p::validate);
    }

    @Test
    @DisplayName("c3 request-timeout-ms=999 拒（下界开区间）")
    void belowMinRequestTimeoutRejected() {
        McpLocalProperties p = McpClientAssemblyFixture.props(false, false, 999, 12000, false, false);
        assertThrows(IllegalStateException.class, p::validate);
    }

    @Test
    @DisplayName("c4 request-timeout-ms=1000 通过（下界闭值）")
    void minRequestTimeoutAccepted() {
        McpLocalProperties p = McpClientAssemblyFixture.props(false, false, 1000, 1000, false, false);
        p.validate();
        assertEquals(1000L, p.getClient().getRequestTimeoutMs());
    }

    /** C3 硬尺核心：client == server 即拒（必须严格小于，12 s < 20 s 的同族语义）。 */
    @Test
    @DisplayName("c5 request-timeout-ms == server 拒（C3 硬尺 client<server）")
    void requestTimeoutEqualToServerRejected() {
        McpLocalProperties p = McpClientAssemblyFixture.props(false, false, 20000, 12000, false, false);
        assertThrows(IllegalStateException.class, p::validate);
    }

    @Test
    @DisplayName("c6 request-timeout-ms > server 拒（12s 短尺的反面：21000）")
    void requestTimeoutAboveServerRejected() {
        McpLocalProperties p = McpClientAssemblyFixture.props(false, false, 21000, 12000, false, false);
        assertThrows(IllegalStateException.class, p::validate);
    }

    @Test
    @DisplayName("c7 initialization > request 拒（§7.1 尺2）")
    void initAboveRequestRejected() {
        McpLocalProperties p = McpClientAssemblyFixture.props(false, false, 5000, 6000, false, false);
        assertThrows(IllegalStateException.class, p::validate);
    }

    @Test
    @DisplayName("c8 initialization=999 拒（尺2 下限）")
    void initBelowMinRejected() {
        McpLocalProperties p = McpClientAssemblyFixture.props(false, false, 12000, 999, false, false);
        assertThrows(IllegalStateException.class, p::validate);
    }

    @Test
    @DisplayName("c9 spawn-wait 499/30001 双界外拒，500/30000 界内过（尺3）")
    void spawnWaitBounds() {
        McpLocalProperties low = McpClientAssemblyFixture.props(false, false, 12000, 12000, false, false);
        low.getClient().setSpawnWaitMs(499);
        assertThrows(IllegalStateException.class, low::validate);
        McpLocalProperties high = McpClientAssemblyFixture.props(false, false, 12000, 12000, false, false);
        high.getClient().setSpawnWaitMs(30001);
        assertThrows(IllegalStateException.class, high::validate);
        McpLocalProperties edge = McpClientAssemblyFixture.props(false, false, 12000, 12000, false, false);
        edge.getClient().setSpawnWaitMs(30000);
        edge.validate();
    }

    /** §9.3 负向 3：桥开而 device-tool 关=假通配置，必须 validate 拒。 */
    @Test
    @DisplayName("c10 bridge=true 且 device-tool=false 拒启（§9.3-3）")
    void bridgeWithoutDeviceToolRejected() {
        McpLocalProperties p = McpClientAssemblyFixture.props(true, false, 12000, 12000, false, true);
        IllegalStateException err = assertThrows(IllegalStateException.class, p::validate);
        assertTrue(err.getMessage().contains("device-tool"), "消息须点出依赖键: " + err.getMessage());
    }

    @Test
    @DisplayName("c11 bridge=true 且 device-tool=true 组合放行（合法开启态）")
    void bridgeWithDeviceToolAccepted() {
        McpLocalProperties p = McpClientAssemblyFixture.props(true, true, 12000, 12000, true, true);
        p.validate();
        assertTrue(p.getClient().isToolsListChangedEnabled());
        assertTrue(p.getClient().isDialogBridgeEnabled());
    }

    /** 键-码互证（G-5 六行之一）：子进程三级回落必须消费同名键（sysprop 长键）。 */
    @Test
    @DisplayName("c12 fromSystemProperties 读 client 超时键（键-码互证，G-5）")
    void subprocessPathReadsClientKeys() {
        System.setProperty("d72.mcp.client.request-timeout-ms", "1500");
        System.setProperty("d72.mcp.client.initialization-timeout-ms", "1500");
        try {
            McpLocalProperties p = McpLocalProperties.fromSystemProperties();
            assertEquals(1500L, p.getClient().getRequestTimeoutMs());
            assertEquals(1500L, p.getClient().getInitializationTimeoutMs());
        } finally {
            System.clearProperty("d72.mcp.client.request-timeout-ms");
            System.clearProperty("d72.mcp.client.initialization-timeout-ms");
        }
    }
}
