/* 迁入注记（MCP 阶段验收代 · R3 备选裁决）：本件复制自上一代同名测试件（源模块目录
   D62_MCP_NATIVE，本代模块目录 D71_MCP_PA），仅做代际标识符替换与指称统一，
   测试语义、用例数与断言零改动。替换面：包名与反射 FQN、系统属性键前缀、stderr 前缀、
   子进程回收方法名、夹具标识、源码互证路径、环境变量名，以及正文全部大写代际指称
   
   更早代际标识（D60、D61 等）未纳入本轮统一，保持原样；本注记保留源代名属必要归属声明。
   源代真实裁决归属以 docs\evidence\D62\ 与文档1 §2 迁移说明为准。 */package com.zl.d71.mcp;

import com.zl.d71.access.AccessProperties;
import com.zl.d71.access.AuthContext;
import com.zl.d71.access.AuthRole;
import com.zl.d71.access.PermissionScope;
import com.zl.d71.knowledge.KnowledgeChunk;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 代际归属：M5-Java / R2-②（资源面同源身份门禁，用户裁决②推荐路径 B）。
 *
 * <p>要闭合的事实：{@code FaultManualResourceProvider#read} 此前只有 URI 白名单、<b>零身份判定</b>，
 * 而 T2 执行体有 H3 fail-closed，两侧同源（同一语料）→ 经 {@code resources/read} 即可旁路工具面
 * 权限判定拿到整篇正文。本件锁的是"缺可信身份不得放行"。</p>
 *
 * <p>关键设计（不是加一句 if 就完事）：判定<b>先于</b>白名单与语料读取，故本件用<b>计数型
 * {@link Supplier}</b> 断言"拒绝时快照零读取"——这是"拒绝时业务查询未执行"在资源面的等价形态。</p>
 */
class ResourceIdentityGateTest {

    private static final String SENTINEL = "*";
    private static final String DOC = "DOC-CNC-COOLING-001";
    private static final String URI = McpLocalSpec.RESOURCE_URI_PREFIX + DOC;

    /** 计数型快照供给：读一次加一，用于证明拒绝路径零触达下游。 */
    private static final class Counting implements Supplier<List<KnowledgeChunk>> {
        private final AtomicInteger reads = new AtomicInteger();

        @Override
        public List<KnowledgeChunk> get() {
            reads.incrementAndGet();
            return List.of(new KnowledgeChunk(DOC, DOC + "-C1", "冷却系统故障手册", "corpus",
                    "第 1 章", 1, "检查冷却液液位与泵运转状态。", null));
        }

        int value() {
            return reads.get();
        }
    }

    private static AccessProperties access(boolean enabled) {
        AccessProperties a = new AccessProperties();
        a.setEnabled(enabled);
        return a;
    }

    private static AuthContext auth(String user, String tenant, String dept) {
        return new AuthContext(user, tenant, dept, Set.of("DEV-A1"), AuthRole.USER);
    }

    private static FaultManualResourceProvider provider(Supplier<List<KnowledgeChunk>> snapshot,
                                                        AccessProperties access,
                                                        McpPrincipalBinding binding) {
        return new FaultManualResourceProvider(McpJsonDefaults.getMapper(), snapshot, 4000, access, binding);
    }

    private static McpSchema.ReadResourceRequest read(String uri) {
        return new McpSchema.ReadResourceRequest(uri);
    }

    /** g1：enabled=true 而 binding 缺席（宿主未绑定身份）→ 拒，且语料快照零读取。 */
    @Test
    @DisplayName("g1 缺可信身份：-32003 拒绝，快照零读取（不进入正文装配）")
    void absentIdentityIsDeniedWithoutTouchingCorpus() {
        Counting snapshot = new Counting();
        FaultManualResourceProvider p = provider(snapshot, access(true), null);
        McpError err = assertThrows(McpError.class, () -> p.read(read(URI)));
        assertEquals(McpLocalSpec.RESOURCE_DENIED_CODE, err.getJsonRpcError().code().intValue(),
                "身份门禁必须落独立码，禁与 NOT_FOUND 同码");
        assertEquals(McpLocalSpec.RESOURCE_DENIED_MESSAGE, err.getJsonRpcError().message());
        assertEquals(0, snapshot.value(), "拒绝必须早于语料读取（等价于'业务查询未执行'）");
    }

    /** g2：有身份但权限域缺席（绕过 {@code McpPrincipalBinding.of} 直构 record）→ 拒。 */
    @Test
    @DisplayName("g2 有身份无权限域：不自造代数、不齐备即拒")
    void authWithoutScopeIsDenied() {
        AuthContext a = auth("d71e2eUser", "D71E2E", "D71-DEPT-A");
        McpPrincipalBinding broken = new McpPrincipalBinding(a, null, "d71-res-gate", null, null, null);
        Counting snapshot = new Counting();
        FaultManualResourceProvider p = provider(snapshot, access(true), broken);
        assertFalse(broken.isSelfConsistent(), "前提：该绑定形态本就不同源");
        McpError err = assertThrows(McpError.class, () -> p.read(read(URI)));
        assertEquals(McpLocalSpec.RESOURCE_DENIED_CODE, err.getJsonRpcError().code().intValue());
        assertEquals(0, snapshot.value());
    }

    /** g3：错主绑定（A 的身份＋B 的权限域）→ 拒；权限代数仍由 PermissionScope 单源判定。 */
    @Test
    @DisplayName("g3 跨绑定：A 身份配 B 权限域即拒，杜绝以他人可见域作答")
    void crossBindingIsDenied() {
        AuthContext a = auth("d71e2eUserA", "D71E2E", "D71-DEPT-A");
        AuthContext b = auth("d71e2eUserB", "D71E2E", "D71-DEPT-B");
        PermissionScope scopeB = PermissionScope.of(b, SENTINEL);
        McpPrincipalBinding crossed = new McpPrincipalBinding(a, scopeB, "d71-res-gate", null, null, null);
        Counting snapshot = new Counting();
        FaultManualResourceProvider p = provider(snapshot, access(true), crossed);
        McpError err = assertThrows(McpError.class, () -> p.read(read(URI)));
        assertEquals(McpLocalSpec.RESOURCE_DENIED_CODE, err.getJsonRpcError().code().intValue());
        assertEquals(0, snapshot.value());
    }

    /** g4：enabled=false 的明确运行模式（开发态）——与"生产安全模式"区分，不静默放行生产。 */
    @Test
    @DisplayName("g4 access.enabled=false：明确运行模式放行（区别于安全模式，非默认宽松）")
    void disabledAccessModeReadsThrough() {
        Counting snapshot = new Counting();
        FaultManualResourceProvider p = provider(snapshot, access(false), null);
        McpSchema.ReadResourceResult r = p.read(read(URI));
        assertNotNull(r.contents());
        assertEquals(1, r.contents().size(), "口径：单元素 contents（§8.2 实测）");
        assertTrue(snapshot.value() >= 1, "放行路径必然读快照，与 g1 的零读取构成对照");
    }

    /** g5：合法绑定（经 of() 派生）→ 正常取正文，证明门禁不是无条件拦截。 */
    @Test
    @DisplayName("g5 合法绑定：放行且正文为 H82 八字段数组")
    void selfConsistentBindingReadsContent() {
        AccessProperties props = access(true);
        AuthContext a = auth("d71e2eUser", "D71E2E", "D71-DEPT-A");
        McpPrincipalBinding ok = McpPrincipalBinding.of(a, props, "d71-res-gate", null, null, null);
        assertTrue(ok.isSelfConsistent(), "前提：经 of() 装配必自洽");
        Counting snapshot = new Counting();
        McpSchema.ReadResourceResult r = provider(snapshot, props, ok).read(read(URI));
        String text = ((McpSchema.TextResourceContents) r.contents().get(0)).text();
        assertTrue(text.contains(DOC), "正文必须含被请求文档标识: " + text);
        assertTrue(text.contains("excerpt") && text.contains("chunkId"), "H82 字段齐备");
    }

    /** g6：门禁<b>先于</b>白名单——恶意 URI 加缺身份必须落 DENIED，不得落 NOT_FOUND。 */
    @Test
    @DisplayName("g6 判定顺序：未授权者不得用错误码差异枚举资源清单")
    void gateRunsBeforeWhitelist() {
        String hostile = McpLocalSpec.RESOURCE_URI_PREFIX + "../../../etc/passwd";
        Counting snapshot = new Counting();
        FaultManualResourceProvider p = provider(snapshot, access(true), null);
        McpError err = assertThrows(McpError.class, () -> p.read(read(hostile)));
        assertEquals(McpLocalSpec.RESOURCE_DENIED_CODE, err.getJsonRpcError().code().intValue(),
                "若回 -32002 说明白名单先于身份判定，探测者可据此枚举资源");
        assertEquals(0, snapshot.value());
    }

    /** g7：固定串纪律——拒绝消息不得回显被请求 URI（H83 延伸）。 */
    @Test
    @DisplayName("g7 拒绝消息为固定串，不回显输入 URI")
    void denialMessageDoesNotEchoInput() {
        String hostile = McpLocalSpec.RESOURCE_URI_PREFIX + "PROBE-SECRET-MARKER";
        FaultManualResourceProvider p = provider(new Counting(), access(true), null);
        McpError err = assertThrows(McpError.class, () -> p.read(read(hostile)));
        String msg = err.getJsonRpcError().message();
        assertEquals(McpLocalSpec.RESOURCE_DENIED_MESSAGE, msg);
        assertFalse(msg.contains("PROBE-SECRET-MARKER"), "拒绝消息禁回显探测输入");
    }

    /** g8：编译期锁——无门禁的三参构造必须非 public（跨包含 config 包无法绕过）。 */
    @Test
    @DisplayName("g8 构造可见性尺：三参无门禁构造非 public，生产装配位只能走五参")
    void ungatedConstructorIsNotPublic() {
        int nonPublicThreeArg = 0;
        int publicFiveArg = 0;
        for (Constructor<?> c : FaultManualResourceProvider.class.getDeclaredConstructors()) {
            if (c.getParameterCount() == 3) {
                assertFalse(Modifier.isPublic(c.getModifiers()),
                        "三参无门禁构造必须降为包私有，否则 config 包可绕过身份门禁");
                nonPublicThreeArg++;
            }
            if (c.getParameterCount() == 5 && Modifier.isPublic(c.getModifiers())) {
                publicFiveArg++;
            }
        }
        assertTrue(nonPublicThreeArg >= 1, "口径：三参构造声明数（含 corpus 与 Supplier 两形）");
        assertEquals(1, publicFiveArg, "口径：public 五参构造应恰 1 个（corpus 形态，生产唯一入口）");
    }

    /** g9：夹具无权限面形态（access=null）仍可读——但同包专用，与 g8 合起来构成"生产不可达"闭环。 */
    @Test
    @DisplayName("g9 access=null：夹具形态不参与判定（仅同包可达，由 g8 锁生产不可用）")
    void nullAccessMeansNoGate() {
        Counting snapshot = new Counting();
        McpSchema.ReadResourceResult r = provider(snapshot, null, null).read(read(URI));
        assertEquals(1, r.contents().size());
        assertTrue(snapshot.value() >= 1);
    }
}