package com.zl.d71.statemachine;

import com.zl.d71.statemachine.ExecutionRecord;

import java.util.List;
import java.util.Optional;

/**
 * 状态记录的<b>存储端口</b>（引擎只依赖本接口，不认识任何具体表或 Map）。
 *
 * <p>之所以留一个端口而不是让引擎直接持有容器：本代<b>不落库</b>——建表属 DDL，需逐项授权
 * （见任务书待裁 E-2）。把读写面抽象出来，下代若要接 {@code one_workflow_run}，
 * 只需新增一个实现，引擎与测试不动，也不会出现「先写死内存、日后到处改调用点」的返工。</p>
 *
 * <p><b>并发语义约定</b>（实现必须满足，由 {@code ConcurrentUpdateCasTest} 对内存实现逐条验）：</p>
 * <ol>
 *   <li>{@link #compareAndSwap} 以 {@code expected} 的<b>整值</b>为条件，不只看版本字段；
 *       版本相等但内容被并发改写时也必须拒收，否则「乐观锁」退化成「先到先得」。</li>
 *   <li>同一 {@code (expected, next)} 对并发重复提交，至多一次成功。</li>
 *   <li>去重集合的写入与记录写入必须在同一原子步骤内完成（见 {@code newEventId} 参数），
 *       否则同事件并发会留下「记录写了两遍但事件只记一次」或反之的错位。</li>
 * </ol>
 */
public interface StateMachineStore {

    /**
     * 读取当前记录。
     *
     * @param recordId 记录标识
     * @return 记录；不存在时为 {@link Optional#empty()}（<b>空不等于失败</b>）
     */
    Optional<ExecutionRecord> find(String recordId);

    /**
     * 登记新记录（仅当标识不存在时成功）。
     *
     * @param initial 初始记录，版本必须为 0
     * @return {@code true}＝登记成功；{@code false}＝已存在（重复登记，交由调用方按幂等处理）
     */
    boolean register(ExecutionRecord initial);

    /**
     * 条件写：仅当当前记录等于 {@code expected} 时写入 {@code next}，并原子登记事件标识。
     *
     * @param expected   读到的原记录（作为比较基准）
     * @param next       推进后的新记录（版本＝{@code expected.version() + 1}）
     * @param newEventId 本次生效的事件标识，可为 {@code null}（表示不登记去重位）
     * @return {@code true}＝写入成功；{@code false}＝并发抢先（版本冲突）
     */
    boolean compareAndSwap(ExecutionRecord expected, ExecutionRecord next, String newEventId);

    /**
     * 该记录是否已应用过此事件（重复事件判定的读侧）。
     *
     * <p>去重窗口有界（见实现），超出窗口后同标识不再被识别为重复——这是<b>内存换正确性</b>
     * 的取舍：窗口外的重放属陈旧消息，本就应由序号单调位拦下（见 {@link ExecutionRecord#lastEventSeq()}）。</p>
     */
    boolean isEventApplied(String recordId, String eventId);

    /**
     * 该记录的推进留痕（每次生效写入追加一条，重复与拒绝一律不追加）。
     *
     * <p>形态是「历次版本快照」而非事件原文列表：快照本身不含正文字段（见
     * {@link ExecutionRecord} 类型面守卫），因此留痕可直接进日志与排障界面。
     * 窗口有界，超窗淘汰最旧一条。</p>
     *
     * @return 按版本升序的快照；记录不存在时为空列表
     */
    List<ExecutionRecord> history(String recordId);

    /** 当前记录条数（观测与测试收尾核对用）。 */
    int size();
}
