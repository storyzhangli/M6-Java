package com.zl.d72.execution.db;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zl.d72.execution.db.OneWorkflowExecutionPO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * {@code one_workflow_execution} 的映射接口（本代 新增，沿用前代 {@code OneTicketDraftMapper}
 * 的「原生注解 SQL＋CAS 谓词写在 WHERE」范式）。
 *
 * <p><b>本文件里唯一需要逐字审的是 {@link #casUpdate} 的 WHERE</b>：
 * 三个条件 {@code record_id + version + row_digest} 缺一不可——</p>
 * <ul>
 *   <li>少了 {@code record_id}：可能改到别人的行；</li>
 *   <li>少了 {@code version}：并发下后写覆盖先写，乐观锁失效；</li>
 *   <li>少了 {@code row_digest}：退化成「版本对得上就写」，
 *       而接口第 1 条要求的是<b>整值</b>为条件（同版本被并发改写内容时也必须拒收）。
 *       这一位就是 {@code RowDigester} 存在的全部理由。</li>
 * </ul>
 *
 * <p>另注：{@code updated_at} 刻意<b>不在</b> SET 列表里，由 DDL 的 {@code ON UPDATE CURRENT_TIMESTAMP}
 * 维护（与前代表同口径：把「应用算出的时刻」和「库记的改动时刻」分列，
 * 前者进 {@code epoch_second} 参与判定，后者只作运维参考）。</p>
 */
@Mapper
public interface OneWorkflowExecutionMapper extends BaseMapper<OneWorkflowExecutionPO> {

    /** 插入记录行（列显式列举，禁 {@code SELECT *} 式隐式映射：加列时必须在这里显式出现）。 */
    @Insert("INSERT INTO one_workflow_execution ("
            + "record_id, run_id, status, current_step, last_outcome, session_id, ticket_draft_id, "
            + "version, last_event_id, last_event_seq, "
            + "error_kind, error_digest, error_raw_code_points, error_raw_chars, error_redacted, error_fingerprint, "
            + "epoch_second, row_digest) VALUES ("
            + "#{po.recordId}, #{po.runId}, #{po.status}, #{po.currentStep}, #{po.lastOutcome}, "
            + "#{po.sessionId}, #{po.ticketDraftId}, "
            + "#{po.version}, #{po.lastEventId}, #{po.lastEventSeq}, "
            + "#{po.errorKind}, #{po.errorDigest}, #{po.errorRawCodePoints}, #{po.errorRawChars}, "
            + "#{po.errorRedacted}, #{po.errorFingerprint}, "
            + "#{po.epochSecond}, #{po.rowDigest})")
    int insertRow(@Param("po") OneWorkflowExecutionPO po);

    /** 按记录标识取行（业务唯一键，命中最多一行）。 */
    @Select("SELECT * FROM one_workflow_execution WHERE record_id = #{recordId} LIMIT 1")
    OneWorkflowExecutionPO selectByRecordId(@Param("recordId") String recordId);

    /**
     * 整值条件更新（唯一允许的换行方式；禁先查后改的两步写法）。
     *
     * @param next     新行内容
     * @param recordId 记录标识
     * @param expectedVersion 基准版本
     * @param expectedDigest  基准行指纹
     * @return 受影响行数（1＝生效，0＝并发抢先或整值不符）
     */
    @Update("UPDATE one_workflow_execution SET "
            + "run_id = #{po.runId}, status = #{po.status}, current_step = #{po.currentStep}, "
            + "last_outcome = #{po.lastOutcome}, session_id = #{po.sessionId}, "
            + "ticket_draft_id = #{po.ticketDraftId}, version = #{po.version}, "
            + "last_event_id = #{po.lastEventId}, last_event_seq = #{po.lastEventSeq}, "
            + "error_kind = #{po.errorKind}, error_digest = #{po.errorDigest}, "
            + "error_raw_code_points = #{po.errorRawCodePoints}, error_raw_chars = #{po.errorRawChars}, "
            + "error_redacted = #{po.errorRedacted}, error_fingerprint = #{po.errorFingerprint}, "
            + "epoch_second = #{po.epochSecond}, row_digest = #{po.rowDigest} "
            + "WHERE record_id = #{recordId} AND version = #{expectedVersion} AND row_digest = #{expectedDigest}")
    int casUpdate(@Param("po") OneWorkflowExecutionPO next,
                  @Param("recordId") String recordId,
                  @Param("expectedVersion") long expectedVersion,
                  @Param("expectedDigest") String expectedDigest);

    /**
     * 未完成记录（恢复扫描入口）。
     *
     * <p>这里<b>点名</b>三个非终态值而不是 {@code NOT IN (六个终态)}：清单更短、能用上索引、
     * 且新增终态时不会静默把已终态记录当成未完成。该清单与前代
     * {@code WorkflowStatus#isTerminal()} 的一致性由 {@code ExecutionSqlShapeGuardTest} 锁定，
     * 词表一旦改动而此处未改，守卫即红。</p>
     */
    @Select("SELECT * FROM one_workflow_execution "
            + "WHERE status IN ('CREATED', 'IN_PROGRESS', 'AWAITING_APPROVAL') "
            + "ORDER BY record_id ASC LIMIT #{limit}")
    List<OneWorkflowExecutionPO> selectUnfinished(@Param("limit") int limit);

    /** 记录行总数（收尾核对与观测）。 */
    @Select("SELECT COUNT(*) FROM one_workflow_execution")
    long countAll();

    /** 按状态计数（恢复演示打印现场分布）。 */
    @Select("SELECT status FROM one_workflow_execution ORDER BY record_id ASC")
    List<String> selectAllStatuses();
}
