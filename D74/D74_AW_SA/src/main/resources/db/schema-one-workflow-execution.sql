-- =============================================================================
-- D70 工作流执行记录表 ＋ 生效事件留痕表（模块 AW_ERAPS | 主题「执行记录与持久化状态」）
-- 范式来源：db/schema-one-ticket-draft.sql（头注释逐列说明 + IF NOT EXISTS + uk_* 命名）
--           db/schema-one-ticket-approval-audit.sql（同代审计件的时间列语义分离写法）
--
-- 归属：D70 R1。本组两表是「工作流执行状态」的唯一落库对象。
--       表名不带代际号（线规 §6.1：新表 one_ 前缀、无代际号），本注释内的 D70 仅为溯源标记。
--
-- 【本件与另两线副本表的关系（重要）】
--       同库存在 two_workflow_run / two_workflow_state / two_workflow_recovery
--       （two 线副本，实测各 0 行）。本组两表与其<b>无任何映射关系</b>：
--       禁复用其结构、禁改其结构、禁向其写入、禁以「名字像」为由把它当本线既有表替代。
--       跨线隔离依据：E:\AI\project\AI-Learning-one\AGENTS.md §7。
--
-- 【为什么不建队列／消息表】
--       需求写的是「复用既有数据库，不默认引入队列」。本组表因此按
--       「一次生效＝同事务内两条写」设计（记录行 UPDATE ＋ 事件行 INSERT），
--       原子性由 InnoDB 事务给，不引入 outbox／pending 表：
--       一旦引入中间态表，就得再回答「谁消费、消费失败怎么办、积压多久」三个本代不需要的问题。
--
-- 【整值锁（乐观锁的第二位）】
--       row_digest 存「除本列外全部业务列」的 sha-256 前 16 位十六进制小写。
--       CAS 谓词一律三条件：record_id + version + row_digest（见 OneWorkflowExecutionMapper#casUpdate）。
--       只写 version 的谓词等于允许「同版本、不同内容」的基准通过，
--       乐观锁会退化成先到先得——这是本列存在的唯一理由。
--
-- 【敏感面】
--       全表<b>不存在</b>可放 Prompt / 会话正文 / 异常原文的列：
--       error_digest 只允许装已脱敏摘要（ErrorSummary 构造即脱敏，前代 D65 的 I-3 与
--       本代 ExecutionErrorFields 三层拦截），error_raw_* 是长度位而非内容位。
--       加列者请同步改 ExecutionRow、本件与 ExecutionSqlShapeGuardTest 三处，缺一即红。
--
-- 【执行授权】
--       本件仅落盘为草案。执行建表属 DDL，需逐项授权（任务书 Q1）。
--       禁以「本件存在」推定「表已存在」——线上判定一律以数据库实查为准。
-- =============================================================================

-- -----------------------------------------------------------------------------
-- 表 1：one_workflow_execution —— 工作流执行记录的当前态（一记录一行，原地 CAS 更新）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS one_workflow_execution
(
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键，仅物理序，禁作业务标识',
    record_id             VARCHAR(64)     NOT NULL COMMENT '记录标识（业务唯一键），来自状态机 ExecutionRecord',
    run_id                VARCHAR(64)     NOT NULL COMMENT '运行锚标识，一次执行内不随版本变化',
    status                VARCHAR(32)     NOT NULL COMMENT '链态，取 WorkflowStatus 枚举名（9 值，禁新造）',
    current_step          VARCHAR(32)     NULL COMMENT '当前步，取 WorkflowNode 枚举名；版本 0 时为空',
    last_outcome          VARCHAR(32)     NULL COMMENT '上次结果，取 NodeOutcome 枚举名；版本 0 时为空',
    session_id            VARCHAR(64)     NULL COMMENT '会话关联位（绑定后禁改绑，I-2）；链首可空',
    ticket_draft_id       VARCHAR(64)     NULL COMMENT '工单草稿关联位；挂起／准许态必填（I-4）',
    version               BIGINT          NOT NULL COMMENT '版本号，每次生效 +1；CAS 谓词第二位',
    last_event_id         VARCHAR(128)    NULL COMMENT '最后生效事件标识；版本 0 必为空（I-1）',
    last_event_seq        BIGINT          NOT NULL COMMENT '最后生效事件序号；版本 0 时为 0，乱序拦截位',
    error_kind            VARCHAR(32)     NULL COMMENT '错误摘要类别，取 StateErrorKind 枚举名（11 值，禁新造）',
    error_digest          VARCHAR(220)    NULL COMMENT '已脱敏摘要文本（KIND: 一句人话 或 KIND#指纹）；禁含原文',
    error_raw_code_points INT             NULL COMMENT '原文码点数（长度位，非内容位）',
    error_raw_chars       INT             NULL COMMENT '原始字符数（与上一列分立，两口径禁混用）',
    error_redacted        TINYINT         NULL COMMENT '是否已脱敏：1＝原文从未进入存储面，0＝摘要即人话描述',
    error_fingerprint     VARCHAR(64)     NULL COMMENT '原文 sha-256（仅脱敏态非空），供与日志原始行对齐',
    epoch_second          BIGINT          NOT NULL COMMENT '最后推进时刻（应用注入时钟）；恢复的新鲜度判定用它',
    row_digest            CHAR(16)        NOT NULL COMMENT '整值锁位＝业务列规范串的 sha-256 前 16 位；CAS 谓词第三位',
    created_at            DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首写时刻，禁应用侧覆盖',
    updated_at            DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '库维护改动时刻；与 epoch_second 分列（前者运维参考，后者参与判定）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_wf_exec_record (record_id),
    KEY idx_wf_exec_status (status),
    KEY idx_wf_exec_run (run_id),
    KEY idx_wf_exec_version (record_id, version)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci
    COMMENT ='工作流执行记录当前态（D70；含行指纹整值锁，无正文列）';

-- -----------------------------------------------------------------------------
-- 表 2：one_workflow_execution_event —— 生效事件留痕（只插不改不删；三合一：去重位＋留痕位＋序号位）
--   · uk_record_event 是重复触发的终裁层（严于内存实现的 64 位滑窗，永不淘汰）。
--   · uk_record_seq 让乱序在库层面再挡一道（前代只在引擎里判序号单调）。
--   · 登记行 event_id 带 REG: 保留前缀、seq=0、version=0，使留痕自 v0 起完整可重建。
--   · 本表无 UPDATE／DELETE 路径：改一条事件行等于改写历史；留痕超限由存储层「不再追加」处置，
--     完整性靠「事件行数 < version + 1」现算自证，禁靠删旧行腾地方（删了就查不出来了）。
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS one_workflow_execution_event
(
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键，仅物理序，禁作业务标识',
    record_id             VARCHAR(64)     NOT NULL COMMENT '所属记录标识',
    event_id              VARCHAR(128)    NOT NULL COMMENT '事件标识；登记行带 REG: 前缀；去重键第二位',
    event_seq             BIGINT          NOT NULL COMMENT '事件序号（>=1）；登记行为 0',
    version               BIGINT          NOT NULL COMMENT '生效后版本号；与记录行的 version 一一对应',
    to_status             VARCHAR(32)     NOT NULL COMMENT '生效后链态（重建该版本快照所需）',
    to_step               VARCHAR(32)     NULL COMMENT '生效后当前步；登记行为空',
    to_outcome            VARCHAR(32)     NULL COMMENT '生效后结果；登记行为空',
    session_id            VARCHAR(64)     NULL COMMENT '生效时会话关联位',
    ticket_draft_id       VARCHAR(64)     NULL COMMENT '生效时工单草稿关联位',
    error_kind            VARCHAR(32)     NULL COMMENT '错误摘要类别（同表 1 口径）',
    error_digest          VARCHAR(220)    NULL COMMENT '已脱敏摘要文本；禁含原文',
    error_raw_code_points INT             NULL COMMENT '原文码点数',
    error_raw_chars       INT             NULL COMMENT '原始字符数',
    error_redacted        TINYINT         NULL COMMENT '是否已脱敏：1／0',
    error_fingerprint     VARCHAR(64)     NULL COMMENT '原文 sha-256（仅脱敏态非空）',
    epoch_second          BIGINT          NOT NULL COMMENT '事件时刻（应用注入时钟）',
    created_at            DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '落库时刻（库维护，禁应用侧覆盖）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_record_event (record_id, event_id),
    UNIQUE KEY uk_record_seq (record_id, event_seq),
    KEY idx_record_version (record_id, version)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci
    COMMENT ='工作流生效事件留痕（D70；只插不改不删，重复触发终裁层）';

-- -----------------------------------------------------------------------------
-- 回滚件（本轮默认不执行；仅在用户明确要求清理时按此顺序 DROP，先子后主）
--   DROP TABLE IF EXISTS one_workflow_execution_event;
--   DROP TABLE IF EXISTS one_workflow_execution;
-- 数据清理（保留表结构，仅撤演示数据）：
--   DELETE FROM one_workflow_execution_event WHERE record_id LIKE 'DEMO-D73-%';
--   DELETE FROM one_workflow_execution       WHERE record_id LIKE 'DEMO-D73-%';
--   -- 演示记录一律带 DEMO-D73- 前缀，便于与真实链隔离；禁无 WHERE 清表。
-- D74 代际口径（R1 阶段验收演示链，守卫用例 rollbackSectionExists）：
--   本代演示/验收 seed 记录一律改用 DEMO-D74- 前缀，与 D73 存量演示行分段隔离清理：
--   DELETE FROM one_workflow_execution_event WHERE record_id LIKE 'DEMO-D74-%';
--   DELETE FROM one_workflow_execution       WHERE record_id LIKE 'DEMO-D74-%';
--   -- 清理仍须逐条带 WHERE；前代 D73 行保留为历史清理口径，禁删除。
-- -----------------------------------------------------------------------------
