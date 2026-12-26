package com.zl.d73.execution;

import com.zl.d73.execution.ExecutionRow;
import com.zl.d73.execution.RecoveryDisposition;
import com.zl.d73.workflow.WorkflowNode;
import com.zl.d73.workflow.WorkflowStatus;

/**
 * 一条记录的<b>恢复判定结果</b>（本代 新增：把「扫到什么＋因此怎么做」打包成一个可比对的值）。
 *
 * <p>刻意做成 record 而不是让恢复层返回一堆散值或抛异常：恢复扫描的输出要<b>进证据表</b>
 * （重启前后逐行对账）、要能在演示里按行打印、还要在测试里整表比对。
 * 因此这里只放<b>非敏感</b>字段——标识、版本、链态、步位、年龄、事件行数、处置与说明。
 * 摘要文本刻意不放进本对象：恢复阶段关心的是「能不能继续」，摘要属排障细节，
 * 放进扫描结果会让每一次全表扫描都携带一批可能被手工改过的文本。</p>
 *
 * @param recordId    记录标识
 * @param disposition 处置类别（唯一驱动后续动作的字段）
 * @param version     记录版本；记录不存在时为 {@code -1}
 * @param status      链态；记录不存在时为 {@code null}
 * @param currentStep 当前步；未推进或记录不存在时可为 {@code null}
 * @param ageSeconds  距最后一次写入的秒数（按注入时钟现算）；无法计算时为 {@code -1}
 * @param eventRows   该记录的事件行数（含登记行）；记录不存在时为 {@code 0}
 * @param note        判定说明（人话，禁含正文与摘要文本）
 */
public record RecoveryPlan(String recordId,
                           RecoveryDisposition disposition,
                           long version,
                           WorkflowStatus status,
                           WorkflowNode currentStep,
                           long ageSeconds,
                           long eventRows,
                           String note) {

    /** 未知／不适用值（年龄与版本用 {@code -1} 表达「不适用」，禁拿 0 冒充——0 是合法版本号）。 */
    public static final long NOT_APPLICABLE = -1L;

    public RecoveryPlan {
        if (recordId == null || recordId.isBlank()) {
            throw new IllegalArgumentException("recordId 不可为空（恢复计划必须能指回一条记录）");
        }
        if (disposition == null) {
            throw new IllegalArgumentException("disposition 不可为空（无处置等于未判定）");
        }
        note = note == null ? disposition.actionNote() : note;
    }

    /** 记录不存在时的结果（不虚构版本与链态）。 */
    public static RecoveryPlan absent(String recordId, String note) {
        return new RecoveryPlan(recordId, RecoveryDisposition.ABSENT, NOT_APPLICABLE, null, null,
                NOT_APPLICABLE, 0L, note);
    }

    /** 由行构造（年龄与事件行数由调用方给出，本件不自取时钟）。 */
    public static RecoveryPlan of(ExecutionRow row, RecoveryDisposition disposition, long ageSeconds,
                                  long eventRows, String note) {
        if (row == null) {
            throw new IllegalArgumentException("row 不可为空（缺行请走 absent()）");
        }
        return new RecoveryPlan(row.recordId(), disposition, row.version(), row.status(), row.currentStep(),
                ageSeconds, eventRows, note);
    }

    /** 是否允许由恢复流程继续推进（唯一动作开关）。 */
    public boolean resumable() {
        return disposition.resumable();
    }

    /** 是否需要人工或告警关注。 */
    public boolean needsAttention() {
        return disposition.needsAttention();
    }

    /** 留痕是否自证完整（事件行数够不够重建到当前版本）。 */
    public boolean historyComplete() {
        if (version == NOT_APPLICABLE) {
            return false;
        }
        return eventRows >= version + 1L;
    }

    /** 单行输出形式（演示与证据表用；定宽列，禁含摘要文本）。 */
    public String line() {
        return String.format("%-28s %-24s v%-3s %-22s %-16s age=%-6s ev=%-4s %s",
                recordId,
                disposition.name(),
                version == NOT_APPLICABLE ? "-" : Long.toString(version),
                status == null ? "-" : status.name(),
                currentStep == null ? "-" : currentStep.name(),
                ageSeconds == NOT_APPLICABLE ? "-" : Long.toString(ageSeconds),
                Long.toString(eventRows),
                note);
    }

    /** 表头（与 {@link #line()} 列序一致，证据件用同一串避免列错位）。 */
    public static String header() {
        return String.format("%-28s %-24s %-4s %-22s %-16s %-10s %-5s %s",
                "record_id", "disposition", "ver", "status", "step", "age", "events", "note");
    }
}
