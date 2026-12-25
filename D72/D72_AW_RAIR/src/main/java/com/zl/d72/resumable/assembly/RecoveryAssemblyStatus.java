package com.zl.d72.resumable.assembly;

import com.zl.d72.execution.ExecutionRowGateway;
import com.zl.d72.execution.WorkflowExecutionSettings;
import com.zl.d72.execution.db.MybatisExecutionRowGateway;
import com.zl.d72.execution.journal.FileExecutionRowGateway;

import java.util.List;
import java.util.Objects;

/**
 * 恢复层接线的自证件（把「接没接上、走哪条通道、参数是多少」变成可机检的封闭位）。
 *
 * <p><b>为什么要有本件</b>：接线类改动最坏的失效方式不是抛异常，而是「静默没接上」——
 * 容器照常启动，恢复层 bean 缺席，调度位拿到空 provider，日志里只有一行 warn，
 * 事后没人能回答「生产上这条链路到底通不通」。本件的作用就是把接线结果固化成一个
 * 必须被显式构造、且构造时即校验的对象：装配点建不出它，就说明装配没走完。</p>
 *
 * <p><b>校验即构造（无旁路）</b>：网关层名必须落在在册两值之内，通道名与层名必须互相对应。
 * 这里刻意不做「未知层名只记不报」的宽松处理——一旦将来新增第三种通道而忘了登记，
 * 本件应当立刻失败，而不是让一个未登记的通道名顺着导出件流进证据文档。</p>
 *
 * <p><b>敏感面</b>：本件不含任何记录标识、用户标识、口令或 JDBC 串，只有通道名、层名与四个数值，
 * 因此可以安全地整份打进启动日志与证据导出件（同 {@code ResumeDecision#line()} 的纪律）。</p>
 */
public final class RecoveryAssemblyStatus {

    /** 在册通道名（封闭值，与配置键 {@code app.workflow-recovery-assembly.channel} 的取值同源）。 */
    public static final String CHANNEL_FILE = "file";
    /** 在册通道名：真库通道。 */
    public static final String CHANNEL_DB = "db";

    /** 通道名 → 该通道网关应报的层名（唯一映射位，禁在别处再写一份对应关系）。 */
    private static final String LAYER_OF_FILE_CHANNEL = FileExecutionRowGateway.LAYER;
    private static final String LAYER_OF_DB_CHANNEL = MybatisExecutionRowGateway.LAYER;

    private final String channel;
    private final String gatewayLayer;
    private final long maxEventRows;
    private final int historyReadLimit;
    private final int unfinishedScanLimit;
    private final long staleAfterSeconds;
    private final boolean durableStoreAssembled;
    private final boolean sweepAssembled;

    private RecoveryAssemblyStatus(String channel, String gatewayLayer, WorkflowExecutionSettings settings,
                                   boolean durableStoreAssembled, boolean sweepAssembled) {
        Objects.requireNonNull(settings, "settings 不可为空（参数位必须由属性件给出）");
        this.channel = requireCode(channel, "channel");
        this.gatewayLayer = requireCode(gatewayLayer, "gatewayLayer");
        if (!List.of(CHANNEL_FILE, CHANNEL_DB).contains(this.channel)) {
            throw new IllegalArgumentException("未登记的接线通道: " + this.channel);
        }
        if (!List.of(LAYER_OF_FILE_CHANNEL, LAYER_OF_DB_CHANNEL).contains(this.gatewayLayer)) {
            throw new IllegalArgumentException("未登记的网关层名: " + this.gatewayLayer);
        }
        String expected = CHANNEL_DB.equals(this.channel) ? LAYER_OF_DB_CHANNEL : LAYER_OF_FILE_CHANNEL;
        if (!expected.equals(this.gatewayLayer)) {
            throw new IllegalArgumentException("通道与网关层名不对应: channel=" + this.channel
                    + " 应配 layer=" + expected + "，实得 " + this.gatewayLayer);
        }
        this.maxEventRows = settings.maxEventRows();
        this.historyReadLimit = settings.historyReadLimit();
        this.unfinishedScanLimit = settings.unfinishedScanLimit();
        this.staleAfterSeconds = settings.staleAfterSeconds();
        this.durableStoreAssembled = durableStoreAssembled;
        this.sweepAssembled = sweepAssembled;
    }

    /**
     * 装配点专用工厂：网关实到才建得出本件。
     *
     * @param gateway              已装配的行网关（不可为空）
     * @param settings             已由属性件校验的运行参数（不可为空）
     * @param durableStoreAssembled 持久存储 bean 是否在位
     * @param sweepAssembled       恢复扫描器 bean 是否在位
     */
    public static RecoveryAssemblyStatus of(ExecutionRowGateway gateway, WorkflowExecutionSettings settings,
                                            boolean durableStoreAssembled, boolean sweepAssembled) {
        Objects.requireNonNull(gateway, "gateway 不可为空（接线自证必须读到真实网关）");
        return new RecoveryAssemblyStatus(channelOf(gateway.layerName()), gateway.layerName(), settings,
                durableStoreAssembled, sweepAssembled);
    }

    /** 层名 → 通道名（与 {@link #LAYER_OF_FILE_CHANNEL} 同源反查，映射表只有一份）。 */
    private static String channelOf(String layerName) {
        if (LAYER_OF_FILE_CHANNEL.equals(layerName)) {
            return CHANNEL_FILE;
        }
        if (LAYER_OF_DB_CHANNEL.equals(layerName)) {
            return CHANNEL_DB;
        }
        return "UNKNOWN";
    }

    private static String requireCode(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不可为空");
        }
        return value;
    }

    public String channel() {
        return channel;
    }

    public String gatewayLayer() {
        return gatewayLayer;
    }

    public long maxEventRows() {
        return maxEventRows;
    }

    public int historyReadLimit() {
        return historyReadLimit;
    }

    public int unfinishedScanLimit() {
        return unfinishedScanLimit;
    }

    public long staleAfterSeconds() {
        return staleAfterSeconds;
    }

    public boolean durableStoreAssembled() {
        return durableStoreAssembled;
    }

    public boolean sweepAssembled() {
        return sweepAssembled;
    }

    /** 接线是否完整：通道在位 ＋ 持久存储在位（扫描器缺席只影响定时扫描，不影响接线本身）。 */
    public boolean fullyWired() {
        return durableStoreAssembled;
    }

    /** 单行摘要（可直接进启动日志，不含任何标识值）。 */
    public String line() {
        return "channel=" + channel + ",layer=" + gatewayLayer
                + ",maxEventRows=" + maxEventRows + ",historyReadLimit=" + historyReadLimit
                + ",unfinishedScanLimit=" + unfinishedScanLimit + ",staleAfterSeconds=" + staleAfterSeconds
                + ",durableStore=" + durableStoreAssembled + ",sweep=" + sweepAssembled;
    }

    /** 导出件表头（与 {@link #row()} 同序，供证据文档直接落表）。 */
    public static String header() {
        return "| 通道 | 网关层 | 事件行上限 | 历史读上限 | 未完成扫描上限 | 新鲜度边界(秒) | 持久存储在位 | 扫描器在位 |";
    }

    /** 导出件分隔行。 */
    public static String divider() {
        return "| --- | --- | --- | --- | --- | --- | --- | --- |";
    }

    /** 本件对应的导出行。 */
    public String row() {
        return "| " + channel + " | " + gatewayLayer + " | " + maxEventRows + " | " + historyReadLimit
                + " | " + unfinishedScanLimit + " | " + staleAfterSeconds
                + " | " + (durableStoreAssembled ? "是" : "否")
                + " | " + (sweepAssembled ? "是" : "否") + " |";
    }
}
