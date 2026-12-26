package com.zl.d73.one.draft.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.zl.d73.one.draft.po.OneTicketApprovalAuditPO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 审批审计 Mapper（作用域限 {@code one_ticket_approval_audit} 单表）。
 *
 * <p><b>本接口刻意不继承 {@code BaseMapper}。</b>这是一次由运行时取证逼出来的收敛，
 * 不是风格选择：继承 {@code BaseMapper} 时，即使本接口一个写方法都不声明，
 * MyBatis-Plus 仍会在容器启动期向语句表注入全套增删改
 * （{@code deleteById}/{@code delete}/{@code deleteByMap}/{@code deleteBatchIds}/
 * {@code updateById}/{@code update}…）。容器装配切片实测到
 * {@code OneTicketApprovalAuditMapper.deleteById} 确实注册在册。</p>
 *
 * <p>后果是「审计只追加」这条不变量只存在于<b>约定</b>层，不存在于<b>能力</b>层——
 * 任何一处误用 {@code updateById} 就能原地改写权责凭证，且不会被编译期或守卫拦住。
 * 本仓上一代已出现过「守卫绿但运行时是另一回事」的事故，故此处按构造收紧：
 * 只声明 {@code insert} 与只读聚合，改删能力<b>根本不存在</b>，
 * 无需要求后来者「记得别调它」。</p>
 *
 * <p>{@code id} 与 {@code created_at} 不列入插入列：前者由库侧自增，
 * 后者由 {@code DEFAULT CURRENT_TIMESTAMP(3)} 供值（且该列禁 {@code ON UPDATE}）。
 * 这也使「留痕时刻」由服务端时钟决定，不接受应用侧传值。</p>
 *
 * <p>
 *
 * 两者不可互相替代——只测前者曾让本缺陷穿过整套测试。</p>
 */
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface OneTicketApprovalAuditMapper {

    /**
     * 追加一条留痕。本接口内唯一的写方法，且语义只能是追加。
     *
     * <p>{@code created_at} 交由列默认值供值，故不出现在列清单中。</p>
     */
    @Insert("INSERT INTO one_ticket_approval_audit (audit_id, draft_id, draft_key, action,"
            + " from_status, to_status, result, reason_code, actor_user_id, actor_role,"
            + " tenant_id, request_id)"
            + " VALUES (#{auditId}, #{draftId}, #{draftKey}, #{action},"
            + " #{fromStatus}, #{toStatus}, #{result}, #{reasonCode}, #{actorUserId}, #{actorRole},"
            + " #{tenantId}, #{requestId})")
    int insert(OneTicketApprovalAuditPO record);

    /** 按草稿锚取全部留痕（含被拒记录，按时间升序，供审计样例与回溯）。 */
    @Select("SELECT * FROM one_ticket_approval_audit WHERE draft_id = #{draftId} ORDER BY id ASC")
    List<OneTicketApprovalAuditPO> listByDraftId(@Param("draftId") String draftId);

    /** 某草稿某动作的留痕行数（重复审批测试断言「第二次也必须留痕」）。 */
    @Select("SELECT COUNT(*) FROM one_ticket_approval_audit WHERE draft_id = #{draftId} AND action = #{action}")
    long countByDraftAndAction(@Param("draftId") String draftId, @Param("action") String action);

    /** 某裁决结果的留痕行数（H35 正例/负例分别对账）。 */
    @Select("SELECT COUNT(*) FROM one_ticket_approval_audit WHERE draft_id = #{draftId} AND result = #{result}")
    long countByDraftAndResult(@Param("draftId") String draftId, @Param("result") String result);

    /** 某审批人的留痕行数（走 {@code idx_actor_created}，验证审计可归责到人）。 */
    @Select("SELECT COUNT(*) FROM one_ticket_approval_audit WHERE actor_user_id = #{actorUserId}")
    long countByActor(@Param("actorUserId") String actorUserId);

    /** 全表行数（对账用：断言「业务成功但审计 0 行」的静默路径不存在）。 */
    @Select("SELECT COUNT(*) FROM one_ticket_approval_audit")
    long countAllRows();

    /** 某草稿某原因码的被拒留痕行数（越权与冲突分型对账）。 */
    @Select("SELECT COUNT(*) FROM one_ticket_approval_audit"
            + " WHERE draft_id = #{draftId} AND result = 'DENIED' AND reason_code = #{reasonCode}")
    long countDeniedByReason(@Param("draftId") String draftId, @Param("reasonCode") String reasonCode);
}
