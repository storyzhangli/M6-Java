package com.zl.d68.access;

import com.zl.d68.access.AuthContext;
import com.zl.d68.access.DocumentScope;

import java.util.Set;

/**
 * 权限谓词代数的唯一实现（同一 AccessPolicyService 生成，三处消费点共用，§3.1 防漂移）：
 * <ul>
 *   <li>向量路：{@code Filter.Expression}（本代数在 FilterExpressionBuilder AST 上的投影）；</li>
 *   <li>关键词路：{@code KeywordFilterCriteria} 携带本对象，先过滤后排名逐 chunk 调 {@link #matches}；</li>
 *   <li>文档级校验：预览/嵌入端点用 {@link #matchesDocument}。</li>
 * </ul>
 *
 * <p>代数（冻结于 probe/access-params.json）：<br>
 * USER = tenant eq AND (dept eq OR dept '*') AND (device in ctx.devices OR device '*')；<br>
 * ADMIN = tenant eq（租户内 bypass 部门/设备，H7 不得跨租户）。<br>
 * 遗留无标签（任一键空白）= 权限空间外（D3 fail-closed）。</p>
 */
public record PermissionScope(String tenantId,
                              String deptId,
                              Set<String> deviceScopes,
                              boolean admin,
                              String wildcardSentinel) {

    public PermissionScope {
        deviceScopes = Set.copyOf(deviceScopes);
    }

    public static PermissionScope of(AuthContext context, String wildcardSentinel) {
        return new PermissionScope(context.tenantId(), context.deptId(),
                context.deviceScopes(), context.admin(), wildcardSentinel);
    }

    /** 关键词路单 chunk 判定（chunk 三字段允许 null=缺失键，fail-closed）。 */
    public boolean matches(String chunkTenantId, String chunkDeptId, String chunkDeviceId) {
        // 缺失键/空白=遗留无标签 → 权限空间外（D3；与向量路 json 缺失键 NULL 语义同构）
        if (isBlank(chunkTenantId)) {
            return false;
        }
        if (!chunkTenantId.equals(tenantId)) {
            return false;
        }
        if (admin) {
            return true;
        }
        if (!wildcardSentinel.equals(chunkDeptId) && !chunkDeptIdSafeEquals(chunkDeptId)) {
            return false;
        }
        return wildcardSentinel.equals(chunkDeviceId)
                || (chunkDeviceId != null && deviceScopes.contains(chunkDeviceId));
    }

    /**
     * 设备可见域谓词（R2 P0-2：设备查询路径的<b>规则源归位</b>入口）。
     *
     * <p>本方法<b>只做规则归位、不改判定结果</b>：三条规则与 R2 之前 {@code DeviceStatusTool}
     * 内自抄的三段式逐条等价——① admin 租户内 bypass；② <b>授权集合含哨兵</b>（
     * {@code deviceScopes.contains(wildcardSentinel)}）＝全设备可见；③ serial 命中授权集合。
     * 归位后消费点不再各写一份布尔式（同一规则两处读点，就是两套结论可以分家的开始）。</p>
     *
     * <p><b>刻意不引入</b> {@code wildcardSentinel.equals(deviceSerial)}——那是 {@link #matches}
     * 的「<b>资源标签</b>含哨兵」语义（chunk 自带 deviceId 可为 '*'），而本入参是<b>模型可控的
     * 请求串</b>；若允许字面 {@code "*"} 在此命中，等于让调用方用入参自证通配权限，属放宽。
     * 两种哨兵语义不可互换这一点已固化为反向守卫（测试件 f11 的「请求串恰为哨兵字面」断言）。</p>
     *
     * <p><b>为何此处不含 dept 判定</b>：部门维在设备投影上<b>无判定对象</b>——
     * {@code DeviceInformation} 实测仅 {@code deviceModel/deviceSerial/faultCode/
     * occurrenceInfo/observedSymptoms} 五字段，无 tenantId／deptId，且数据源是会话历史投影
     * 而非台账表。故本方法与 {@link #matches} 的差别是<b>数据可得性</b>差别，不是规则放宽；
     * 一旦设备对象补上部门标签，必须改调 {@link #matches}（前瞻守卫在测试侧，见
     * {@code McpTrustBoundaryFailClosedTest} 的 f4 反向断言）。</p>
     */
    public boolean deviceVisible(String deviceSerial) {
        if (admin) {
            return true;
        }
        if (deviceScopes.contains(wildcardSentinel)) {
            return true;
        }
        return deviceSerial != null && deviceScopes.contains(deviceSerial);
    }

    /**
     * 主体同源性判定（R2 P0-2 闸）：权限域是否由该身份派生。
     *
     * <p>{@code McpPrincipalBinding.of} 正常装配下二者必同主（scope 由同一 auth 生成），
     * 故本判定在正常路径恒为真、<b>不构成额外收紧</b>；它防的是绕过 {@code of()} 直接构造
     * record 的装配形态——即「A 的身份 ＋ B 的权限域」这种错主组合，属于 stdio 直调
     * （R2 P1-1）可被利用的面。逐字段比对而非只比 tenantId，是为了让 dept/deviceScopes
     * 的错配同样暴露（dept 在设备路无判定对象，但错主本身即不可接受）。</p>
     *
     * <p><b>判定维度上界（R2 实测确认，登记 D257）</b>：本 record 的字段集为
     * {@code tenantId／deptId／deviceScopes／admin／wildcardSentinel}，<b>不含 userId</b>——
     * 权限域按「租户＋部门＋设备集」定义，与具体用户解耦（同一权限域可由多个用户共享）。
     * 故本判定<b>防不了</b>「同租户同部门同设备集下的换用户」错配；该维由两处分别覆盖：
     * ① {@code auth.userId()} 贯穿 {@code requireOwnedSession} 的会话归属校验；
     * ② 对话桥路径的 C11 一致性闸（{@code McpPrincipalConsistency#refusalKind} 比 user 位）。
     * 把这一点写在这里，是为了让下代不把 {@code derivedFrom} 误当全维身份校验使用。</p>
     */
    public boolean derivedFrom(AuthContext context) {
        return context != null
                && java.util.Objects.equals(tenantId, context.tenantId())
                && java.util.Objects.equals(deptId, context.deptId())
                && admin == context.admin()
                && deviceScopes.equals(context.deviceScopes());
    }

    /** 文档级校验判定（DocumentScope 与 chunk 三字段同构）。 */
    public boolean matchesDocument(DocumentScope document) {
        return matches(document.tenantId(), document.deptId(), document.deviceId());
    }

    private boolean chunkDeptIdSafeEquals(String chunkDeptId) {
        return chunkDeptId != null && chunkDeptId.equals(deptId);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
