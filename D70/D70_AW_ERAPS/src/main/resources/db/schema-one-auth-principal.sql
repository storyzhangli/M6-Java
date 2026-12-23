-- =====================================================================
-- one_auth_principal｜服务端凭据表（D49 P3 授权②新建；H12 命名令：one_ 前缀、
-- 无代际号；列面照历代 d44_auth_principal 骨架 SELECT 列逐列对齐，
-- AuthPrincipalRepository.SELECT_BY_HASH 消费面恒等）。
-- 安全纪律（H9）：token 明文永久禁入库——本表只存 SHA-256 十六进制小写；
-- 装载脚本（temp_docs）从环境变量读取明文 token 现算哈希，禁硬编码。
-- 手工执行件，真连留痕见 docs\evidence\D49\r01\ddl-and-rollback.md。
-- =====================================================================
CREATE TABLE IF NOT EXISTS `one_auth_principal` (
    `token_sha256`   CHAR(64)     NOT NULL COMMENT 'Bearer 凭据 SHA-256（小写十六进制；明文永久禁入表）',
    `user_id`        VARCHAR(64)  NOT NULL COMMENT '用户标识（服务端权威身份，H3）',
    `tenant_id`      VARCHAR(64)  NOT NULL COMMENT '租户键（PermissionScope 代数输入）',
    `dept_id`        VARCHAR(64)  NOT NULL COMMENT '部门键（USER 角色 dept eq 或通配 *）',
    `device_scopes`  TEXT         NULL COMMENT '设备授权 JSON 数组；NULL/空=无专属设备（fail-closed 空集）',
    `role`           VARCHAR(16)  NOT NULL COMMENT '角色：USER/ADMIN（AuthRole.fromStorage 封闭解析）',
    `enabled`        TINYINT      NOT NULL DEFAULT 0 COMMENT '启用位：0=停用（停用≠删除，deny-first）',
    `expires_at`     DATETIME     NULL COMMENT '过期时刻；NULL=不过期（本地测试态）；过期行 fail-closed',
    `created_at`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '行创建时刻',
    PRIMARY KEY (`token_sha256`),
    KEY `idx_user_tenant` (`user_id`, `tenant_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='凭据表（ACCESS_ENABLED 端到端 4030 判定源；仅 SELECT 消费，装载走 temp_docs 脚本）';
