-- =============================================================================
-- D52 工单审批审计表（模块 MAAA | 主题「人工审批与审计」）
-- 范式来源：db/schema-one-ticket-draft.sql（头注释逐列说明 + IF NOT EXISTS + 单表）
--
-- 归属：D52 A-17（建表授权，用户 2026-12-05 明令）。表名沿用 one_ 前缀无代际号惯例。
--
-- 本表的定位是「权责凭证」而非「观测日志」，由此产生两处刻意偏离，禁后续迭代抹平：
--
--   偏离一（写入语义）：既有 AdminAuditService 的范式是「写失败只 log.error、不回滚不阻断」，
--     本表在应用层与之相反——审计写入失败必须回滚业务流转并显式报错。
--     理由：工具调用审计缺失只影响可观测性；审批审计缺失意味着「谁批的」不可追，
--     需求③（审计样例与权责可追溯）直接落空。该取舍的完整论证见 D52-03 ADR 决策段，
--     并在 TicketApprovalService 类注释处二次写明（任务书 §8.2 第 2 点要求双处留痕）。
--
--   偏离二（不设外键）：沿用 D51 草稿表无 FK 惯例（六维扫描证外键/视图/触发器引用全 0）。
--     draft_id 只是业务锚，一致性由应用层 CAS 写入路径保证；禁后续加 FK 破坏库面零 FK 不变式。
--
-- 列面纪律：
--   from_status / to_status 双列必填 —— 只记目标态则「重复审批」不可回溯（需求②判据）。
--   result 恒非空且允许 DENIED —— 越权与冲突同样留痕，禁只记成功（H35）。
--   reason_code 只放封闭标识（对齐 AccessDeniedException.Reason 与冲突原因码），
--     禁塞自由文本，防把用户输入写进审计面（继承前代「不记请求体明文与凭据」红线）。
--   actor_user_id / actor_role / tenant_id 一律服务端解析，禁由请求体供值（H36）。
--   draft_key VARCHAR(128) 对齐草稿表列宽，禁收窄回 64（否则 L1 显式键截断后不可对照）。
--   created_at 禁 ON UPDATE —— 审计行只追加，禁原地改写。
--
-- 方言：MySQL 8.x（实际连库实测 9.7.0-commercial / ai_db）。
--
-- 执行状态：本代授权建表范围仅本单表 + one_ticket_draft.draft_status 列注释一处元数据同步。
--       禁以本件存在推定表已存在——表的存在性与逐列逐索引一致性只由
--       docs/evidence/D52/r01/ddl-exec-log.txt（information_schema 快照）
--       与 D52SchemaReconcileGuardTest 的真库对账结果证明。
-- =============================================================================
CREATE TABLE IF NOT EXISTS one_ticket_approval_audit
(
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键，仅物理序，禁作业务标识',
    audit_id      VARCHAR(64)     NOT NULL COMMENT '审批审计对外标识（AA- + UUID v4 无横线），由 uk_approval_audit_id 保唯一',
    draft_id      VARCHAR(64)     NOT NULL COMMENT '草稿业务锚（无外键，一致性由应用层 CAS 路径保证）',
    draft_key     VARCHAR(128)    NULL COMMENT '幂等键快照，便于与草稿表对照；列宽须与草稿表一致，禁收窄',
    action        VARCHAR(16)     NOT NULL COMMENT '审批动作，封闭值：APPROVE / REJECT',
    from_status   VARCHAR(32)     NOT NULL COMMENT '流转起始态（禁只记目标态，否则重复审批不可回溯）',
    to_status     VARCHAR(32)     NOT NULL COMMENT '流转目标态；被拒时记原态（未发生流转）',
    result        VARCHAR(16)     NOT NULL COMMENT '裁决结果：ALLOWED / DENIED，与 AdminAuditService 常量语义对齐；拒绝亦须留痕',
    reason_code   VARCHAR(64)     NULL COMMENT '封闭原因码（如 ADMIN_REQUIRED / ALREADY_DECIDED / DRAFT_EXPIRED），禁自由文本',
    actor_user_id VARCHAR(64)     NOT NULL COMMENT '审批人，服务端 AuthContext 解析；未认证态记 ANONYMOUS',
    actor_role    VARCHAR(16)     NOT NULL COMMENT '服务端角色（AuthRole.fromStorage 结果），禁请求体供值',
    tenant_id     VARCHAR(64)     NULL COMMENT '租户（服务端解析），跨租户隔离锚',
    request_id    VARCHAR(64)     NULL COMMENT '链路标识，取 MDC 的 request id，与 AdminAuditService 同法',
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '留痕时刻，禁 ON UPDATE（审计行只追加）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_approval_audit_id (audit_id),
    KEY idx_draft_action (draft_id, action),
    KEY idx_actor_created (actor_user_id, created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci COMMENT 'D52 工单审批审计（权责凭证）；写入失败即回滚业务，非可观测性日志';
