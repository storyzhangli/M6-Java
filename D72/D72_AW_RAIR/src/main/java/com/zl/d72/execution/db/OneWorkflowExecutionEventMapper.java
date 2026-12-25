package com.zl.d72.execution.db;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zl.d72.execution.db.OneWorkflowExecutionEventPO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code one_workflow_execution_event} 的映射接口（本代 新增）。
 *
 * <p>本接口<b>只有插入与读取，没有任何 UPDATE／DELETE</b>：事件行是既成事实，
 * 改一条事件行等于改写历史。留痕上限（超限不再写）由存储层决定，
 * 而不是靠删旧行腾地方——删旧行会让「留痕不完整」从可检出的算术关系
 * （事件行数 &lt; 版本数＋1）变成不可检出的静默丢失。</p>
 *
 * <p>去重依赖库内 {@code uk(record_id, event_id)}：{@link #insertEvent} 撞键时由 Spring
 * 翻译为 {@code DuplicateKeyException}，网关据此回查并判为重复，禁把它抛成业务异常。</p>
 */
@Mapper
public interface OneWorkflowExecutionEventMapper extends BaseMapper<OneWorkflowExecutionEventPO> {

    /** 插入事件行（列显式列举）。 */
    @Insert("INSERT INTO one_workflow_execution_event ("
            + "record_id, event_id, event_seq, version, to_status, to_step, to_outcome, "
            + "session_id, ticket_draft_id, "
            + "error_kind, error_digest, error_raw_code_points, error_raw_chars, error_redacted, error_fingerprint, "
            + "epoch_second) VALUES ("
            + "#{po.recordId}, #{po.eventId}, #{po.eventSeq}, #{po.version}, #{po.toStatus}, "
            + "#{po.toStep}, #{po.toOutcome}, #{po.sessionId}, #{po.ticketDraftId}, "
            + "#{po.errorKind}, #{po.errorDigest}, #{po.errorRawCodePoints}, #{po.errorRawChars}, "
            + "#{po.errorRedacted}, #{po.errorFingerprint}, #{po.epochSecond})")
    int insertEvent(@Param("po") OneWorkflowExecutionEventPO po);

    /** 按标识取事件行（去重读法，命中最多一行）。 */
    @Select("SELECT * FROM one_workflow_execution_event "
            + "WHERE record_id = #{recordId} AND event_id = #{eventId} LIMIT 1")
    OneWorkflowExecutionEventPO selectEvent(@Param("recordId") String recordId,
                                            @Param("eventId") String eventId);

    /**
     * 取该记录最新的若干事件行（按版本<b>降序</b>返回，网关内翻正）。
     *
     * <p>降序加 LIMIT 而不是升序取全部：留痕可能有上限，恢复与排障关心的是<b>最近</b>几步；
     * 升序取前 N 条在长链上会永远只返回开头，等于看不到现场。</p>
     */
    @Select("SELECT * FROM one_workflow_execution_event "
            + "WHERE record_id = #{recordId} ORDER BY version DESC LIMIT #{limit}")
    List<OneWorkflowExecutionEventPO> selectLatestEvents(@Param("recordId") String recordId,
                                                         @Param("limit") int limit);

    /** 事件行数（含登记行；留痕完整性判定的分母）。 */
    @Select("SELECT COUNT(*) FROM one_workflow_execution_event WHERE record_id = #{recordId}")
    long countByRecordId(@Param("recordId") String recordId);
}
