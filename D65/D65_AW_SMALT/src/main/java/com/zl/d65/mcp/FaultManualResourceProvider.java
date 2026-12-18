package com.zl.d65.mcp;

import com.zl.d65.access.AccessProperties;
import com.zl.d65.access.AuthContext;
import com.zl.d65.access.PermissionScope;
import com.zl.d65.knowledge.KnowledgeChunk;
import com.zl.d65.knowledge.KnowledgeCorpus;
import com.zl.d65.mcp.McpLocalSpec;
import com.zl.d65.mcp.McpPrincipalBinding;
import com.zl.d65.mcp.McpPrincipalConsistency;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 只读故障手册资源门面（「MCP 资源/Prompt 与工具边界」，任务书 §7.1/§7.2/§7.3）。
 *
 * <p><b>定位：纯门面，零业务逻辑，零文件系统原语（G-1 本代最高级门禁的落码形态）</b>。
 * 正文唯一来源=注入的 {@link KnowledgeCorpus} 不可变快照（D195：既有 classpath 装载链，
 * 本包禁重复装载、禁改读文件）；本类代码区与注释区均不出现 NIO 路径类型、
 * 文件流类型等文件系统原语字面（禁词清单以 {@code McpPathPrimitiveGuardTest} 为权威源）——
 * "不把整个文件系统开放给模型"在此写成硬约束。</p>
 *
 * <p><b>URI 命中纪律（H80）</b>：{@link McpLocalSpec#RESOURCE_URI_PREFIX} + 三支 documentId
 * 的<b>精确串相等</b>。不 trim、不 lower、不做 URI 解析——任何规范化都会让
 * {@code ../}、百分号编码、大小写变体在"看起来被拒"与"实际命中"之间产生缝隙
 * （任务书 §5.1(b)"规范化即攻击面"）。未命中一律走固定串 {@code McpError}
 * （{@code RESOURCE_NOT_FOUND=-32002}，SDK 静态工厂实测在册），<b>不回显被请求 URI</b>
 * ——错误消息回显探测输入等于给攻击者反馈通道（对齐 render :193 不回显输入全文的既有纪律）。</p>
 *
 * <p><b>未命中不读盘</b>：白名单判定先于且独立于任何下游调用（§4 硬约束 1 的代码形态）；
 * 即使快照为空的极端装配序也不会让非法 URI 触达过滤逻辑。</p>
 *
 * <p><b>正文口径（H82）</b>：八字段封闭有序数组（documentId/title/sourceType/url/chunkId/
 * section/page/excerpt），序列化统一走 {@link McpJsonMapper}（KP86/D148 纪律，禁 new 具体实现）。
 * 预算 {@code max-chars}：超出时从队尾整段剔除、最后一段截 excerpt，逐段收敛（真实语料
 * 单文档 &lt;2 KB 不触发；生效性由合成夹具臂证明——质量报告须标"真实数据不触发"）。</p>
 *
 * <p><b>测试可见的快照供给形态</b>：包私有构造收 {@code Supplier<List<KnowledgeChunk>>}，
 * 与生产构造（收 {@link KnowledgeCorpus}）共用同一读取体——合成超长语料只能来自内存构造
 * （§1.11 限额可测性提示），禁向 classpath 塞临时文件（那会引入 FS 写面）。</p>
 *
 * 判据来源：任务书 §5.1 H80／§5.3 H82／§7.1～§7.3；守卫 G-1/G-2/G-3/G-7。
 */
public final class FaultManualResourceProvider {

    private final McpJsonMapper mapper;

    /** 片段快照供给（生产=corpus::allChunks 延迟取，装配序安全：server 构造期语料可能未 load）。 */
    private final Supplier<List<KnowledgeChunk>> snapshot;

    private final int maxChars;

    /**
     * 资源面权限配置（R2-②）：{@code null}＝夹具无权限面形态（仅同包测试可达）；
     * 非 null 且 {@code enabled=true} 时 read 必须有可信身份，否则先于白名单即拒。
     */
    private final AccessProperties access;

    /** 装配期身份绑定快照（通道①，与工具面同源；本类不自造第二套权限代数）。 */
    private final McpPrincipalBinding binding;

    /**
     * 生产形态（唯一公开构造）：委派既有语料链（D195）＋资源面身份门禁（R2-②）。
     *
     * <p>{@code access}/{@code binding} 允许为 null（分别表示"无权限面"与"无绑定身份"），
     * 但 {@code access.isEnabled()=true} 而 binding 缺可信身份时 {@link #read} 必拒——
     * 把"漏传身份"暴露成拒绝而不是静默放行（对齐 T2 H3 与 D60 R2 P0-1 同判据）。</p>
     */
    public FaultManualResourceProvider(McpJsonMapper mapper, KnowledgeCorpus corpus, int maxChars,
                                       AccessProperties access, McpPrincipalBinding binding) {
        this(mapper, requireCorpus(corpus)::allChunks, maxChars, access, binding);
    }

    /**
     * 无门禁夹具形态——<b>刻意包私有</b>：跨包（含生产装配位 {@code config} 包）无法构造
     * 无门禁实例，"忘记传权限配置"在编译期就被拦住，而不是留一个静默放行的运行期分支。
     */
    FaultManualResourceProvider(McpJsonMapper mapper, KnowledgeCorpus corpus, int maxChars) {
        this(mapper, corpus, maxChars, null, null);
    }

    /**
     * 测试形态：内存合成快照（超长截断臂专用；生产装配位一律走 corpus 形态——G-1/D195 尺下
     * 直给快照是唯一可控的漂移注入通道）。
     */
    FaultManualResourceProvider(McpJsonMapper mapper, Supplier<List<KnowledgeChunk>> snapshot, int maxChars) {
        this(mapper, snapshot, maxChars, null, null);
    }

    /**
     * 夹具全参形态（包私有）：允许同包测试注入 {@code access}／{@code binding} 以断言身份门禁，
     * 并配合计数型 {@code Supplier} 证明"拒绝时语料快照零读取"（生产侧一律走 corpus 五参构造）。
     */
    FaultManualResourceProvider(McpJsonMapper mapper, Supplier<List<KnowledgeChunk>> snapshot,
                                int maxChars, AccessProperties access, McpPrincipalBinding binding) {
        if (mapper == null || snapshot == null) {
            throw new IllegalStateException("FaultManualResourceProvider 需要 mapper 与快照供给"
                    + "（null=装配错误，禁降级为空资源形态）");
        }
        this.mapper = mapper;
        this.snapshot = snapshot;
        this.maxChars = maxChars;
        this.access = access;
        this.binding = binding;
    }

    private static KnowledgeCorpus requireCorpus(KnowledgeCorpus corpus) {
        if (corpus == null) {
            throw new IllegalStateException("FaultManualResourceProvider 需要既有 KnowledgeCorpus 实例"
                    + "（委派 classpath 单源装载链，禁降级直读文件，D195）");
        }
        return corpus;
    }

    /**
     * H80 三支资源定义（不含 handler 数据，正文读取在 read 时点）。
     * 顺序=白名单字典序（确定性输出；契约件注明"清单顺序=字典序，非 H80 表序"）。
     * {@code size}/{@code annotations} 不填（H80(d)：填了即新增未实测字段）。
     */
    public List<McpSchema.Resource> resourceDefinitions() {
        List<String> ids = new ArrayList<>(McpLocalSpec.RESOURCE_DOCUMENT_IDS);
        ids.sort(Comparator.naturalOrder());
        List<McpSchema.Resource> defs = new ArrayList<>(ids.size());
        for (String docId : ids) {
            defs.add(McpSchema.Resource.builder()
                    .uri(McpLocalSpec.RESOURCE_URI_PREFIX + docId)
                    .name(docId)
                    .title(titleOf(docId))
                    .description("只读故障手册资源（教学夹具）：" + docId
                            + "；正文为 H82 八字段 JSON 数组，来源 KnowledgeCorpus classpath 单源")
                    .mimeType(McpLocalSpec.RESOURCE_MIME_TYPE)
                    .build());
        }
        return List.copyOf(defs);
    }

    /**
     * 协议入口（handler 第二参是 {@code ReadResourceRequest} record，不是 Map——D187）。
     *
     * @return 恒为单元素 contents 的 {@link McpSchema.ReadResourceResult}（§8.2 实测：
     *         本类<b>有</b>单参构造，与 ListToolsResult 结论相反，D191 禁外推）
     * @throws McpError URI 未命中白名单（固定串，不回显输入）；或白名单内但语料无对应
     *         documentId（数据漂移，H83 第 2 行：同一固定串，禁回落空内容）
     */
    public McpSchema.ReadResourceResult read(McpSchema.ReadResourceRequest request) {
        // R2-②：身份门禁先于白名单与任何下游触达——未授权者不得用错误消息差异枚举资源清单。
        requireTrustedIdentity();
        String uri = request == null ? null : request.uri();
        String docId = hitDocumentId(uri);
        if (docId == null) {
            // 未命中：零下游触达（§4 硬约束 1）。McpError.RESOURCE_NOT_FOUND 为 SDK 在册
            // 静态工厂（Function<String,McpError>），码实测 -32002（F-26/ErrorCodes 常量表）。
            throw McpError.RESOURCE_NOT_FOUND.apply(McpLocalSpec.RESOURCE_NOT_FOUND_MESSAGE);
        }
        List<KnowledgeChunk> filtered = snapshot.get().stream()
                .filter(c -> docId.equals(c.documentId()))
                .sorted(Comparator.comparing(KnowledgeChunk::chunkId))
                .toList();
        if (filtered.isEmpty()) {
            System.err.println("[d65-mcp] resource uri whitelisted but corpus drift: " + docId);
            throw McpError.RESOURCE_NOT_FOUND.apply(McpLocalSpec.RESOURCE_NOT_FOUND_MESSAGE);
        }
        String text = buildBudgetedJson(filtered);
        McpSchema.TextResourceContents contents =
                new McpSchema.TextResourceContents(uri, McpLocalSpec.RESOURCE_MIME_TYPE, text);
        return new McpSchema.ReadResourceResult(List.of(contents));
    }

    /**
     * 资源面身份门禁（H3 同源判据，R2-②）。
     *
     * <p>与 {@code FaultManualSearchTool#search} 的 fail-closed 同判据：{@code app.access.enabled=true}
     * 时受控身份与权限域必须齐备且同主，缺一即拒（禁降级匿名）。判定委托
     * {@link McpPrincipalBinding#isSelfConsistent()}，权限代数仍由 {@code PermissionScope} 单源，
     * 本类零新写布尔式。</p>
     *
     * <p><b>为什么不做 document 级过滤</b>：本轮 DB 实测 {@code knowledge_document} 中三支语料
     * documentId 的 {@code tenant_id/dept_id/device_id} <b>全为 NULL</b>，{@code DocumentScope.tagged()}
     * 恒 false → 走 {@code PermissionScope.matchesDocument} 会把三支合法资源全部判为"权限空间外"、
     * 功能直接失效。故本代只落身份存在性门禁，数据级过滤待语料打标后另代实施（登记 D261）。</p>
     */
    private void requireTrustedIdentity() {
        if (access == null || !access.isEnabled()) {
            return;
        }
        AuthContext auth = binding == null ? null : binding.auth();
        PermissionScope scope = binding == null ? null : binding.scope();
        if (auth == null || scope == null || !binding.isSelfConsistent()) {
            System.err.println("[d65-mcp] resource route=DENIED reason=untrusted-or-absent-identity subject="
                    + McpPrincipalConsistency.subjectDigest(auth == null ? null : auth.userId()));
            throw McpError.builder(McpLocalSpec.RESOURCE_DENIED_CODE)
                    .message(McpLocalSpec.RESOURCE_DENIED_MESSAGE)
                    .build();
        }
    }

    /** 精确串命中判定：仅接受与 {@code PREFIX+白名单支} 完全相等的 URI；其余（含 null/空）一律未命中。 */
    private static String hitDocumentId(String uri) {
        if (uri == null) {
            return null;
        }
        for (String docId : McpLocalSpec.RESOURCE_DOCUMENT_IDS) {
            if ((McpLocalSpec.RESOURCE_URI_PREFIX + docId).equals(uri)) {
                return docId;
            }
        }
        return null;
    }

    /** 标题取语料快照真实数据（同源禁另写文案）；数据漂移时回落 documentId 并 WARN。 */
    private String titleOf(String docId) {
        return snapshot.get().stream()
                .filter(c -> docId.equals(c.documentId()) && c.title() != null)
                .map(KnowledgeChunk::title)
                .findFirst()
                .orElseGet(() -> {
                    System.err.println("[d65-mcp] resource definition title drift, fallback name: " + docId);
                    return docId;
                });
    }

    /**
     * H82 八字段数组序列化 + maxChars 预算收敛。
     * 收敛顺序：先整段剔除（保首段）→ 仍超限则截断首段 excerpt → 直至入预算。
     * 序列化失败（record 字段不可映射属代码级事故）抛 IllegalStateException——
     * 这是服务端装配错误而非业务输入拒绝，允许升级为协议 INTERNAL_ERROR（与工具面 isError 通道分开）。
     */
    private String buildBudgetedJson(List<KnowledgeChunk> chunks) {
        List<KnowledgeChunk> working = new ArrayList<>(chunks);
        String text = serialize(working);
        while (text.length() > maxChars && working.size() > 1) {
            working.remove(working.size() - 1);
            text = serialize(working);
        }
        if (text.length() > maxChars) {
            // 单段仍超限：截 excerpt 重算（其余七字段为短标识，按最小结构 64 字符预留）。
            KnowledgeChunk only = working.get(0);
            int room = Math.max(0, maxChars - structuralOverhead(only));
            String cut = only.excerpt() == null ? "" : only.excerpt().substring(0,
                    Math.min(only.excerpt().length(), room));
            working.set(0, new KnowledgeChunk(only.documentId(), only.chunkId(), only.title(),
                    only.sourceType(), only.section(), only.page(), cut, only.url()));
            text = serialize(working);
            System.err.println("[d65-mcp] resource excerpt truncated to budget, len=" + text.length());
        }
        return text;
    }

    /** 截 excerpt 时不可压缩的结构开销（其余字段+JSON 标点），保守取 64/字段族+chunkId 等实值长度。 */
    private static int structuralOverhead(KnowledgeChunk c) {
        return ("[{\"documentId\":\"\",\"title\":\"\",\"sourceType\":\"\",\"url\":null,"
                + "\"chunkId\":\"\",\"section\":\"\",\"page\":null,\"excerpt\":\"\"}]").length()
                + len(c.documentId()) + len(c.chunkId()) + len(c.title()) + len(c.sourceType())
                + len(c.section()) + len(c.excerpt() == null ? "" : "");
    }

    private static int len(String s) {
        return s == null ? 0 : s.length();
    }

    private String serialize(List<KnowledgeChunk> chunks) {
        List<Map<String, Object>> rows = new ArrayList<>(chunks.size());
        for (KnowledgeChunk c : chunks) {
            // LinkedHashMap 保 H82 声明序：documentId,title,sourceType,url,chunkId,section,page,excerpt
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("documentId", c.documentId());
            row.put("title", c.title());
            row.put("sourceType", c.sourceType());
            row.put("url", c.url());
            row.put("chunkId", c.chunkId());
            row.put("section", c.section());
            row.put("page", c.page());
            row.put("excerpt", c.excerpt());
            rows.add(row);
        }
        try {
            return mapper.writeValueAsString(rows);
        } catch (Exception e) {
            throw new IllegalStateException("资源正文序列化失败（代码级装配错误，非业务输入问题）", e);
        }
    }
}
