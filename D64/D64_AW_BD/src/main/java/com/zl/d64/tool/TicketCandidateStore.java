package com.zl.d64.tool;

import com.zl.d64.device.dto.FaultTicketCandidate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;

/**
 * 会话工单候选投影存储（P2；D45 catalog T3 条目「FaultTicketCandidate 仅对话内 DTO、
 * 不落库」语义的运行面承载）。
 *
 * <p><b>裁决留痕</b>（任务书 D4/H7）：工单无真实台账（MySQL 实扫 ticket/workorder/spare 表=0，
 * 禁 order_info 冒充），T3 数据源=当前会话已生成候选的<b>内存投影</b>——与 D4
 * 「会话内寻址、跨会话不承诺稳定」完全一致：进程重启即投影消失，属既定语义而非缺陷。
 * 本类零持久层、零 MySQL/PG 触点，H1 禁写库红线由构造保证（无任何 Mapper/DataSource 依赖）。</p>
 *
 * <p>容量守卫：每会话保留最近 {@value #MAX_ENTRIES_PER_SESSION} 条（超限丢最旧），
 * 会话数上限 {@value #MAX_SESSIONS}（LRU 淘汰），防无界内存增长。</p>
 */
@Component
public class TicketCandidateStore {

    /** 单会话保留上限：设备客服会话合理轮数远小于该值，超限丢最旧（投影语义=近期候选集）。 */
    static final int MAX_ENTRIES_PER_SESSION = 50;

    /** 会话数上限（LRU）。 */
    static final int MAX_SESSIONS = 200;

    /** 投影条目：候选 + 澄清置信度（D5 双源之二）+ 生成时刻（D45 timeFrom/timeTo 过滤参数的
     * 参考位——候选态不谓词化，实际过滤仅 faultCode，见 listView note）。 */
    public record Entry(FaultTicketCandidate candidate, String confidenceLevel, Instant createdAt) {
    }

    /** accessOrder=true → 迭代序即 LRU 序，removeEldest 守容量。 */
    private final Map<String, Deque<Entry>> bySession =
            new LinkedHashMap<>(16, 0.75f, true);

    /**
     * 记录一轮候选投影（DeviceChatService 每轮候选构建后调用；非候选轮禁调用）。
     */
    public synchronized void record(String sessionId, FaultTicketCandidate candidate,
                                    String confidenceLevel) {
        if (sessionId == null || sessionId.isBlank() || candidate == null) {
            return; // 防御：无会话/无候选轮不留条目（EMPTY 语义由执行体如实回断，禁伪条目）
        }
        Deque<Entry> entries = bySession.computeIfAbsent(sessionId, k -> new ArrayDeque<>());
        entries.addLast(new Entry(candidate, confidenceLevel, Instant.now()));
        while (entries.size() > MAX_ENTRIES_PER_SESSION) {
            entries.pollFirst();
        }
        while (bySession.size() > MAX_SESSIONS) {
            String eldest = bySession.keySet().iterator().next();
            bySession.remove(eldest);
        }
    }

    /**
     * 只读快照（旧→新）。未知会话=空列表（EMPTY 语义源之一，非异常）。
     */
    public synchronized List<Entry> entriesOf(String sessionId) {
        Deque<Entry> entries = sessionId == null ? null : bySession.get(sessionId);
        return entries == null ? List.of() : new ArrayList<>(entries);
    }
}
