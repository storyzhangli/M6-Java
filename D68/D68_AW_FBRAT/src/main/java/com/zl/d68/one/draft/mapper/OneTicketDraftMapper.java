package com.zl.d68.one.draft.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zl.d68.one.draft.po.OneTicketDraftPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 工单草稿 Mapper（本代唯一业务写面，作用域限 {@code one_ticket_draft} 单表）。
 *
 * <p>全仓零业务写红线（既有硬契约，编号不在本代作用域内引用）经 <b> 任务书 A-10 授权</b>
 * 在本表内例外，
 * 例外范围仅此表、仅此一处；{@code INSERT INTO maintenance_ticket} 全仓须恒 0 命中（H26）。</p>
 */
@Mapper
public interface OneTicketDraftMapper extends BaseMapper<OneTicketDraftPO> {

    /**
     * 按幂等键回读（<b>H28</b> 并发败方回查路径）。
     *
     * <p>刻意用原生 {@code @Select} 而非 {@code QueryWrapper}：回查发生在
     * {@code DuplicateKeyException} 之后，须是最短、最确定的一条语句，
     * 不依赖任何条件拼接分支。</p>
     */
    @Select("SELECT * FROM one_ticket_draft WHERE draft_key = #{draftKey} LIMIT 1")
    OneTicketDraftPO selectByKey(@Param("draftKey") String draftKey);

    /** 台账行数（并发测试终态断言：N 路并发后恒 1）。 */
    @Select("SELECT COUNT(*) FROM one_ticket_draft WHERE draft_key = #{draftKey}")
    long countByKey(@Param("draftKey") String draftKey);

    /**
     * 按业务标识回读（本代裁决面前置读与冲突回查共用）。
     *
     * <p>与 {@link #selectByKey} 同为原生 {@code @Select}：裁决链路需要在写入失败后
     * 立刻拿到行的当前态以区分「不存在 / 已裁决 / 源态非法」三种情形，
     * 这条语句必须最短最确定，禁走条件拼接分支。</p>
     */
    @Select("SELECT * FROM one_ticket_draft WHERE draft_id = #{draftId} LIMIT 1")
    OneTicketDraftPO selectByDraftId(@Param("draftId") String draftId);

    /**
     * 状态流转的唯一写路径——CAS（H33：禁「先查后改」，本方法即改）。
     *
     * <p>谓词形状是本契约的机器锁：{@code WHERE} 内必须同时含
     * ① {@code draft_status = #{fromStatus}}（源态谓词，并发排他全靠它）
     * ② {@code draft_id = #{draftId}}（行定位谓词）。缺任一即违例。</p>
     *
     * <p><b>为什么不写成「先 SELECT 判状态再 UPDATE」</b>：两条语句之间存在窗口，
     * 并发下两路都可能读到「待裁决」然后都写成功，终态被双写，
     * 需求②「重复审批」直接失真。CAS 把判定与写入压进同一条语句，
     * 由行锁保证「N 路并发恰一胜」；影响行数 0 即表示本次未取得流转权，
     * 调用方须回查现状以区分三种失败情形（禁一律折算成同一响应码）。</p>
     *
     * <p>{@code updated_at} 不在 SET 列表内：该列由 DDL 的 {@code ON UPDATE CURRENT_TIMESTAMP(3)}
     * 由数据库维护，应用侧再写一次会造成双源漂移（前代已定「两列语义分离禁互替」）。</p>
     *
     * @return 影响行数：1=本次取得流转权，0=未取得（并发败方或源态不符）
     */
    @Update("UPDATE one_ticket_draft SET draft_status = #{toStatus} "
            + "WHERE draft_id = #{draftId} AND draft_status = #{fromStatus}")
    int compareAndSetStatus(@Param("draftId") String draftId,
                            @Param("fromStatus") String fromStatus,
                            @Param("toStatus") String toStatus);
}