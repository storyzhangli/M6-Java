package com.zl.d73.execution;

import com.zl.d73.execution.ExecutionEventRow;
import com.zl.d73.execution.ExecutionRow;

import java.util.List;

/**
 * 执行记录行的<b>存储网关端口</b>（本代 新增：把「怎么存」从状态机存储实现里再切一刀）。
 *
 * <p><b>为什么要多这一层</b>：{@code StateMachineStore} 是引擎侧端口，它的语义是
 * 「记录＋事件＋留痕」这套<b>编排规则</b>；如果直接在它上面写 SQL，
 * 判重规则、留痕重建、行指纹校验就会和 JDBC 细节缠在一起，测试只能靠真库跑。
 * 本端口只回答四个物理问题：<b>取一行、插一行（带一条登记事件）、按整值 CAS 换一行、按标识找事件</b>，
 * 加三个读侧统计。于是：</p>
 * <ul>
 *   <li>{@code DurableStateMachineStore}（唯一实现方，持有本端口）承载全部编排语义，可用内存/文件通道测；</li>
 *   <li>{@code MybatisExecutionRowGateway}（真库）与 {@code FileExecutionRowGateway}（单文件 JSONL）
 *       是同一端口的两个适配器，可互换、可对账，恢复演示用文件通道即可跑通「跨进程」；</li>
 *   <li>需求「不默认引入队列」在本层落地：本端口<b>没有任何异步方法</b>，
 *       一次调用要么已生效要么未生效，调用方无需轮询，也不存在「提交后进程崩了算谁的」这类中间态。</li>
 * </ul>
 *
 * <p><b>实现必须满足的三条语义</b>（{@code DurableStoreContractMatrixTest} 对两个适配器逐条验）：</p>
 * <ol>
 *   <li><b>记录行与事件行同原子</b>——{@link #insertRow} 与 {@link #applyCas} 内部若产生两行写入，
 *       要么都成功要么都不发生（真库靠同事务；文件通道靠「事件行先写、记录行后写」的顺序把坏情况
 *       收敛成可安全重放，见 {@code FileExecutionRowGateway} 类注）。</li>
 *   <li><b>{@link #applyCas} 的谓词是整值</b>——须以 {@code expected.recordId + version + rowDigest}
 *       三者为条件，禁先查后改（两步之间行可被改写，等于没锁）。</li>
 *   <li><b>读侧不猜</b>——不存在返回 {@code null}／空集合，禁止用「空」冒充「失败」；
 *       物理不可用（无表、连接断、文件损坏）一律抛 {@link ExecutionRowUnavailableException}，
 *       由上层区分「这条记录没有」与「我查不了」。</li>
 * </ol>
 */
public interface ExecutionRowGateway {

    /**
     * 取记录行。
     *
     * @param recordId 记录标识
     * @return 行；不存在时 {@code null}（空不等于失败）
     * @throws ExecutionRowUnavailableException 存储面不可用
     */
    ExecutionRow findRow(String recordId);

    /**
     * 登记记录行与它的登记事件行。
     *
     * <p>{@code uk(record_id)} 与 {@code uk(record_id, event_id)} 是重复登记的唯一裁决点：
     * 冲突时必须回查胜出者的行并据其内容返回结果，禁把主键冲突抛成异常给调用方
     * （前代 {@code MybatisTicketDraftStore} 已确立该范式：先写、撞键、回查）。</p>
     *
     * @param initial       版本 0 的记录行
     * @param registerEvent 对应的登记事件行（{@code seq=0}）
     * @return {@code true}＝登记成功；{@code false}＝已存在
     */
    boolean insertRow(ExecutionRow initial, ExecutionEventRow registerEvent);

    /**
     * 整值条件写：换行，并（当事件非空时）追加一条生效事件行。
     *
     * @param expected 比较基准行（读到的原行，含其 {@code rowDigest}）
     * @param next     新行（版本须为 {@code expected.version()+1}）
     * @param event    本次生效的事件行；{@code null}＝只换行不记事件（引擎实际不走该分支）
     * @return {@code true}＝生效；{@code false}＝并发抢先或留痕超限被拒
     */
    boolean applyCas(ExecutionRow expected, ExecutionRow next, ExecutionEventRow event);

    /**
     * 按标识取生效事件行（重复事件判定的唯一读法）。
     *
     * @return 事件行；不存在时 {@code null}
     */
    ExecutionEventRow findEvent(String recordId, String eventId);

    /**
     * 该记录的事件行列表，按版本升序（留痕重建用）。
     *
     * @param limit 最多返回条数；{@code <= 0} 实现侧按默认上限处置
     */
    List<ExecutionEventRow> listEvents(String recordId, int limit);

    /** 该记录的事件行数（含登记行；留痕完整性判定的分母）。 */
    int countEvents(String recordId);

    /**
     * 未完成（非终态）记录行，按 {@code record_id} 升序。
     *
     * <p>恢复扫描入口。排序键刻意用标识而非时间列：本代不假设库维护 {@code updated_at} 的精度，
     * 也不把「最近改动」当「最该先恢复」，稳定序让两次扫描结果可逐行对账。</p>
     *
     * @param limit 最多返回条数
     */
    List<ExecutionRow> findUnfinishedRows(int limit);

    /** 记录行总数（收尾核对与观测用）。 */
    int countRows();

    /** 通道名（日志与证据表用，取值如 {@code REAL_DB}／{@code FILE_JOURNAL}）。 */
    String layerName();
}
