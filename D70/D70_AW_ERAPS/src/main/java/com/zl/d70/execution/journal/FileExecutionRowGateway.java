package com.zl.d70.execution.journal;

import com.zl.d70.execution.ExecutionEventRow;
import com.zl.d70.execution.ExecutionRow;
import com.zl.d70.execution.ExecutionRowGateway;
import com.zl.d70.execution.ExecutionRowUnavailableException;
import com.zl.d70.execution.RecoveryPlan;
import com.zl.d70.execution.RowDigester;
import com.zl.d70.workflow.WorkflowStatus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于<b>单文件追加日志</b>的行网关（本代 D70 新增：不建库也能验恢复的第二个适配器）。
 *
 * <p><b>为什么要有它</b>：本轮的硬验收是「重启后恢复未完成流程」。真库路径要验这一点，
 * 必须先有表、还得能重启进程——测试里做不到，演示里要靠额外的探针。文件通道把同一条
 * 语义压缩成「换一个网关实例指向同一个文件」，于是：</p>
 * <ul>
 *   <li>单测可以真的跑「写入 → 关掉 store → 新建 store 指向同一文件 → 恢复」，
 *       这条链路里<b>没有任何内存残留</b>可依赖（新实例只有文件路径）；</li>
 *   <li>跨进程演示只需 dump 出恢复计划，产物是文件而不是数据库连接；</li>
 *   <li>真库适配器与本件是<b>同一端口的两个实现</b>，契约用例对两者跑同一套断言，
 *       真库面一旦接通，行为差异立刻暴露（见 {@code DurableStoreContractMatrixTest}）。</li>
 * </ul>
 *
 * <p><b>格式</b>：一行一条记录，UTF-8，LF。首字符是类型标签——
 * {@code R|} 为记录行（{@link ExecutionRow#journalLine()}，13 段），
 * {@code E|} 为事件行（{@link ExecutionEventRow#canonical()}，11 段）。</p>
 *
 * <p><b>写入顺序是这件东西的核心设计（撕裂只可能丢记录行）</b>：
 * 每次生效写两行——<b>先事件行、后记录行</b>，两次 append 之间不是原子的
 * （单文件无事务；要事务就该上库，那正是真库适配器的职责）。
 * 于是「进程在中间崩掉」只有一种坏结果：<b>事件已落、记录未推进</b>。这种状态是安全的：
 * 读侧以「最后一条记录行」为准，版本停在旧值；该记录的重放事件因去重位已在文件里，
 * 判 {@code DUPLICATE}，结果收敛为「这次没发生过」，绝不会双推进。
 * 反过来（先记录后事件）会产生「记录已推进、去重位缺失」——同一事件被二次推进，不可回退。
 * 因此本件的写序不是实现细节，是<b>故障语义的选择</b>，由 {@code JournalTornWriteTest} 锁住。</p>
 *
 * <p><b>无缓存</b>：每次读都扫全文件并取每标识的最后一行。数据量口径是「恢复扫描有上限、
 * 单链事件行有上限」，因此扫描成本可控；引入缓存就会重新制造「内存与文件不一致」这一类问题，
 * 与本轮「重启后一致」的验收方向相反。</p>
 *
 * <p><b>半写行的处置</b>：段数不符或取值越域的行<b>跳过并计数</b>（不抛）。
 * 理由是文件末尾被截断是崩溃的必然产物；若读侧因此整体不可用，
 * 一条链的坏行会把全部记录的恢复检查一起拖死。计数通过
 * {@link #malformedLineCount()} 暴露，恢复层把它当「留痕不完整」处理而非忽略。</p>
 *
 * <p>记忆简语：先写脚印再写位置；读只看最后一条；坏行跳过要计数。</p>
 */
public final class FileExecutionRowGateway implements ExecutionRowGateway {

    /** 通道名。 */
    public static final String LAYER = "FILE_JOURNAL";

    /** 记录行标签。 */
    private static final String TAG_ROW = "R|";
    /** 事件行标签。 */
    private static final String TAG_EVENT = "E|";

    private final Path file;
    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicLong malformedLineCount = new AtomicLong();
    private final AtomicLong appendedLineCount = new AtomicLong();

    /**
     * @param file 日志文件路径（父目录不存在时自动创建）
     */
    public FileExecutionRowGateway(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("file 不可为空");
        }
        this.file = file.toAbsolutePath();
        try {
            Path parent = this.file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (!Files.exists(this.file)) {
                Files.writeString(this.file, "", StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            }
        } catch (IOException ex) {
            throw new ExecutionRowUnavailableException(ExecutionRowUnavailableException.Reason.CHANNEL_MISSING,
                    null, "日志文件初始化失败: " + this.file.getFileName(), ex);
        }
    }

    @Override
    public ExecutionRow findRow(String recordId) {
        ExecutionRow found = null;
        for (ExecutionRow row : readRows().values()) {
            if (row.recordId().equals(recordId)) {
                found = row;
            }
        }
        return found;
    }

    @Override
    public boolean insertRow(ExecutionRow initial, ExecutionEventRow registerEvent) {
        ObjectsCheck.both(initial, registerEvent);
        if (!initial.recordId().equals(registerEvent.recordId())) {
            throw new IllegalArgumentException("记录行与登记事件行的标识不一致，拒写");
        }
        lock.lock();
        try {
            if (findRow(initial.recordId()) != null) {
                return false;
            }
            append(TAG_EVENT + registerEvent.canonical());
            append(TAG_ROW + initial.journalLine());
            return true;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean applyCas(ExecutionRow expected, ExecutionRow next, ExecutionEventRow event) {
        ObjectsCheck.swap(expected, next);
        lock.lock();
        try {
            ExecutionRow current = findRow(expected.recordId());
            if (current == null) {
                return false;
            }
            // 基准行必须自证可信：文件可被外部编辑，「末行的指纹列」本身可能已与内容脱钩。
            // 只比字符串会放过「改了内容没改指纹列」的伪基准，整值锁在此处必须重算一次。
            if (!RowDigester.matches(current)) {
                throw new ExecutionRowUnavailableException(ExecutionRowUnavailableException.Reason.ROW_CORRUPT,
                        current.recordId(), "基准行指纹与内容不符（疑被外部改写），拒绝作为 CAS 基准", null);
            }
            // 整值条件：版本＋指纹，两个都对得上才换行（与真库适配器的 WHERE 三条件同语义）
            if (current.version() != expected.version() || !current.rowDigest().equals(expected.rowDigest())) {
                return false;
            }
            if (event != null) {
                if (!event.recordId().equals(next.recordId())) {
                    throw new IllegalArgumentException("事件行与记录行标识不一致，拒写");
                }
                if (findEvent(event.recordId(), event.eventId()) != null) {
                    // 同标识事件已在文件里：换行等于双推进，一律拒
                    return false;
                }
                append(TAG_EVENT + event.canonical());
            }
            append(TAG_ROW + next.journalLine());
            return true;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public ExecutionEventRow findEvent(String recordId, String eventId) {
        for (ExecutionEventRow event : readEvents(recordId)) {
            if (event.eventId().equals(eventId)) {
                return event;
            }
        }
        return null;
    }

    @Override
    public List<ExecutionEventRow> listEvents(String recordId, int limit) {
        List<ExecutionEventRow> all = readEvents(recordId);
        all.sort(Comparator.comparingLong(ExecutionEventRow::version));
        if (limit > 0 && all.size() > limit) {
            // 保留最新的 limit 条（与前代内存实现的「窗口留最新」同方向）
            return Collections.unmodifiableList(new ArrayList<>(all.subList(all.size() - limit, all.size())));
        }
        return Collections.unmodifiableList(all);
    }

    @Override
    public int countEvents(String recordId) {
        return readEvents(recordId).size();
    }

    @Override
    public List<ExecutionRow> findUnfinishedRows(int limit) {
        List<ExecutionRow> out = new ArrayList<>();
        for (ExecutionRow row : readRows().values()) {
            if (!row.terminal()) {
                out.add(row);
            }
        }
        out.sort(Comparator.comparing(ExecutionRow::recordId));
        if (limit > 0 && out.size() > limit) {
            return Collections.unmodifiableList(new ArrayList<>(out.subList(0, limit)));
        }
        return Collections.unmodifiableList(out);
    }

    @Override
    public int countRows() {
        return readRows().size();
    }

    @Override
    public String layerName() {
        return LAYER;
    }

    /** 跳过的坏行数（撕裂与手工改动的观测位）。 */
    public long malformedLineCount() {
        return malformedLineCount.get();
    }

    /** 本实例累计追加的行数（写入量核对用）。 */
    public long appendedLineCount() {
        return appendedLineCount.get();
    }

    /** 文件路径（演示与证据件用）。 */
    public Path file() {
        return file;
    }

    /** 当前链态（恢复演示打印现场用）。 */
    public WorkflowStatus statusOf(String recordId) {
        ExecutionRow row = findRow(recordId);
        return row == null ? null : row.status();
    }

    /** 现场摘要（一行，禁含摘要文本）。 */
    public String describe(String recordId) {
        ExecutionRow row = findRow(recordId);
        if (row == null) {
            return RecoveryPlan.absent(recordId, "文件通道无该记录").line();
        }
        return row.toString();
    }

    // ---------- 内部 ----------

    /** 每标识取最后一行（追加式文件的「当前值」＝最后写入的那条）。 */
    private Map<String, ExecutionRow> readRows() {
        Map<String, ExecutionRow> out = new LinkedHashMap<>();
        for (String line : readLines()) {
            if (!line.startsWith(TAG_ROW)) {
                continue;
            }
            try {
                ExecutionRow row = ExecutionRow.fromJournalLine(line.substring(TAG_ROW.length()));
                out.put(row.recordId(), row);
            } catch (ExecutionRow.RowViolation semanticViolation) {
                // 整行可解析但语义不合法＝被人改过，绝不能当半写行跳过：
                // 跳过后 find 返回空，下一次 register 会在同标识下追加第二条记录，历史变成两条无法分辨的链
                throw new ExecutionRowUnavailableException(ExecutionRowUnavailableException.Reason.ROW_CORRUPT,
                        recordIdHint(line), "记录行语义非法，禁当半写行跳过", semanticViolation);
            } catch (RuntimeException malformed) {
                malformedLineCount.incrementAndGet();
            }
        }
        return out;
    }

    /** 从原始行首段尽力取标识（供异常定位；取不到返回 {@code null}，禁为此再抛）。 */
    private static String recordIdHint(String line) {
        int cut = line.indexOf('|', TAG_ROW.length());
        if (cut <= TAG_ROW.length()) {
            return null;
        }
        String head = line.substring(TAG_ROW.length(), cut);
        return head.length() > ExecutionRow.MAX_CORRELATION_LENGTH ? head.substring(0, ExecutionRow.MAX_CORRELATION_LENGTH) : head;
    }

    private List<ExecutionEventRow> readEvents(String recordId) {
        List<ExecutionEventRow> out = new ArrayList<>();
        for (String line : readLines()) {
            if (!line.startsWith(TAG_EVENT)) {
                continue;
            }
            try {
                ExecutionEventRow event = ExecutionEventRow.fromCanonical(line.substring(TAG_EVENT.length()));
                if (event.recordId().equals(recordId)) {
                    out.add(event);
                }
            } catch (RuntimeException ex) {
                malformedLineCount.incrementAndGet();
            }
        }
        return out;
    }

    private List<String> readLines() {
        try {
            if (!Files.exists(file)) {
                throw new ExecutionRowUnavailableException(ExecutionRowUnavailableException.Reason.CHANNEL_MISSING,
                        null, "日志文件不存在: " + file.getFileName(), null);
            }
            return Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ExecutionRowUnavailableException(ExecutionRowUnavailableException.Reason.ACCESS_DENIED,
                    null, "日志文件读取失败: " + file.getFileName(), ex);
        }
    }

    private void append(String line) {
        try {
            Files.writeString(file, line + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            appendedLineCount.incrementAndGet();
        } catch (IOException ex) {
            throw new ExecutionRowUnavailableException(ExecutionRowUnavailableException.Reason.WRITE_CONFLICT,
                null, "日志文件追加失败: " + file.getFileName(), ex);
        }
    }

    /** 参数校验收在一处，避免两个写入方法各写一份。 */
    private static final class ObjectsCheck {
        private ObjectsCheck() {
        }

        static void both(ExecutionRow row, ExecutionEventRow event) {
            if (row == null || event == null) {
                throw new IllegalArgumentException("登记写入需要记录行与事件行同时给出");
            }
        }

        static void swap(ExecutionRow expected, ExecutionRow next) {
            if (expected == null || next == null) {
                throw new IllegalArgumentException("CAS 两端不可为空");
            }
        }
    }
}
