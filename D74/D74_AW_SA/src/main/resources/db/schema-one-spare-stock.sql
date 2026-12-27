-- =====================================================================
-- one_spare_stock｜备件库存台账（D49 P3 授权②新建；H12 命名令：one_ 前缀、无代际号）
-- 库：ai_db（MySQL 9.7）；本文件为「手工执行件」——历代 yml 无 spring.sql.init，
-- 建表必须真连执行（D49 任务书 §8 根因条款），执行留痕见
-- docs\evidence\D49\r01\ddl-and-rollback.md（前后 information_schema 快照 + 二次幂等）。
-- 语义红线：quantity NULL=未记载 与 0=无库存 禁折叠（KP10）；
-- stock_updated_at=库存实际变动时刻，与 created_at/updated_at 三列分离禁互替（S-04）；
-- availability 四值封闭 IN_STOCK/OUT_OF_STOCK/UNKNOWN/STALE，入库前校验位在
-- OneSpareStockService.assertAvailability（S-02，应用层强制，DB 用 VARCHAR 留升级 CHECK 余地）。
-- =====================================================================
CREATE TABLE IF NOT EXISTS `one_spare_stock` (
    `id`               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '代理主键',
    `stock_record_id`  VARCHAR(64)  NOT NULL COMMENT '业务标识（服务端生成，全局唯一）',
    `part_code`        VARCHAR(64)  NOT NULL COMMENT '备件编码（T5 精确谓词入参）',
    `part_name`        VARCHAR(128) NULL COMMENT '备件名称（展示位）',
    `device_model`     VARCHAR(64)  NULL COMMENT '适配设备型号（T5 范围谓词入参）',
    `availability`     VARCHAR(16)  NOT NULL COMMENT '可用态四值封闭：IN_STOCK/OUT_OF_STOCK/UNKNOWN/STALE（S-02）',
    `quantity`         INT          NULL COMMENT '数量：NULL=未记载、0=无库存，语义不同禁折叠（KP10）',
    `quantity_unit`    VARCHAR(16)  NULL COMMENT '计量单位，与 quantity 成对（S-03，禁裸数字语义）',
    `stock_updated_at` DATETIME     NULL COMMENT '库存实际变动时刻（≠created_at/updated_at，S-04）',
    `freshness_ttl_ms` BIGINT       NOT NULL COMMENT '新鲜度窗口毫秒（STALE 判定参数，禁入工具出参）',
    `source_system`    VARCHAR(64)  NULL COMMENT '来源系统标识（出参 sourceSystem）',
    `tenant_id`        VARCHAR(64)  NOT NULL COMMENT '租户权限键（服务端列，H3 禁入出参）',
    `dept_id`          VARCHAR(64)  NOT NULL COMMENT '部门权限键（服务端列，H3 禁入出参）',
    `content_hash`     CHAR(64)     NULL COMMENT '行内容哈希（台账一致性位，禁入出参）',
    `created_at`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '行创建时刻（台账管理语义）',
    `updated_at`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '行修改时刻（台账管理语义）',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_stock_record_id` (`stock_record_id`),
    UNIQUE KEY `uk_part_tenant` (`part_code`, `tenant_id`),
    KEY `idx_availability_stock_updated` (`availability`, `stock_updated_at`),
    KEY `idx_tenant_dept` (`tenant_id`, `dept_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci COMMENT ='备件库存台账（T5 唯一数据源；工具链零业务写 S-05，写入仅 temp_docs 装载脚本 TEST- 前缀合成数据）';
