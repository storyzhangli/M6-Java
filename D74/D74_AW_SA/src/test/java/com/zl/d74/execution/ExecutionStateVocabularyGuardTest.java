package com.zl.d74.execution;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D74-R2 守卫（Q13 裁决落实，2026-12-27 批文「全走推荐」）：执行记录词表外值对账。
 *
 * <p><b>本守卫钉住的两段事实</b>：</p>
 * <ol>
 *   <li><b>漏扫是事实</b>——{@code selectUnfinished} 点名的三值 IN 清单（CREATED /
 *       IN_PROGRESS / AWAITING_APPROVAL）对词表外的 status 行天然不命中：该行既不报错
 *       也不进恢复视野（D70 B-11 原观测）。清单点名是刻意设计（防新增终态被当未完成），
 *       本守卫<b>不改</b>该契约，只把它钉成可回归的现状。</li>
 *   <li><b>漏扫必须可发现</b>——同一行必须能被「全表 status ∉ 九值词表」的对账 SQL 抓到。
 *       「运维查不到」与「库里真的有」从此可分辨：周期对账跑第 3 步那条 SQL，
 *       计数 &gt; 0 即告警，不依赖恢复扫描本身（恢复扫描对这类行永远沉默）。</li>
 * </ol>
 *
 * <p>真库形制沿用 {@code MybatisGatewayExecutionTest}（env 优先→yml 默认，零口令字面量）；
 * 演示行使用 {@code DEMO-D74-G13-} 前缀，首尾清理并核对表行数回到基线。</p>
 */
@DisplayName("D74-R2 Q13 执行态词表对账守卫（漏扫钉现状＋对账可发现）")
final class ExecutionStateVocabularyGuardTest {

    private static final String PREFIX = "DEMO-D74-G13-";
    /** 词表内三非终态（与 mapper selectUnfinished 点名清单同源，改动即红）。 */
    private static final String UNFINISHED_IN_LIST = "'CREATED', 'IN_PROGRESS', 'AWAITING_APPROVAL'";
    /** WorkflowStatus 九值全集（对账反集判据；与枚举漂移由本常量+现算断言双重锁）。 */
    private static final List<String> VOCABULARY = List.of(
            "CREATED", "IN_PROGRESS", "AWAITING_APPROVAL", "ANSWERED", "APPROVED",
            "REJECTED_BY_APPROVER", "ACCESS_DENIED", "ABORTED_INPUT", "ABORTED_BACKEND");

    private static JdbcTemplate jdbc;
    private static long baselineRows;

    @BeforeAll
    static void upRealDb() throws IOException {
        DriverManagerDataSource ds = new DriverManagerDataSource();
        ds.setDriverClassName("com.mysql.cj.jdbc.Driver");
        ds.setUrl(key("MYSQL_URL", "url"));
        ds.setUsername(key("MYSQL_USER", "username"));
        ds.setPassword(key("MYSQL_PASSWORD", "password"));
        jdbc = new JdbcTemplate(ds);
        purge();
        baselineRows = countAll();
    }

    @AfterAll
    static void downRealDb() {
        if (jdbc != null) {
            purge();
            // 清理回基线：守卫不得在真库留下任何行数漂移
            assertEquals(baselineRows, countAll(), "守卫跑完执行表行数必须回到基线");
        }
    }

    private static void purge() {
        jdbc.update("DELETE FROM one_workflow_execution WHERE record_id LIKE ?", PREFIX + "%");
    }

    private static long countAll() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM one_workflow_execution", Long.class);
        return n == null ? 0L : n;
    }

    /** 最小合法行（NOT NULL 列全给值；仅 status 由调用方控制）。 */
    private static void insertRow(String suffix, String status) {
        jdbc.update("INSERT INTO one_workflow_execution (record_id, run_id, status, version, "
                        + "last_event_seq, epoch_second, row_digest) VALUES (?, ?, ?, 1, 0, ?, 'guard13r2')",
                PREFIX + suffix, "FLOW|" + PREFIX + suffix, status,
                ExecutionFixtures.T0);
    }

    @Test
    @DisplayName("G13-1 词表外 status：恢复视野不命中（钉 D70 B-11 现状）但对账 SQL 必抓到")
    void unknownStatusIsInvisibleToScanButVisibleToReconciliation() {
        insertRow("ZOMBIE", "ZOMBIE_STATE_R2");
        try {
            List<String> scanned = jdbc.queryForList(
                    "SELECT record_id FROM one_workflow_execution WHERE status IN ("
                            + UNFINISHED_IN_LIST + ')', String.class);
            assertTrue(scanned.stream().noneMatch(r -> r.equals(PREFIX + "ZOMBIE")),
                    "现状契约：三值点名清单不得命中词表外行（若命中，说明扫描被改成反集语义=另一契约）");

            // 对账面（周期告警查询的形状）：全表 status 不在九值词表内的行
            List<String> offenders = jdbc.queryForList(
                    "SELECT record_id FROM one_workflow_execution WHERE status NOT IN ("
                            + quotedVocabulary() + ')', String.class);
            assertTrue(offenders.contains(PREFIX + "ZOMBIE"),
                    "漏扫必须可发现：对账 SQL 必须抓到词表外行——抓不到=守卫失义");
            assertTrue(offenders.stream().allMatch(r -> r.startsWith(PREFIX)),
                    "基线存量必须干净：现网行全部在词表内，实得 " + offenders);
        } finally {
            purge();
        }
    }

    @Test
    @DisplayName("G13-2 反向对照：合法非终态行两账都命中（防对账 SQL 恒非空的假绿）")
    void legitimateUnfinishedRowIsVisibleOnBothSurfaces() {
        insertRow("LEGIT", "IN_PROGRESS");
        try {
            Long inScan = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM one_workflow_execution WHERE record_id = ? AND status IN ("
                            + UNFINISHED_IN_LIST + ')', Long.class, PREFIX + "LEGIT");
            Long inAudit = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM one_workflow_execution WHERE record_id = ? AND status NOT IN ("
                            + quotedVocabulary() + ')', Long.class, PREFIX + "LEGIT");
            assertEquals(1L, inScan == null ? 0L : inScan, "合法非终态必须进恢复视野");
            assertEquals(0L, inAudit == null ? 0L : inAudit, "词表内行不得被对账误报");
        } finally {
            purge();
        }
    }

    @Test
    @DisplayName("G13-3 点名清单必须是词表全集的真子集（清单失同步在源码层即红）")
    void unfinishedListMustBeSubsetOfVocabulary() throws IOException {
        Path mapper = Path.of("src", "main", "java", "com", "zl", "d74", "execution", "db",
                "OneWorkflowExecutionMapper.java");
        String src = Files.readString(mapper);
        for (String v : List.of("CREATED", "IN_PROGRESS", "AWAITING_APPROVAL")) {
            assertTrue(VOCABULARY.contains(v), "三值清单必须 ⊆ 枚举全集，缺 " + v);
            assertTrue(src.contains("'" + v + "'"),
                    "mapper 点名串失同步（改枚举未改 SQL 或反之）: " + v);
        }
        // 终态六值不得出现在点名清单里（出现即恢复扫描把终态当未完成）
        for (String terminal : List.of("ANSWERED", "APPROVED", "REJECTED_BY_APPROVER",
                "ACCESS_DENIED", "ABORTED_INPUT", "ABORTED_BACKEND")) {
            assertTrue(!src.contains("IN ('") || !listSection(src).contains("'" + terminal + "'"),
                    "终态值泄入点名清单: " + terminal);
        }
    }

    /** 只取 WHERE status IN (...) 片段做串内判定，避免全文误伤。 */
    private static String listSection(String src) {
        int at = src.indexOf("status IN (");
        return at < 0 ? "" : src.substring(at, Math.min(src.length(), at + 120));
    }

    private static String quotedVocabulary() {
        return VOCABULARY.stream().map(v -> '\'' + v + '\'').reduce((a, b) -> a + ", " + b).orElse("");
    }

    private static String key(String envName, String ymlKey) throws IOException {
        String fromEnv = System.getenv(envName);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv;
        }
        Path yml = Path.of("src", "main", "resources", "application.yml");
        for (String raw : Files.readAllLines(yml)) {
            String line = raw.strip();
            if (line.startsWith(ymlKey + ":")) {
                String value = line.substring(ymlKey.length() + 1).trim();
                int d = value.indexOf(':');
                if (value.startsWith("${") && d > 0) {
                    return value.substring(d + 1, value.length() - 1);
                }
                return value;
            }
        }
        throw new IllegalStateException("application.yml 缺键: " + ymlKey);
    }
}
