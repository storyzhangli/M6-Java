package com.zl.d68.access;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zl.d68.access.AuthPrincipal;
import com.zl.d68.access.AuthRole;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.*;

/**
 * 凭据表只读仓储（MySQL ai_db.one_auth_principal，服务端权威身份源，H3）。
 *
 * <p>表名 H12 命名令转正：骨架继承位 {@code d68_auth_principal}（从未建=空头）
 * 统一改为 {@code one_auth_principal}，与本轮 P3 真连建表实证一致。</p>
 *
 * <p>仅 SELECT；存储不可达（DataAccessException）不吞异常、不降级——由过滤器
 * 映射为 STORE_UNREACHABLE 并 fail-closed（H5）。</p>
 */
@Slf4j
@Repository
@ConditionalOnProperty(prefix = "app.access", name = "enabled", havingValue = "true")
public class AuthPrincipalRepository {

    private static final String SELECT_BY_HASH =
            "SELECT token_sha256, user_id, tenant_id, dept_id, device_scopes, role, enabled, expires_at "
                    + "FROM one_auth_principal WHERE token_sha256 = ?";

    /**
     * R2 生产装配身份解析查询（需求⑤宿主侧绑定的权威源面）：按 (user_id, tenant_id)
     * 取<b>可用</b>凭据行。fail-closed 谓词下推 SQL——{@code enabled=1} 且未过期才回行，
     * 停用行/过期行/无行一律 empty（H5 语义与过滤器 STORE 面一致：拒绝是常态，放行要证据）。
     * 同用户多 token 行时按 token_sha256 主键序取首行——身份字段面（dept/scopes/role）
     * 对同一 user 属同源台账，取序仅消除不确定性，不放宽任何判定。
     * 索引：{@code idx_user_tenant(user_id, tenant_id)}（D49 建表预留键位，本代兑现消费）。
     */
    private static final String SELECT_USABLE_BY_USER_TENANT =
            "SELECT token_sha256, user_id, tenant_id, dept_id, device_scopes, role, enabled, expires_at "
                    + "FROM one_auth_principal "
                    + "WHERE user_id = ? AND tenant_id = ? AND enabled = 1 "
                    + "AND (expires_at IS NULL OR expires_at > NOW()) "
                    + "ORDER BY token_sha256 LIMIT 1";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public AuthPrincipalRepository(@Qualifier("jdbcTemplate") JdbcTemplate jdbcTemplate,
                                   ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /** 按 token SHA-256 查凭据；不存在返回 empty（缺失≠失败，区分由过滤器处理）。 */
    public Optional<AuthPrincipal> findByTokenHash(String tokenSha256) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(SELECT_BY_HASH, tokenSha256);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(toPrincipal(rows.get(0)));
    }

    /**
     * R2 生产装配入口（需求⑤）：按宿主带外绑定的 (userId, tenantId) 解析可用权威身份。
     * 入参空白一律 empty（禁把空键送去查询——"没配"与"查无"在此归一为 fail-closed）。
     * 存储不可达不吞异常（类级纪律沿袭：DataAccessException 上抛，由装配侧 fail-fast 拒启）。
     */
    public Optional<AuthPrincipal> findUsableByUserIdAndTenantId(String userId, String tenantId) {
        if (userId == null || userId.isBlank() || tenantId == null || tenantId.isBlank()) {
            return Optional.empty();
        }
        List<Map<String, Object>> rows =
                jdbcTemplate.queryForList(SELECT_USABLE_BY_USER_TENANT, userId.trim(), tenantId.trim());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(toPrincipal(rows.get(0)));
    }

    /** 行→record 映射唯一落点（两查询共用，禁复制第二份列序知识）。 */
    private AuthPrincipal toPrincipal(Map<String, Object> row) {
        return new AuthPrincipal(
                (String) row.get("token_sha256"),
                (String) row.get("user_id"),
                (String) row.get("tenant_id"),
                (String) row.get("dept_id"),
                parseDeviceScopes((String) row.get("device_scopes")),
                AuthRole.fromStorage((String) row.get("role")),
                isTruthy(row.get("enabled")),
                (LocalDateTime) row.get("expires_at"));
    }

    /**
     * device_scopes JSON 数组 → 有序去重集合；NULL/空串/非法 JSON → 空集。
     * 空集=该 principal 无专属设备，仅可见 deviceId='*' 文档（fail-closed，不用 null 表达不限）。
     */
    Set<String> parseDeviceScopes(String json) {
        if (json == null || json.isBlank()) {
            return Set.of();
        }
        try {
            List<String> list = objectMapper.readValue(json,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
            Set<String> scopes = new LinkedHashSet<>();
            for (String item : list) {
                if (item != null && !item.isBlank()) {
                    scopes.add(item.trim());
                }
            }
            return scopes;
        } catch (Exception ex) {
            // 不回显报文内容（可能含敏感结构），仅记录类型
            log.warn("device_scopes 解析失败，按空集 fail-closed 处理: {}", ex.getClass().getSimpleName());
            return Set.of();
        }
    }

    private static boolean isTruthy(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        return value instanceof Number n && n.intValue() != 0;
    }
}
