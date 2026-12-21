-- =============================================================================
-- D51 工单草稿表（模块 WODAIK | 主题「工单草稿与幂等键」）
-- 范式来源：db/schema-one-spare-stock.sql（头注释逐列说明 + IF NOT EXISTS + 单表）
--
-- 归属：D51 R1/R2。本表是草稿面的唯一落库对象（H23 物理分离）。
--       全仓 SQL 内对正式工单台账表的插入语句命中数须恒 0（H26 机器锁；
--       本行刻意不写该语句字面串，以免守卫测试在本件注释上假阳性）。
--
-- 幂等：uk_draft_key 是 R2 的终裁层（H28）。应用层捕获 DuplicateKeyException 后
--       必须回查并返回既有行，禁把它折算成 BACKEND_FAIL 上抛——
--       「重复」是预期行为，不是故障。
--
-- 列宽：draft_key VARCHAR(128) 而非 CHAR(64)——L1 显式键（requestKey，
--       pattern 上限 128）与 L2 派生键（SHA-256 hex，64）同列共存，故取 128。
--       该偏离在 D51-03 ADR 决策段点名，禁后续迭代顺手收窄回 64（会截断显式键）。
--
-- NULL 策略：fault_code NOT NULL（空值在键构成层折叠为 NA）。
--       MySQL 唯一索引对 NULL 多值放行，若允许 NULL，则「无故障码」的草稿
--       在 uk_draft_key 上不再互斥，H24 的去重前提直接失效。
--       session_id 允许 NULL：会话仅用于内容投影溯源，不参与唯一裁决（会话易失）。
--
-- 审计：created_at 首写禁覆盖（ON UPDATE 只挂 updated_at），
--       使「重复调用不改内容」在库层面可证（H27/H28）。
--
-- 方言：MySQL 8.x（模块实际依赖 mysql-connector-java 8.0.33，见 D51_WODAIK/pom.xml）。
--       本件不使用 VALUES() 旧写法，不依赖 KP24 结论。
--
-- 执行状态：本代授权建表范围仅本单表（用户裁决 A-10，2026-12-04）。
--       R01 轮已真连执行完毕（MySQL 9.7.0-commercial / ai_db）：幂等两次执行均 OK，
--       uk_draft_key 与 uk_draft_id 经 information_schema.STATISTICS 实证 NON_UNIQUE=0，
--       真库 32 路同键并发终态恒 1 行。留痕见 docs/evidence/D51/probe/kp21-db-exec-transcript.txt
--       与 docs/evidence/D51/r01/ddl-and-rollback.md。
--       禁以本件存在推定表已存在——表的存在性只由上述留痕的 information_schema 快照证明。
-- =============================================================================
CREATE TABLE IF NOT EXISTS one_ticket_draft
(
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键，仅物理序，禁作业务标识',
    draft_id        VARCHAR(64)     NOT NULL COMMENT '草稿对外标识（TD- + UUID v4 无横线），由 uk_draft_id 保唯一',
    draft_key       VARCHAR(128)    NOT NULL COMMENT '幂等键：L2 派生取 SHA-256(userId|faultCodeNorm|windowBucket)，L1 显式取 requestKey 原样',
    user_id         VARCHAR(64)     NOT NULL COMMENT '去重主体，服务端 AuthContext 注入，模型入参无此位',
    session_id      VARCHAR(64)     NULL COMMENT '会话锚位，仅内容投影溯源，禁入幂等键（会话易失）',
    fault_code      VARCHAR(128)    NOT NULL COMMENT '归一后故障码（trim + toUpperCase，空值折叠 NA）',
    window_bucket   BIGINT          NOT NULL COMMENT '去重窗口桶 = floorDiv(epochSecond, windowSeconds)',
    device_model    VARCHAR(128)    NULL COMMENT '设备型号，可空',
    symptom_summary VARCHAR(1000)   NULL COMMENT '症状摘要，列宽 1000 但服务端校验位仍 500（禁静默截断）',
    ticket_category VARCHAR(32)     NULL COMMENT '工单类别，封闭值取 TicketCategory，未列值归 UNKNOWN',
    draft_status    VARCHAR(32)     NOT NULL DEFAULT 'PENDING_APPROVAL' COMMENT '草稿状态：本代封闭单值（H26），禁出现 APPROVED / FORMAL 等值',
    key_source      VARCHAR(16)     NOT NULL COMMENT '键来源：DERIVED = L2 派生，EXPLICIT = L1 显式（审计分辨位）',
    created_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '首写时间，禁 ON UPDATE 覆盖',
    updated_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '行变更时间（本代表面恒等首写）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_draft_key (draft_key),
    UNIQUE KEY uk_draft_id (draft_id),
    KEY idx_user_status_created (user_id, draft_status, created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
    COLLATE = utf8mb4_0900_ai_ci COMMENT 'D51 工单草稿（待审批）；幂等终裁表，非正式工单台账';
