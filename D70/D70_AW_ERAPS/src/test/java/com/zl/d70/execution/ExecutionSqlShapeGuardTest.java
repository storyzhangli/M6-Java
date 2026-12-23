package com.zl.d70.execution;

import com.zl.d70.workflow.WorkflowStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 建表件／PO／映射件／配置的<b>同尺守卫</b>（本代 D70 新增，纯源码扫描，不连库）。
 *
 * <p><b>本件存在的原因</b>：持久层最容易烂的地方不是逻辑，是「四处各写一份列名」——
 * DDL 加一列、PO 加一字段、INSERT 少写一项、yml 改个键名，
 * 任何一处漂移都要等到真库跑起来才炸，而 CI 里那一步往往被跳过。
 * 因此这里用现算的方式把四个面钉在同一条尺上：
 * <b>列名集合、字段集合、INSERT 列清单、yml 键名</b>必须互相覆盖。</p>
 *
 * <p>本件<b>不连库</b>：它只保证「代码内部自洽」。表是否真的建了、列是否真的对得上，
 * 属真库实查面（任务书 V-10）——授权轮 R1.2 已建表并用 {@code information_schema} 实查通过，
 * 实证件见 {@code docs/evidence/D70/D70-真库建表与列面实证.md}；行为面另由
 * {@code MybatisGatewayExecutionTest}（需 {@code D70_DB_IT=true}）承载。
 * 但这不等于本件可以省：库被重建或被 DBA 手改列时，只有本件能在提交前就报出口径漂移。
 * 禁以「本件通过」推定「库已就绪」，也禁以「库已就绪」倒推「本件多余」（前代同类纪律）。</p>
 *
 * <p>用例编号 {@code Q-xx}（Q = schema，建表线）。</p>
 */
class ExecutionSqlShapeGuardTest {

    private static final String DDL_RELATIVE = "src/main/resources/db/schema-one-workflow-execution.sql";
    private static final String ROW_TABLE = "one_workflow_execution";
    private static final String EVENT_TABLE = "one_workflow_execution_event";

    private static final Pattern COLUMN_LINE =
            Pattern.compile("^([a-z_]+)\\s+(BIGINT|VARCHAR|INT|TINYINT|CHAR|DATETIME)\\b.*");

    @Test
    @DisplayName("Q-01 建表件存在且两张表名与映射件 SQL 同源")
    void tableNamesAgree() {
        String ddl = ExecutionSourceScan.readModuleFile(DDL_RELATIVE);
        String db = ExecutionSourceScan.dbCode();
        assertTrue(ddl.contains("CREATE TABLE IF NOT EXISTS " + ROW_TABLE), "缺记录表定义");
        assertTrue(ddl.contains("CREATE TABLE IF NOT EXISTS " + EVENT_TABLE), "缺事件表定义");
        assertTrue(db.contains(ROW_TABLE) && db.contains(EVENT_TABLE));
        assertEquals(2, ExecutionSourceScan.count(ddl, "CREATE TABLE IF NOT EXISTS"), "本件只管两张表");
    }

    @Test
    @DisplayName("Q-02 表名一律 one_ 前缀且不含代际号（线规 §6.1）")
    void tableNamingFollowsLineRule() {
        String ddl = ExecutionSourceScan.readModuleFile(DDL_RELATIVE);
        Matcher matcher = Pattern.compile("CREATE TABLE IF NOT EXISTS (\\w+)").matcher(ddl);
        Set<String> names = new LinkedHashSet<>();
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        assertEquals(2, names.size());
        for (String name : names) {
            assertTrue(name.startsWith("one_"), "线内新表须 one_ 前缀: " + name);
            assertFalse(name.matches(".*d[0-9]{2}.*"), "表名禁带代际号: " + name);
        }
        // 只看非注释行：跨线表名在头注释里以「禁用」口径出现是允许的，出现在 SQL 里才是问题
        StringBuilder sql = new StringBuilder();
        for (String line : ExecutionSourceScan.lines(ddl)) {
            if (!line.trim().startsWith("--")) {
                sql.append(line).append('\n');
            }
        }
        assertFalse(sql.toString().contains("two_workflow"), "跨线表名不得出现在本线建表语句里");
    }

    @Test
    @DisplayName("Q-03 记录表列数＝PO 字段数（现算对账）")
    void rowTableMatchesPo() {
        assertEquals(columns(ROW_TABLE).size(), poFieldCount("OneWorkflowExecutionPO.java"),
                "记录表列数与 PO 字段数不一致");
        assertEquals(21, columns(ROW_TABLE).size(), "记录表现算 21 列（口径见 DDL）");
    }

    @Test
    @DisplayName("Q-04 事件表列数＝PO 字段数（现算对账）")
    void eventTableMatchesPo() {
        assertEquals(columns(EVENT_TABLE).size(), poFieldCount("OneWorkflowExecutionEventPO.java"));
        assertEquals(18, columns(EVENT_TABLE).size(), "事件表现算 18 列");
    }

    @Test
    @DisplayName("Q-05 DDL 列名集合逐项覆盖 PO 字段（驼峰↔下划线现算换算）")
    void columnNamesCoverPoFields() {
        for (String pair : List.of(ROW_TABLE + "|OneWorkflowExecutionPO.java",
                EVENT_TABLE + "|OneWorkflowExecutionEventPO.java")) {
            String[] parts = pair.split("\\|");
            Set<String> fromDdl = new LinkedHashSet<>(columns(parts[0]));
            for (String field : poFields(parts[1])) {
                assertTrue(fromDdl.contains(snake(field)), parts[0] + " 缺列: " + field
                        + "（PO 字段 " + field + " 无对应列）");
            }
        }
    }

    @Test
    @DisplayName("Q-06 INSERT 列清单不超出 DDL 列集，且不写库维护列")
    void insertListsAreSubsets() {
        Set<String> rowColumns = new LinkedHashSet<>(columns(ROW_TABLE));
        Set<String> eventColumns = new LinkedHashSet<>(columns(EVENT_TABLE));
        List<String> rowInsert = insertColumns("OneWorkflowExecutionMapper.java");
        List<String> eventInsert = insertColumns("OneWorkflowExecutionEventMapper.java");
        assertTrue(rowColumns.containsAll(rowInsert), "记录表 INSERT 写了未知列: " + minus(rowColumns, rowInsert));
        assertTrue(eventColumns.containsAll(eventInsert), "事件表 INSERT 写了未知列: " + minus(eventColumns,
                eventInsert));
        for (String managed : List.of("id", "created_at", "updated_at")) {
            assertFalse(rowInsert.contains(managed), managed + " 由库维护，禁显式写入");
            assertFalse(eventInsert.contains(managed), managed + " 由库维护，禁显式写入");
        }
        assertEquals(rowColumns.size() - 3, rowInsert.size(), "记录表除三个库维护列外须全写");
        assertEquals(eventColumns.size() - 2, eventInsert.size(), "事件表除两个库维护列外须全写");
    }

    @Test
    @DisplayName("Q-07 CAS 谓词三条件齐备（少任一位乐观锁即失效）")
    void casPredicateIsThreeCondition() {
        String source = ExecutionSourceScan.read(ExecutionSourceScan.dbRoot(), "OneWorkflowExecutionMapper.java");
        String update = updateStatement(source);
        assertTrue(update.contains("WHERE record_id = "), "缺记录标识条件");
        assertTrue(update.contains("version = #{expectedVersion}"), "缺版本条件");
        assertTrue(update.contains("row_digest = #{expectedDigest}"), "缺整值锁条件");
        assertEquals(2, ExecutionSourceScan.count(update, " AND "), "谓词恰为三条件两 AND");
        assertFalse(update.contains("LIMIT"), "UPDATE 禁带 LIMIT 掩盖多行命中");
    }

    @Test
    @DisplayName("Q-08 SET 列表不回写 updated_at，改由 DDL 的 ON UPDATE 维护")
    void setListExcludesManagedTimestamp() {
        String update = sliceAfter(ExecutionSourceScan.read(ExecutionSourceScan.dbRoot(),
                "OneWorkflowExecutionMapper.java"), "@Update(");
        String setPart = update.substring(0, update.indexOf("WHERE"));
        assertFalse(setPart.contains("updated_at"), "应用侧禁覆盖库维护时刻");
        assertTrue(setPart.contains("row_digest = "), "新行指纹必须随 SET 落库");
        assertTrue(ExecutionSourceScan.readModuleFile(DDL_RELATIVE).contains("ON UPDATE CURRENT_TIMESTAMP"));
    }

    @Test
    @DisplayName("Q-09 事件表无任何 UPDATE／DELETE 路径（留痕只插不改不删）")
    void eventTableIsAppendOnly() {
        String eventMapper = ExecutionSourceScan.read(ExecutionSourceScan.dbRoot(),
                "OneWorkflowExecutionEventMapper.java");
        assertFalse(eventMapper.contains("UPDATE " + EVENT_TABLE), "事件行可改＝历史可写");
        assertFalse(eventMapper.contains("DELETE FROM " + EVENT_TABLE), "事件行可删＝留痕可抹");
        String gateway = ExecutionSourceScan.read(ExecutionSourceScan.dbRoot(),
                "MybatisExecutionRowGateway.java");
        assertFalse(gateway.contains("delete"), "真库网关禁出现删除动作");
    }

    @Test
    @DisplayName("Q-10 唯一键三枚齐备且用途各写清")
    void uniqueKeysPresent() {
        String ddl = ExecutionSourceScan.readModuleFile(DDL_RELATIVE);
        assertTrue(ddl.contains("UNIQUE KEY uk_wf_exec_record (record_id)"), "记录标识唯一键缺失");
        assertTrue(ddl.contains("UNIQUE KEY uk_record_event (record_id, event_id)"), "去重键缺失");
        assertTrue(ddl.contains("UNIQUE KEY uk_record_seq (record_id, event_seq)"), "序号键缺失");
        assertEquals(3, ExecutionSourceScan.count(ddl, "UNIQUE KEY"));
    }

    @Test
    @DisplayName("Q-11 整值锁列宽与代码常量同尺（CHAR 宽度＝指纹位数）")
    void digestColumnMatchesConstant() {
        String ddl = ExecutionSourceScan.readModuleFile(DDL_RELATIVE);
        Matcher matcher = Pattern.compile("row_digest\\s+CHAR\\((\\d+)\\)").matcher(ddl);
        assertTrue(matcher.find(), "记录表缺 row_digest 定义");
        assertEquals(RowDigester.DIGEST_HEX_LENGTH, Integer.parseInt(matcher.group(1)),
                "列宽与 RowDigester 指纹位数不一致，写入会被截断");
        assertTrue(RowDigester.PRE_WRITE_MARK.length() == RowDigester.DIGEST_HEX_LENGTH);
    }

    @Test
    @DisplayName("Q-12 摘要列宽与代码侧上限同尺")
    void digestTextColumnMatchesCodeWidth() {
        String ddl = ExecutionSourceScan.readModuleFile(DDL_RELATIVE);
        Matcher matcher = Pattern.compile("error_digest\\s+VARCHAR\\((\\d+)\\)").matcher(ddl);
        assertTrue(matcher.find());
        int width = Integer.parseInt(matcher.group(1));
        assertTrue(width >= ExecutionErrorFields.DIGEST_COLUMN_WIDTH, "库宽不得窄于代码上限");
        assertTrue(width <= ErrorWidthBound.MAX_REASONABLE, "库宽异常放大，禁把摘要列当正文列用");
        Matcher both = Pattern.compile("error_digest\\s+VARCHAR\\(\\d+\\)").matcher(ddl);
        int hits = 0;
        while (both.find()) {
            hits++;
        }
        assertEquals(2, hits, "两表各一列摘要文本位");
    }

    @Test
    @DisplayName("Q-13 未完成扫描点名的非终态清单与 isTerminal() 同源")
    void unfinishedListMatchesVocabulary() {
        List<String> nonTerminal = new ArrayList<>();
        for (WorkflowStatus status : WorkflowStatus.values()) {
            if (!status.isTerminal()) {
                nonTerminal.add(status.name());
            }
        }
        assertEquals(List.of("CREATED", "IN_PROGRESS", "AWAITING_APPROVAL"), nonTerminal,
                "词表已变，须同步改 mapper 的 selectUnfinished 与本尺");
        String mapper = ExecutionSourceScan.read(ExecutionSourceScan.dbRoot(), "OneWorkflowExecutionMapper.java");
        for (String status : nonTerminal) {
            assertTrue(mapper.contains("'" + status + "'"), "扫描清单缺: " + status);
        }
        for (WorkflowStatus status : WorkflowStatus.values()) {
            if (status.isTerminal()) {
                assertFalse(mapper.contains("'" + status.name() + "'"),
                        "终态不该出现在未完成清单里: " + status.name());
            }
        }
    }

    @Test
    @DisplayName("Q-14 枚举列宽度容得下最长枚举名（现算，不留经验值）")
    void enumColumnsAreWideEnough() {
        String ddl = ExecutionSourceScan.readModuleFile(DDL_RELATIVE);
        int longest = 0;
        for (WorkflowStatus status : WorkflowStatus.values()) {
            longest = Math.max(longest, status.name().length());
        }
        longest = Math.max(longest, longestEnum(com.zl.d70.workflow.WorkflowNode.values()));
        longest = Math.max(longest, longestEnum(com.zl.d70.workflow.NodeOutcome.values()));
        longest = Math.max(longest, longestEnum(com.zl.d70.statemachine.StateErrorKind.values()));
        for (String column : List.of("status", "to_status", "current_step", "to_step", "last_outcome",
                "to_outcome", "error_kind")) {
            Matcher matcher = Pattern.compile(column + "\\s+VARCHAR\\((\\d+)\\)").matcher(ddl);
            assertTrue(matcher.find(), "缺列定义: " + column);
            assertTrue(Integer.parseInt(matcher.group(1)) > longest,
                    column + " 宽度容不下最长枚举名 " + longest);
        }
    }

    @Test
    @DisplayName("Q-15 关联位列宽与代码上限同尺（64），事件标识列宽 128")
    void correlationColumnsMatchCodeLimit() {
        String ddl = ExecutionSourceScan.readModuleFile(DDL_RELATIVE);
        assertEquals(ExecutionRow.MAX_CORRELATION_LENGTH, widthOf(ddl, "record_id"));
        assertEquals(ExecutionRow.MAX_CORRELATION_LENGTH, widthOf(ddl, "run_id"));
        assertEquals(ExecutionRow.MAX_CORRELATION_LENGTH, widthOf(ddl, "session_id"));
        assertEquals(ExecutionRow.MAX_CORRELATION_LENGTH, widthOf(ddl, "ticket_draft_id"));
        assertEquals(ExecutionRow.MAX_EVENT_ID_LENGTH, widthOf(ddl, "last_event_id"));
        assertEquals(ExecutionRow.MAX_EVENT_ID_LENGTH, widthOf(ddl, "event_id"));
    }

    @Test
    @DisplayName("Q-16 建表件自带回滚与演示数据清理段，且清理必带 WHERE")
    void rollbackSectionExists() {
        String ddl = ExecutionSourceScan.readModuleFile(DDL_RELATIVE);
        assertTrue(ddl.contains("DROP TABLE IF EXISTS " + EVENT_TABLE));
        assertTrue(ddl.contains("DROP TABLE IF EXISTS " + ROW_TABLE), "回滚须先子后主");
        assertTrue(ddl.contains("DEMO-D70-"), "演示数据须带可识别前缀，便于隔离清理");
        for (String line : ExecutionSourceScan.lines(ddl)) {
            if (line.trim().startsWith("DELETE FROM")) {
                assertTrue(line.contains("WHERE"), "禁无 WHERE 清表: " + line.trim());
            }
        }
    }

    @Test
    @DisplayName("Q-17 建表件仅落盘为草案：文件里不出现任何“表已存在”的断言口径")
    void draftStaysDraft() {
        String ddl = ExecutionSourceScan.readModuleFile(DDL_RELATIVE);
        assertTrue(ddl.contains("需逐项授权"), "缺执行授权口径说明");
        assertTrue(ddl.contains("禁以「本件存在」推定「表已存在」"), "缺推定禁令");
    }

    /** 取某表的列名清单（现算，不硬编码）。 */
    private static List<String> columns(String table) {
        String ddl = ExecutionSourceScan.readModuleFile(DDL_RELATIVE);
        int start = ddl.indexOf("CREATE TABLE IF NOT EXISTS " + table);
        if (start < 0) {
            throw new IllegalStateException("建表件里找不到表: " + table);
        }
        int end = ddl.indexOf("ENGINE = InnoDB", start);
        List<String> out = new ArrayList<>();
        for (String line : ddl.substring(start, end).split("\n")) {
            Matcher matcher = COLUMN_LINE.matcher(line.trim());
            if (matcher.matches()) {
                out.add(matcher.group(1));
            }
        }
        if (out.isEmpty()) {
            throw new IllegalStateException("列清单解析为空，尺无效: " + table);
        }
        return out;
    }

    private static List<String> poFields(String fileName) {
        String source = ExecutionSourceScan.read(ExecutionSourceScan.dbRoot(), fileName);
        List<String> out = new ArrayList<>();
        for (String line : ExecutionSourceScan.lines(ExecutionSourceScan.codeBody(source))) {
            Matcher matcher = Pattern.compile("^\\s*private\\s+[\\w<>]+\\s+(\\w+)\\s*;").matcher(line);
            if (matcher.matches()) {
                out.add(matcher.group(1));
            }
        }
        if (out.isEmpty()) {
            throw new IllegalStateException("PO 字段解析为空，尺无效: " + fileName);
        }
        return out;
    }

    private static int poFieldCount(String fileName) {
        return poFields(fileName).size();
    }

    private static List<String> insertColumns(String mapperFileName) {
        String source = ExecutionSourceScan.read(ExecutionSourceScan.dbRoot(), mapperFileName);
        String head = sliceAfter(source, "INSERT INTO ");
        String list = head.substring(head.indexOf('(') + 1, head.indexOf(") VALUES"));
        List<String> out = new ArrayList<>();
        for (String token : list.split(",")) {
            String name = token.replaceAll("[\"+\\s]", "").trim();
            if (!name.isEmpty()) {
                out.add(name);
            }
        }
        return out;
    }

    /** 取 {@code @Update} 语句本体（切到方法声明为止，禁把后续查询算进同一条尺）。 */
    private static String updateStatement(String source) {
        String tail = sliceAfter(source, "@Update(");
        int end = tail.indexOf("int casUpdate");
        if (end < 0) {
            throw new IllegalStateException("缺 casUpdate 声明，尺无效");
        }
        return tail.substring(0, end);
    }

    private static String sliceAfter(String source, String anchor) {
        int index = source.indexOf(anchor);
        if (index < 0) {
            throw new IllegalStateException("锚点不存在，尺无效: " + anchor);
        }
        return source.substring(index);
    }

    private static Set<String> minus(Set<String> all, List<String> has) {
        Set<String> out = new LinkedHashSet<>(all);
        out.removeAll(has);
        return out;
    }

    private static String snake(String field) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < field.length(); i++) {
            char c = field.charAt(i);
            if (Character.isUpperCase(c)) {
                sb.append('_').append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static int longestEnum(Enum<?>[] values) {
        int longest = 0;
        for (Enum<?> value : values) {
            longest = Math.max(longest, value.name().length());
        }
        return longest;
    }

    private static int widthOf(String ddl, String column) {
        Matcher matcher = Pattern.compile("\\b" + column + "\\s+VARCHAR\\((\\d+)\\)").matcher(ddl);
        if (!matcher.find()) {
            throw new IllegalStateException("缺 VARCHAR 列定义: " + column);
        }
        return Integer.parseInt(matcher.group(1));
    }

    /** 摘要列宽的上限尺（超过它说明有人想把摘要列当正文列用）。 */
    private static final class ErrorWidthBound {
        static final int MAX_REASONABLE = 512;

        private ErrorWidthBound() {
        }
    }
}
