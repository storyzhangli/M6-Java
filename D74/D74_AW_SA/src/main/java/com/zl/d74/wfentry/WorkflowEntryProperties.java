package com.zl.d74.wfentry;

import com.zl.d74.wfentry.WorkflowEntrySupport;

import java.util.Objects;

/**
 * 工作流入口层参数（{@value WorkflowEntrySupport#CONFIG_PREFIX} 段的唯一绑定面）。
 *
 * <p><b>为什么缺省装载而观测层缺省不装载</b>（决策 D-R3-9）：本层给的是<b>业务链路本身</b>
 * 的入口——仓内其它 {@code @RestController} 也是无条件装载的；把业务入口做成「默认不存在」
 * 会让「生产入口」这个说法名不副实。观测层则相反：它给每次执行持有轨迹实例并可能落盘，
 * 默认关闭才能让「本代交付的代码」与「默认运行的系统」解耦。两个开关不是一回事，
 * 所以缺省值不同，这一点写进交付文档而不仅写在注释里。</p>
 *
 * <p><b>校验发生在启动期</b>：越界值直接抛 {@link IllegalStateException} 并指名键名，
 * 不静默回落默认值——带着一个错的窗口秒数跑一天，比启动失败难查得多。</p>
 */
public class WorkflowEntryProperties {

    /** 入口层缺省即装载。 */
    public static final boolean DEFAULT_ENABLED = true;

    /** 幂等窗口秒缺省值（与引擎构造约束一致：须为正）。 */
    public static final long DEFAULT_WINDOW_SECONDS = 3_600L;

    /** 证据取数上限缺省值。 */
    public static final int DEFAULT_EVIDENCE_TOP_K = 5;

    /** 审计容量缺省值。 */
    public static final int DEFAULT_AUDIT_CAPACITY = 512;

    /** 审计容量上界。 */
    public static final int MAX_AUDIT_CAPACITY = 65_536;

    private boolean enabled = DEFAULT_ENABLED;
    private long windowSeconds = DEFAULT_WINDOW_SECONDS;
    private int evidenceTopK = DEFAULT_EVIDENCE_TOP_K;
    private int auditCapacity = DEFAULT_AUDIT_CAPACITY;
    private boolean auditExportEnabled;
    private String auditExportDir = WorkflowEntrySupport.DEFAULT_AUDIT_EXPORT_DIR;

    /** 本层缺省态（供 {@code @ConditionalOnProperty} 的 matchIfMissing 语义在文档里可引用）。 */
    public static boolean isDefaultEnabled() {
        return DEFAULT_ENABLED;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public long getWindowSeconds() {
        return windowSeconds;
    }

    public void setWindowSeconds(long windowSeconds) {
        this.windowSeconds = windowSeconds;
    }

    public int getEvidenceTopK() {
        return evidenceTopK;
    }

    public void setEvidenceTopK(int evidenceTopK) {
        this.evidenceTopK = evidenceTopK;
    }

    public int getAuditCapacity() {
        return auditCapacity;
    }

    public void setAuditCapacity(int auditCapacity) {
        this.auditCapacity = auditCapacity;
    }

    public boolean isAuditExportEnabled() {
        return auditExportEnabled;
    }

    public void setAuditExportEnabled(boolean auditExportEnabled) {
        this.auditExportEnabled = auditExportEnabled;
    }

    public String getAuditExportDir() {
        return auditExportDir;
    }

    public void setAuditExportDir(String auditExportDir) {
        this.auditExportDir = auditExportDir;
    }

    /**
     * 启动期校验。
     *
     * <p>约束来源逐条对应被构造件的硬性要求：窗口秒与 topK 直接进
     * {@code DeviceIssueWorkflow} 构造器（该方法对非正值抛 {@code IllegalArgumentException}），
     * 与其在运行期第一次调用时炸，不如在绑定完就炸。</p>
     */
    public void validate() {
        if (windowSeconds <= 0L) {
            throw new IllegalStateException(WorkflowEntrySupport.WINDOW_SECONDS_KEY
                    + " 须为正：" + windowSeconds);
        }
        if (evidenceTopK <= 0 || evidenceTopK > 1_000) {
            throw new IllegalStateException(WorkflowEntrySupport.EVIDENCE_TOP_K_KEY
                    + " 须在 1..1000：" + evidenceTopK);
        }
        if (auditCapacity < 1 || auditCapacity > MAX_AUDIT_CAPACITY) {
            throw new IllegalStateException(WorkflowEntrySupport.AUDIT_CAPACITY_KEY
                    + " 须在 1.." + MAX_AUDIT_CAPACITY + "：" + auditCapacity);
        }
        Objects.requireNonNull(auditExportDir, WorkflowEntrySupport.AUDIT_EXPORT_DIR_KEY + " 不可为 null");
        if (auditExportDir.isBlank()) {
            throw new IllegalStateException(WorkflowEntrySupport.AUDIT_EXPORT_DIR_KEY + " 不可为空白");
        }
    }

    /** 启动日志用（不含任何口令与身份原值）。 */
    public String describe() {
        return "workflow-entry[enabled=" + enabled + ",windowSeconds=" + windowSeconds
                + ",evidenceTopK=" + evidenceTopK + ",auditCapacity=" + auditCapacity
                + ",auditExportEnabled=" + auditExportEnabled + ",auditExportDir=" + auditExportDir + "]";
    }
}
