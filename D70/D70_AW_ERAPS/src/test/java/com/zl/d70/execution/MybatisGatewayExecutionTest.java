package com.zl.d70.execution;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.zl.d70.execution.db.MybatisExecutionRowGateway;
import com.zl.d70.execution.db.OneWorkflowExecutionEventMapper;
import com.zl.d70.execution.db.OneWorkflowExecutionMapper;
import com.zl.d70.statemachine.ErrorSummary;
import com.zl.d70.statemachine.ExecutionRecord;
import com.zl.d70.statemachine.StateErrorKind;
import com.zl.d70.statemachine.WorkflowStateMachine;
import com.zl.d70.workflow.WorkflowNode;
import com.zl.d70.workflow.WorkflowStatus;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真库行网关用例（本代 D70 授权轮 R1.2 新增，封闭缺口 G-6）。
 *
 * <p><b>为什么常规回归里没有本件</b>：它连的是本机 {@code ai_db} 的
 * {@code one_workflow_execution} ＋ {@code one_workflow_execution_event} 两表。建表属 DDL，
 * 未授权时库里根本没有这两张表，硬跑只会把「没建表」写成「代码错」。故本件带环境开关
 * {@code D70_DB_IT=true} 才启用；常规 {@code mvn test} 一律整类跳过（跳过≠通过，
 * 判定见 {@code docs/evidence/D70/D70-测试汇总.md} 的 {@code V-10} 行）。</p>
 *
 * <p><b>为什么用 {@link AnnotationConfigApplicationContext} 而不是 {@code @SpringBootTest}</b>：
 * 本线既有 468＋ 项用例对装配类验证一律走轻量上下文（见 {@code mainchain/MainChainAssemblyTest}
 * 的同款注释），且本件只需要「数据源 ＋ MyBatis 映射 ＋ 事务」三件套，
 * 起全量 Boot 上下文会把 Redis／模型客户端的启动副作用一起拽进来，失败时分不清是谁的锅。</p>
 *
 * <p><b>装配刻意与前代同参</b>：{@link MybatisSqlSessionFactoryBean} ＋
 * {@code map-underscore-to-camel-case=true} ＋ {@code @EnableTransactionManagement}
 * ＋ 真实的 {@link MybatisExecutionRowGateway} bean。三者缺一，本件测的就不是生产路径：
 * 少了事务代理，「CAS 未命中时事件行一起回滚」永远测不到；
 * 少了 mybatis-spring 的异常翻译，网关里 {@code catch (DuplicateKeyException)} 那一支
 * 永远走不到（原生 MyBatis 抛的是 {@code PersistenceException}）。</p>
 *
 * <p><b>数据面纪律</b>：所有 record_id 带 {@code DEMO-D70-} 前缀；{@link #清理真库现场()}
 * 只按该前缀删，禁无条件清表；凭据按「环境变量优先 → 当前模块 {@code application.yml} 的
 * {@code ${ENV:default}} 默认值」解析，禁在本件硬编码口令，禁把口令写进任何输出。</p>
 */
@DisplayName("真库行网关（MyBatis＋ai_db 两表；需 D70_DB_IT=true）")
@EnabledIfEnvironmentVariable(named = "D70_DB_IT", matches = "true")
class MybatisGatewayExecutionTest {

    /** 演示数据前缀（与建表草案的回滚段同尺，清理只认这个前缀）。 */
    private static final String PREFIX = "DEMO-D70-IT-";

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([A-Za-z0-9_]+):(.*)\\}");

    private static AnnotationConfigApplicationContext ctx;
    private static MybatisExecutionRowGateway gateway;
    private static DataSource dataSource;
    private static final AtomicInteger SEQ = new AtomicInteger();

    /** 参数集（与文件通道用例同尺，差别只在网关实现）。 */
    private static WorkflowExecutionSettings settings() {
        return new WorkflowExecutionSettings(8L, 8, 50, 3_600L);
    }

    private static String rid(String tag) {
        return PREFIX + tag + "-" + SEQ.incrementAndGet();
    }

    @BeforeAll
    static void 起真库装配() {
        ctx = new AnnotationConfigApplicationContext(ExecDbConfig.class);
        gateway = ctx.getBean(MybatisExecutionRowGateway.class);
        dataSource = ctx.getBean(DataSource.class);
        // 建表未执行时立刻说明原因，禁让后面 15 项各自抛一堆看不懂的 SQL 错
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM information_schema.TABLES "
                    + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME IN "
                    + "('one_workflow_execution','one_workflow_execution_event')");
            rs.next();
            assertTrue(rs.getInt(1) == 2, "真库缺表：请先执行 src/main/resources/db/schema-one-workflow-execution.sql");
        } catch (SQLException ex) {
            throw new IllegalStateException("真库不可达（本件只在 MySQL ai_db 可达时运行）: " + ex.getMessage(), ex);
        }
        System.out.println("[DB-IT] layer=" + gateway.layerName() + " 既有记录行数=" + gateway.countRows());
    }

    @AfterAll
    static void 清理真库现场() {
        if (gateway == null) {
            return;
        }
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            int events = st.executeUpdate("DELETE FROM one_workflow_execution_event "
                    + "WHERE record_id LIKE '" + PREFIX + "%'");
            int rows = st.executeUpdate("DELETE FROM one_workflow_execution "
                    + "WHERE record_id LIKE '" + PREFIX + "%'");
            System.out.println("[DB-IT] 清理 事件行=" + events + " 记录行=" + rows
                    + " ; 剩余记录行=" + gateway.countRows());
        } catch (SQLException ex) {
            System.out.println("[DB-IT] 清理失败（不掩盖，如实报）: " + ex.getMessage());
        } finally {
            ctx.close();
        }
    }

    // ------------------------------------------------------------------
    // 列面／索引面（结构实证，与 DDL 草案逐位对账）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("DB-01 列面：主表 21 列、事件表 18 列，事件表无 updated_at")
    void 列面与草案一致() throws Exception {
        assertEquals(21, columnCount("one_workflow_execution"), "主表列数须与草案 21 列一致");
        assertEquals(18, columnCount("one_workflow_execution_event"), "事件表列数须与草案 18 列一致");
        assertFalse(hasColumn("one_workflow_execution_event", "updated_at"),
                "事件表刻意不留 updated_at（只插不改，改动时刻无意义）");
        assertTrue(hasColumn("one_workflow_execution", "row_digest"), "整值锁位缺列则 CAS 第三条件形同虚设");
    }

    @Test
    @DisplayName("DB-02 索引面：三唯一一键＋两普通键，列序逐位核对")
    void 索引面核对() throws Exception {
        assertEquals("record_id", indexColumns("one_workflow_execution", "uk_wf_exec_record"));
        assertEquals("record_id,event_id", indexColumns("one_workflow_execution_event", "uk_record_event"));
        assertEquals("record_id,event_seq", indexColumns("one_workflow_execution_event", "uk_record_seq"));
        assertEquals("record_id,version", indexColumns("one_workflow_execution", "idx_wf_exec_version"));
        assertEquals("status", indexColumns("one_workflow_execution", "idx_wf_exec_status"));
        assertTrue(isUnique("one_workflow_execution", "uk_wf_exec_record"), "去重位必须唯一");
        assertTrue(isUnique("one_workflow_execution_event", "uk_record_seq"), "序号位必须唯一，否则乱序写无人拦");
        assertFalse(isUnique("one_workflow_execution", "idx_wf_exec_status"), "状态扫描位是普通索引");
    }

    // ------------------------------------------------------------------
    // 写入与冲突（G-6 的主体：真库行为分支）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("DB-03 登记往返：v0 落库后逐位读回一致，登记事件行自 REG: 起")
    void 登记往返一致() {
        String id = rid("03");
        DurableStateMachineStore store = newStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        machine.open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);

        ExecutionRow back = gateway.findRow(id);
        assertNotNull(back, "登记后必须能按标识读回");
        assertEquals(id, back.recordId());
        assertEquals(WorkflowStatus.CREATED, back.status());
        assertEquals(0L, back.version());
        assertNull(back.lastEventId(), "R-1：v0 行不得带事件标识");
        assertEquals(ExecutionFixtures.SESSION_ID, back.sessionId());
        assertEquals(16, back.rowDigest().length(), "行指纹须 16 位十六进制");
        assertEquals(back, ExecutionRow.fromJournalLine(back.journalLine()),
                "行模型↔磁盘行须可逆（读写同一套字段的间接实证）");
        assertEquals(1, gateway.countEvents(id), "登记行本身要留痕");
        assertEquals(1, store.countEventsFor(id));
        assertNotNull(gateway.findEvent(id, ExecutionEventRow.REGISTER_PREFIX + id), "登记行标识须为 REG:+记录标识");
    }

    @Test
    @DisplayName("DB-04 重复登记：撞重键翻成 false 并回查胜出者，库内仍一行")
    void 重复登记返回false() throws Exception {
        String id = rid("04");
        DurableStateMachineStore store = newStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        ExecutionRecord opened = machine.open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0,
                ExecutionFixtures.SESSION_ID).record();

        assertFalse(store.register(opened), "同标识二次登记须判为重复（DuplicateKeyException 翻译面）");
        assertEquals(id, gateway.findRow(id).recordId(), "撞重键后回查必须还能读到原行");
        assertEquals(1, countRowsOf(id), "库里该标识只能有一行");
        assertEquals(1, store.registerDuplicateCount(), "撞重计数走 registerDuplicate 而非 registerSuccess");
        assertEquals(1, store.registerSuccessCount(), "登记成功那一次由 open 本身产生，重登记只加撞重计数");
    }

    @Test
    @DisplayName("DB-05 生效推进：记录行版本＋1，事件行同事务追加")
    void 推进写两表() {
        String id = rid("05");
        DurableStateMachineStore store = newStore();
        WorkflowStateMachine machine = new WorkflowStateMachine(store);
        machine.open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        WorkflowStateMachine.SubmitResult result = machine.submit(id,
                ExecutionFixtures.begin("EV-DB05-1", 1L, ExecutionFixtures.T0 + 1L));

        assertEquals(WorkflowStateMachine.ApplyOutcome.APPLIED, result.outcome());
        ExecutionRow back = gateway.findRow(id);
        assertEquals(1L, back.version());
        assertEquals(WorkflowStatus.IN_PROGRESS, back.status());
        assertEquals(WorkflowNode.CLASSIFY, back.currentStep());
        assertEquals("EV-DB05-1", back.lastEventId());
        assertEquals(1L, back.lastEventSeq());
        assertEquals(2, gateway.countEvents(id), "登记行＋推进行共 2 格留痕");
        assertEquals(1L, gateway.findEvent(id, "EV-DB05-1").version());
    }

    @Test
    @DisplayName("DB-06 陈旧基准：CAS 未命中返回 false，且同事务事件行回滚不留残行")
    void 陈旧基准回滚事件行() {
        String id = rid("06");
        WorkflowStateMachine machine = new WorkflowStateMachine(newStore());
        machine.open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        ExecutionRow base = gateway.findRow(id);
        machine.submit(id, ExecutionFixtures.begin("EV-DB06-LIVE", 1L, ExecutionFixtures.T0 + 1L));
        int before = gateway.countEvents(id);

        // 用 v0 快照当基准、造一条 seq 未占用（77）的推进事件：唯一键都不撞，
        // 于是 false 只能来自「version＋row_digest 没命中」这一支。
        ExecutionRow live = gateway.findRow(id);
        ExecutionRow staleNext = new ExecutionRow(live.recordId(), live.runId(), live.status(), live.currentStep(),
                live.lastOutcome(), live.sessionId(), live.ticketDraftId(), 1L, "EV-DB06-STALE", 77L,
                live.error(), live.epochSecond(), "0000000000000000").withRecomputedDigest();
        ExecutionEventRow staleEvent = new ExecutionEventRow(id, "EV-DB06-STALE", 77L, 1L,
                WorkflowStatus.IN_PROGRESS, WorkflowNode.CLASSIFY, live.lastOutcome(),
                ExecutionFixtures.SESSION_ID, null, null, ExecutionFixtures.T0 + 2L);

        assertFalse(gateway.applyCas(base, staleNext, staleEvent), "基准版本已被抢，须判冲突");
        assertEquals(before, gateway.countEvents(id), "冲突时事件行必须随事务回滚（真库版撕裂语义）");
        assertEquals(1L, gateway.findRow(id).version(), "冲突不得动版本");
    }

    @Test
    @DisplayName("DB-07 绕写侧改列：整值锁拒当正常记录，读侧与 CAS 入口同一条闸")
    void 篡改列被整值锁拒() throws Exception {
        String id = rid("07");
        DurableStateMachineStore store = newStore();
        new WorkflowStateMachine(store).open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0,
                ExecutionFixtures.SESSION_ID);
        // 刻意改 session_id 而不是枚举列：改枚举会先撞「类型面」那道闸（另见 DB-10），
        // 本项要验的是「形状仍合法、但指纹与内容不自洽」这一支。改完在末尾复原，
        // 禁给其它用例的未完成扫描留脏行（脏行会让整条扫描中断，见 DB-17）。
        update("UPDATE one_workflow_execution SET session_id='S-70-9999' WHERE record_id='" + id + "'");

        ExecutionRow tampered = gateway.findRow(id);
        assertFalse(RowDigester.matches(tampered), "内容改了而指纹列没改，指纹必然失配");
        ExecutionRowUnavailableException read = assertThrows(ExecutionRowUnavailableException.class,
                () -> store.find(id), "存储层禁把不自洽行当正常记录返回");
        assertEquals(ExecutionRowUnavailableException.Reason.ROW_CORRUPT, read.reason());
        assertEquals(1L, store.untrustedRowRejectCount(), "拒收须计数，否则静默成「查不到」");
        ExecutionRow live = gateway.findRow(id);
        assertThrows(ExecutionRowUnavailableException.class,
                () -> gateway.applyCas(live, live.withRecomputedDigest(), null),
                "以不自洽行为基准的 CAS 必须在入口就被拒");
        update("UPDATE one_workflow_execution SET session_id='" + ExecutionFixtures.SESSION_ID
                + "' WHERE record_id='" + id + "'");
        assertTrue(RowDigester.matches(gateway.findRow(id)), "改回原列值后行须重新自洽（复原面同 DB-17）");
    }

    @Test
    @DisplayName("DB-08 事件去重键：同 (record_id,event_id) 二次直插被库层拦下")
    void 事件标识唯一键生效() throws Exception {
        String id = rid("08");
        new WorkflowStateMachine(newStore()).open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0,
                ExecutionFixtures.SESSION_ID);
        String firstInsert = "INSERT INTO one_workflow_execution_event (record_id, event_id, event_seq, version,"
                + " to_status, epoch_second) VALUES ('" + id + "', 'EV-DB08', 5, 5, 'IN_PROGRESS', "
                + (ExecutionFixtures.T0 + 5) + ")";
        update(firstInsert);
        assertEquals(2, gateway.countEvents(id), "首插应落一行（登记行＋本行），否则撞的是别的键");
        SQLException ex = assertThrows(SQLException.class, () -> update(firstInsert));
        assertTrue(ex.getMessage().contains("Duplicate"), "须是唯一键冲突而非语法错: " + ex.getMessage());
    }

    @Test
    @DisplayName("DB-09 事件序号键：同 (record_id,event_seq) 换标识仍被拦，乱序写库层不留")
    void 事件序号唯一键生效() throws Exception {
        String id = rid("09");
        new WorkflowStateMachine(newStore()).open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0,
                ExecutionFixtures.SESSION_ID);
        update("INSERT INTO one_workflow_execution_event (record_id, event_id, event_seq, version, to_status,"
                + " epoch_second) VALUES ('" + id + "', 'EV-DB09-A', 6, 6, 'IN_PROGRESS', "
                + (ExecutionFixtures.T0 + 6) + ")");
        SQLException ex = assertThrows(SQLException.class, () -> update(
                "INSERT INTO one_workflow_execution_event (record_id, event_id, event_seq, version, to_status,"
                        + " epoch_second) VALUES ('" + id + "', 'EV-DB09-B', 6, 7, 'IN_PROGRESS', "
                        + (ExecutionFixtures.T0 + 7) + ")"));
        assertTrue(ex.getMessage().contains("Duplicate"), "uk_record_seq 未生效: " + ex.getMessage());
    }

    @Test
    @DisplayName("DB-10 列值越出类型面：枚举名换人读侧判 SHAPE_VIOLATION，不返空也不返脏行")
    void 枚举越界判形状违例() throws Exception {
        String id = rid("10");
        new WorkflowStateMachine(newStore()).open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0,
                ExecutionFixtures.SESSION_ID);
        update("UPDATE one_workflow_execution SET status='NOT_A_STATUS' WHERE record_id='" + id + "'");

        ExecutionRowUnavailableException ex = assertThrows(ExecutionRowUnavailableException.class,
                () -> gateway.findRow(id));
        assertEquals(ExecutionRowUnavailableException.Reason.SHAPE_VIOLATION, ex.reason());
        // 恢复扫描把「行不可信」就地翻成处置值，禁冒泡成扫描中断
        WorkflowExecutionRecovery recovery = new WorkflowExecutionRecovery(gateway, settings(),
                () -> ExecutionFixtures.T0);
        assertEquals(RecoveryDisposition.ROW_CORRUPT, recovery.inspect(id).disposition());
        // 复原枚举列：本用例之后还有扫描类用例，禁留脏行
        update("UPDATE one_workflow_execution SET status='CREATED' WHERE record_id='" + id + "'");
        assertTrue(RowDigester.matches(gateway.findRow(id)), "复原后内容须重新与指纹自洽");
    }

    @Test
    @DisplayName("DB-17 脏行对恢复扫描的三个方向：指纹失配仍被扫出判 ROW_CORRUPT、非法链态静默漏扫、步态冲突中断整扫")
    void 脏行与扫描的两种方向() throws Exception {
        String id = rid("17");
        DurableStateMachineStore store = newStore();
        new WorkflowStateMachine(store).open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0,
                ExecutionFixtures.SESSION_ID);
        int readable = gateway.findUnfinishedRows(200).size();
        assertTrue(readable >= 1, "扫描基线须可用，否则本项断言没有意义");

        // 方向一：只破指纹（列值仍是合法形态）＝扫描照跑，逐条判定把它报成 ROW_CORRUPT
        update("UPDATE one_workflow_execution SET session_id='S-70-BROKEN' WHERE record_id='" + id + "'");
        WorkflowExecutionRecovery recovery = new WorkflowExecutionRecovery(gateway, settings(),
                () -> ExecutionFixtures.T0);
        assertEquals(RecoveryDisposition.ROW_CORRUPT, recovery.inspect(id).disposition(),
                "不自洽行必须被点名，禁当成正常记录");
        assertTrue(gateway.findUnfinishedRows(200).stream().anyMatch(r -> id.equals(r.recordId())),
                "方向一下扫描不得中断");

        // 方向二：破 status 列（枚举名换人）＝该行不再命中「非终态」筛选，
        // 于是既不报错也不被复活——从恢复视角<b>静默消失</b>。本项把这一方向钉成断言，
        // 并在证据件里登记为边界（越出词表的链态位是「隐形漏扫」，不是「中断」）。
        update("UPDATE one_workflow_execution SET status='NOT_A_STATUS' WHERE record_id='" + id + "'");
        List<String> afterStatusBreak = gateway.findUnfinishedRows(200).stream().map(ExecutionRow::recordId).toList();
        assertFalse(afterStatusBreak.contains(id), "非法链态行不再命中非终态筛选，实为仍被扫出");
        assertTrue(afterStatusBreak.size() < readable, "漏扫量须可核对：脏行从结果里掉了出去");
        update("UPDATE one_workflow_execution SET status='CREATED' WHERE record_id='" + id + "'");

        // 方向三：status 仍是合法非终态，但步位与链态组合不成立＝读侧建不出行对象，
        // 此时扫描<b>整体中断</b>（fail-closed，禁跳过脏行继续报安全）。
        update("UPDATE one_workflow_execution SET current_step='RISK' WHERE record_id='" + id + "'");
        ExecutionRowUnavailableException ex = assertThrows(ExecutionRowUnavailableException.class,
                () -> gateway.findUnfinishedRows(200),
                "一行读不出来时禁静默跳过——那会把「待人工修」报成「一切正常」");
        assertEquals(ExecutionRowUnavailableException.Reason.SHAPE_VIOLATION, ex.reason());

        update("UPDATE one_workflow_execution SET current_step=NULL, session_id='" + ExecutionFixtures.SESSION_ID
                + "' WHERE record_id='" + id + "'");
        assertEquals(readable, gateway.findUnfinishedRows(200).size(), "各列改回原值后扫描须恢复");
        assertTrue(RowDigester.matches(gateway.findRow(id)), "复原后内容须重新与指纹自洽");
    }

    // ------------------------------------------------------------------
    // 恢复／重复触发（真库跨实例＝前代「重启」的等价面）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("DB-11 跨实例恢复：新存储读回挂起现场，判 NEEDS_HUMAN 且留痕可重建")
    void 跨实例恢复挂起态() {
        String id = rid("11");
        WorkflowStateMachine first = new WorkflowStateMachine(newStore());
        ExecutionFixtures.awaitingRecord(first, id, ExecutionFixtures.T0);

        // 新 store＋新 recovery＝另一个进程；判定尺：待人工态优先于「可续跑」
        DurableStateMachineStore second = newStore();
        WorkflowExecutionRecovery recovery = new WorkflowExecutionRecovery(gateway, second.settings(),
                () -> ExecutionFixtures.T0 + 10L);
        RecoveryPlan plan = recovery.inspect(id);
        assertEquals(RecoveryDisposition.NEEDS_HUMAN, plan.disposition(), plan.note());
        assertEquals(2L, plan.version());
        assertEquals(WorkflowStatus.AWAITING_APPROVAL, plan.status());
        assertEquals(3L, plan.eventRows(), "登记＋BEGIN＋SUSPEND 共 3 格留痕");
        assertTrue(second.historyComplete(id), "真库留痕须足以重建到当前版本");
        assertEquals(3, second.history(id).size(), "历史重建段数须与留痕行数一致");
        assertEquals(ExecutionFixtures.DRAFT_ID, second.find(id).orElseThrow().ticketDraftId(),
                "挂起态的草稿关联位须原样读回");
    }

    @Test
    @DisplayName("DB-12 重复触发：换实例重放已生效事件判 DUPLICATE，版本与留痕均不动")
    void 重复触发判重() {
        String id = rid("12");
        WorkflowStateMachine first = new WorkflowStateMachine(newStore());
        first.open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        first.submit(id, ExecutionFixtures.begin("EV-DB12-1", 1L, ExecutionFixtures.T0 + 1L));
        int events = gateway.countEvents(id);

        WorkflowStateMachine replay = new WorkflowStateMachine(newStore());
        WorkflowStateMachine.SubmitResult again = replay.submit(id,
                ExecutionFixtures.begin("EV-DB12-1", 1L, ExecutionFixtures.T0 + 1L));
        assertEquals(WorkflowStateMachine.ApplyOutcome.DUPLICATE, again.outcome(),
                "同标识重放在真库层须被去重键判重");
        assertEquals(1L, gateway.findRow(id).version(), "重放不得二次推进");
        assertEquals(events, gateway.countEvents(id), "重放不得追加留痕");
        assertTrue(replay.store() instanceof DurableStateMachineStore);
        assertEquals(1L, ((DurableStateMachineStore) replay.store()).duplicateEventHitCount());
    }

    @Test
    @DisplayName("DB-13 敏感面落库列：摘要列只装脱敏文本，原始提示词字样一律不落")
    void 敏感文本不落库() {
        String id = rid("13");
        WorkflowStateMachine machine = new WorkflowStateMachine(newStore());
        machine.open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit(id, ExecutionFixtures.deny("EV-DB13-1", 1L, ExecutionFixtures.T0 + 1L,
                StateErrorKind.PRINCIPAL_UNTRUSTED, ExecutionFixtures.SENSITIVE_RAW));

        ErrorSummary summary = machine.current(id).orElseThrow().errorSummary();
        assertNotNull(summary, "DENY 终态必须带摘要");
        List<String> digests = queryStrings("SELECT error_digest FROM one_workflow_execution WHERE record_id='"
                + id + "'");
        assertEquals(1, digests.size());
        String stored = digests.get(0);
        assertNotNull(stored);
        assertTrue(stored.length() <= 220, "摘要列宽 220，实为 " + stored.length());
        assertFalse(stored.contains("{{user_input}}"), "提示词模板字样不得进库");
        assertFalse(stored.contains("你是运维助手"), "原文片段不得进库");
        for (String marker : ErrorSummary.sensitiveMarkers()) {
            assertFalse(stored.toLowerCase().contains(marker.toLowerCase()), "敏感标记残留: " + marker);
        }
        List<String> fingerprints = queryStrings("SELECT error_fingerprint FROM one_workflow_execution "
                + "WHERE record_id='" + id + "'");
        String fp = fingerprints.get(0);
        assertTrue(fp == null || fp.matches("[0-9a-f]{64}"), "指纹列须为 64 位十六进制小写或空，实为 " + fp);
        // 事件行的同名列同样不得带原文
        List<String> eventDigests = queryStrings("SELECT error_digest FROM one_workflow_execution_event "
                + "WHERE record_id='" + id + "' AND event_id='EV-DB13-1'");
        assertEquals(stored, eventDigests.get(0), "记录行与事件行的摘要列须同源同值");
        assertFalse(eventDigests.get(0).contains(ExecutionFixtures.SENSITIVE_RAW));
    }

    @Test
    @DisplayName("DB-14 未完成扫描：终态排除、非终态命中、标识升序可逐行对账")
    void 未完成扫描面() {
        String done = rid("14a");
        String waiting = rid("14b");
        String fresh = rid("14c");
        WorkflowStateMachine machine = new WorkflowStateMachine(newStore());
        machine.open(done, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);
        machine.submit(done, ExecutionFixtures.begin("EV-DB14-A1", 1L, ExecutionFixtures.T0 + 1L));
        machine.submit(done, ExecutionFixtures.answer("EV-DB14-A2", 2L, ExecutionFixtures.T0 + 2L));
        ExecutionFixtures.awaitingRecord(machine, waiting, ExecutionFixtures.T0);
        machine.open(fresh, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0, ExecutionFixtures.SESSION_ID);

        List<String> mine = List.of(done, waiting, fresh);
        List<String> unfinished = new ArrayList<>();
        for (ExecutionRow row : gateway.findUnfinishedRows(200)) {
            if (mine.contains(row.recordId())) {
                unfinished.add(row.recordId());
            }
        }
        assertTrue(unfinished.contains(waiting), "挂起态属未完成，须进扫描结果");
        assertTrue(unfinished.contains(fresh), "登记后未推进也算未完成");
        assertFalse(unfinished.contains(done), "ANSWERED 已终态，禁被复活");
        assertEquals(unfinished.stream().sorted().toList(), unfinished, "扫描结果须按标识升序，否则两次对账不可比");
        assertEquals(2, unfinished.size(), "本件前缀共 3 条记录，未完成者应为 2 条");
    }

    @Test
    @DisplayName("DB-15 真库并发：8 线程同基准 CAS 恰一胜，库里版本只 +1")
    void 并发CAS恰一胜() throws Exception {
        String id = rid("15");
        new WorkflowStateMachine(newStore()).open(id, ExecutionFixtures.RUN_ID, ExecutionFixtures.T0,
                ExecutionFixtures.SESSION_ID);
        ExecutionRow base = gateway.findRow(id);

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger wins = new AtomicInteger();
        List<Exception> failures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int slot = i + 1;
            pool.submit(() -> {
                ready.countDown();
                go.await();
                ExecutionRow next = new ExecutionRow(base.recordId(), base.runId(), WorkflowStatus.IN_PROGRESS,
                        WorkflowNode.CLASSIFY, com.zl.d70.workflow.NodeOutcome.ACCEPTED, base.sessionId(), null,
                        1L, "EV-DB15-" + slot, slot, null, ExecutionFixtures.T0 + slot, "0000000000000000")
                        .withRecomputedDigest();
                ExecutionEventRow event = new ExecutionEventRow(base.recordId(), "EV-DB15-" + slot, slot, 1L,
                        WorkflowStatus.IN_PROGRESS, WorkflowNode.CLASSIFY,
                        com.zl.d70.workflow.NodeOutcome.ACCEPTED, base.sessionId(), null, null,
                        ExecutionFixtures.T0 + slot);
                try {
                    if (gateway.applyCas(base, next, event)) {
                        wins.incrementAndGet();
                    }
                } catch (Exception ex) {
                    synchronized (failures) {
                        failures.add(ex);
                    }
                }
                return null;
            });
        }
        ready.await(20, TimeUnit.SECONDS);
        go.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS), "并发用例超时");
        assertTrue(failures.isEmpty(), "冲突须以返回值表达，禁抛穿: " + failures);
        assertEquals(1, wins.get(), "同基准并发推进只能有一胜（乐观锁＋整值锁的库层实证）");
        assertEquals(1L, gateway.findRow(id).version(), "胜者只把版本推到 1");
        assertEquals(2, gateway.countEvents(id), "败者事件行须随事务回滚，只留登记行＋胜者行");
    }

    @Test
    @DisplayName("DB-16 行数对账：本件写入量可逐条归因，且无未登记前缀的行残留")
    void 写入量可归因() {
        int mine = countRowsLike();
        int all = gateway.countRows();
        assertTrue(all >= mine, "全表行数(" + all + ")不得小于本件前缀行数(" + mine + ")");
        List<String> orphans = queryStrings("SELECT e.record_id FROM one_workflow_execution_event e "
                + "LEFT JOIN one_workflow_execution r ON r.record_id = e.record_id "
                + "WHERE r.record_id IS NULL AND e.record_id LIKE '" + PREFIX + "%'");
        assertTrue(orphans.isEmpty(), "不得留下无主记录的事件行: " + orphans);
        System.out.println("[DB-IT] 本件前缀记录行=" + mine + " ; 全表=" + all);
    }

    // ------------------------------------------------------------------
    // 支撑
    // ------------------------------------------------------------------

    private static DurableStateMachineStore newStore() {
        return new DurableStateMachineStore(gateway, settings());
    }

    private static int countRowsOf(String recordId) throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM one_workflow_execution WHERE record_id='"
                    + recordId + "'");
            rs.next();
            return rs.getInt(1);
        }
    }

    private static int countRowsLike() {
        return queryStrings("SELECT record_id FROM one_workflow_execution WHERE record_id LIKE '"
                + PREFIX + "%'").size();
    }

    private static int columnCount(String table) throws SQLException {
        return count("SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() "
                + "AND TABLE_NAME='" + table + "'");
    }

    private static boolean hasColumn(String table, String column) throws SQLException {
        return count("SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() "
                + "AND TABLE_NAME='" + table + "' AND COLUMN_NAME='" + column + "'") == 1;
    }

    private static String indexColumns(String table, String index) throws SQLException {
        List<String> parts = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COLUMN_NAME FROM information_schema.STATISTICS "
                    + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='" + table + "' AND INDEX_NAME='" + index
                    + "' ORDER BY SEQ_IN_INDEX");
            while (rs.next()) {
                parts.add(rs.getString(1));
            }
        }
        return String.join(",", parts);
    }

    private static boolean isUnique(String table, String index) throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT MIN(NON_UNIQUE) FROM information_schema.STATISTICS "
                    + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='" + table + "' AND INDEX_NAME='" + index + "'");
            rs.next();
            return rs.getInt(1) == 0;
        }
    }

    private static int count(String sql) throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery(sql);
            rs.next();
            return rs.getInt(1);
        }
    }

    private static List<String> queryStrings(String sql) {
        List<String> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery(sql);
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("查询失败: " + sql + " / " + ex.getMessage(), ex);
        }
        return out;
    }

    private static void update(String sql) throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    /** 最小真库装配：数据源＋MyBatis 映射＋事务，键值一律从当前模块 application.yml 解析。 */
    @Configuration
    /**
     * {@code proxyTargetClass=true} 与 Boot 默认一致：网关实现了 {@code ExecutionRowGateway} 接口，
     * 用 JDK 动态代理会让 bean 只剩接口类型，本件按实现类取 bean 就取不到——
     * 这个坑本身也是「装配参数须与生产同参」的实证，禁图省事改回默认。
     */
    @EnableTransactionManagement(proxyTargetClass = true)
    @org.mybatis.spring.annotation.MapperScan(
            basePackages = "com.zl.d70.execution.db", sqlSessionFactoryRef = "d70ExecSqlSessionFactory")
    static class ExecDbConfig {

        /** 记录表映射（bean 名与生产一致，供 {@code MybatisExecutionRowGateway} 构造注入）。 */
        @Bean
        MybatisExecutionRowGateway mybatisExecutionRowGateway(OneWorkflowExecutionMapper rowMapper,
                                                              OneWorkflowExecutionEventMapper eventMapper) {
            return new MybatisExecutionRowGateway(rowMapper, eventMapper);
        }

        /** 事务管理器（生产由 Boot 自动装配，本件按同参手搭）。 */
        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        /** 数据源：url／用户名／口令按「环境变量优先 → yml 冒号后默认」取，禁在本件出现口令字面量。 */
        @Bean
        DataSource dataSource() throws IOException {
            Path yml = Path.of("src", "main", "resources", "application.yml");
            if (!Files.exists(yml)) {
                throw new IllegalStateException("未找到当前模块 application.yml（工作目录应为模块根）: "
                        + yml.toAbsolutePath());
            }
            List<String> lines = Files.readAllLines(yml, StandardCharsets.UTF_8);
            DriverManagerDataSource ds = new DriverManagerDataSource();
            ds.setDriverClassName(key(lines, "driver-class-name"));
            ds.setUrl(key(lines, "url"));
            ds.setUsername(key(lines, "username"));
            ds.setPassword(key(lines, "password"));
            return ds;
        }

        /** 会话工厂：MyBatis-Plus 版（mapper 继承 BaseMapper，原生 MyBatis 工厂注入不了通用方法）。 */
        @Bean
        SqlSessionFactory d70ExecSqlSessionFactory(DataSource dataSource) throws Exception {
            MybatisSqlSessionFactoryBean bean = new MybatisSqlSessionFactoryBean();
            bean.setDataSource(dataSource);
            MybatisConfiguration configuration = new MybatisConfiguration();
            // 与 application.yml 的 mybatis-plus.configuration 同参：下划线列名→驼峰字段
            configuration.setMapUnderscoreToCamelCase(true);
            bean.setConfiguration(configuration);
            return bean.getObject();
        }

        /** 在 spring.datasource 块内取键，并按 {@code ${ENV:default}} 解析（口令不外泄）。 */
        private static String key(List<String> lines, String key) {
            String envName = switch (key) {
                case "url" -> "MYSQL_URL";
                case "username" -> "MYSQL_USER";
                case "password" -> "MYSQL_PASSWORD";
                default -> null;
            };
            if (envName != null) {
                String fromEnv = System.getenv(envName);
                if (fromEnv != null && !fromEnv.isBlank()) {
                    return fromEnv;
                }
            }
            int blockIndent = -1;
            boolean inside = false;
            for (String raw : lines) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int indent = raw.length() - raw.stripLeading().length();
                if (!inside) {
                    if (line.equals("datasource:")) {
                        inside = true;
                        blockIndent = indent;
                    }
                    continue;
                }
                if (indent <= blockIndent) {
                    break;
                }
                if (line.startsWith(key + ":")) {
                    String value = line.substring(key.length() + 1).trim();
                    Matcher m = PLACEHOLDER.matcher(value);
                    if (m.matches()) {
                        String envv = System.getenv(m.group(1));
                        return envv == null || envv.isBlank() ? m.group(2) : envv;
                    }
                    return value;
                }
            }
            throw new IllegalStateException("application.yml 的 spring.datasource 块内未找到键 " + key);
        }
    }
}
