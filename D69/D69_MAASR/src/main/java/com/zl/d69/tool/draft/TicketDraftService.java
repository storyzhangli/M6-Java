package com.zl.d69.tool.draft;

import com.zl.d69.tool.draft.IdempotencyKeyFactory;
import com.zl.d69.tool.draft.TicketDraftRecord;
import com.zl.d69.tool.draft.TicketDraftStatus;
import com.zl.d69.tool.draft.TicketDraftStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 工单草稿服务（ T6 业务面；<b>H23</b> 草稿面与正式面物理分离的唯一落点）。
 *
 * <p><b>三层短路顺序固定，禁跳层</b>（ 任务书 §8.1）：</p>
 * <ol>
 *   <li><b>L1 显式幂等键</b>：调用方传入 {@code requestKey} 时原样作 {@code draft_key}，
 *       跨窗口也去重——这是把幂等责任交还调用方的逃生阀（适用于上游自带重试语义的场景）。</li>
 *   <li><b>L2 派生业务键</b>（缺省路径）：{@link IdempotencyKeyFactory#deriveDraftKey}
 *       三段键（<b>H24</b>）。</li>
 *   <li><b>L3 会话投影兜底</b>：仅用于补全 {@code symptomSummary}/{@code faultCode} 的
 *       <b>内容</b>，<b>不参与去重裁决</b>——会话身份在服务端是易失的（刷新即变），
 *       拿它当去重锚会造成「同一用户重复建单」，与需求 R2 直接冲突。</li>
 * </ol>
 *
 * <p><b>为什么不是纯业务键或纯显式键</b>：纯业务键在窗口边界必然产生两行（已由
 * KP23 定性为既定语义）；纯显式键要求模型稳定供键，而 LLM 在重试链路里无法保证
 * 复用同一字符串，幂等率取决于模型表现而非服务端约束——工程上不可接受。</p>
 *
 * <p><b>H26</b>：本服务全链只产出 {@link TicketDraftStatus#PENDING_APPROVAL}，
 * 零引用正式建单端口，零正式工单台账插入（H23/H26；本行刻意不写被禁语句字面串，
 * 以免文本型守卫在注释上假阳性）。
 */
@Service
public class TicketDraftService {

    /** 键来源：L2 派生业务键。 */
    public static final String KEY_SOURCE_DERIVED = "DERIVED";
    /** 键来源：L1 调用方自持显式键。 */
    public static final String KEY_SOURCE_EXPLICIT = "EXPLICIT";

    private final TicketDraftStore store;

    /**
     * 去重窗口秒数——<b>H25 全仓唯一读取点</b>。
     * 默认值只写在 {@code application.yml}（{@code app.ticket.draft.window-seconds}），
     * 本类不留该默认数字的第二份字面量副本——连注释也不写数字本身，
     * 否则 H25 的全 main 树正则计数会在注释上假阳性（U5 锁这条纪律）。
     */
    private final long windowSeconds;

    public TicketDraftService(TicketDraftStore store,
                              @Value("${app.ticket.draft.window-seconds}") long windowSeconds) {
        if (windowSeconds <= 0L) {
            throw new IllegalArgumentException("app.ticket.draft.window-seconds 须为正，实取=" + windowSeconds);
        }
        this.store = store;
        this.windowSeconds = windowSeconds;
    }

    /** 注入值回读位（单测据此证「窗口参数确实来自配置而非硬编码」）。 */
    public long windowSeconds() {
        return windowSeconds;
    }

    /**
     * 创建或命中工单草稿（幂等）。
     *
     * @param userId         服务端注入的去重主体；空值显式拒绝（禁匿名建单）
     * @param rawFaultCode   模型给出的故障码（可空，走 NA 折叠）
     * @param requestKey     调用方自持幂等键（可空；非空即走 L1 覆盖）
     * @param epochSecond    当前 Unix 秒（由调用方传入，使窗口边界可测）
     */
    public TicketDraftRecord createOrHit(String userId,
                                         String rawFaultCode,
                                         String deviceModel,
                                         String symptomSummary,
                                         String ticketCategory,
                                         String requestKey,
                                         long epochSecond) {
        String uid = IdempotencyKeyFactory.requireUserId(userId);

        // L3 的补全动作发生在调用方（TicketDraftTool），本层只接收补全后的值：
        // 两步在源码上分离，单测可独立证明「同一 (userId, faultCode, window) 无论
        // 内容如何补全，派生键恒等」——即补内容不等于换去重维度。
        String faultCodeIn = blankToNull(rawFaultCode);
        String summary = blankToNull(symptomSummary);
        // 故障码缺位在此显式折叠为 NA（而非留 null）：MySQL 唯一索引对 NULL 多值放行，
        // 留 null 会让 uk_draft_key 对「无故障码」草稿失去互斥力（H24 前提，DDL 头注释同述）。
        if (faultCodeIn == null) {
            faultCodeIn = IdempotencyKeyFactory.FAULT_CODE_UNK;
        }

        // L1 > L2 短路：显式键存在即覆盖派生键
        String draftKey;
        String keySource;
        if (requestKey != null && !requestKey.isBlank()) {
            draftKey = IdempotencyKeyFactory.requireExplicitKey(requestKey.trim());
            keySource = KEY_SOURCE_EXPLICIT;
        } else {
            draftKey = IdempotencyKeyFactory.deriveDraftKey(uid, faultCodeIn, epochSecond, windowSeconds);
            keySource = KEY_SOURCE_DERIVED;
        }

        TicketDraftRecord proposal = new TicketDraftRecord(
                newDraftId(),
                draftKey,
                uid,
                IdempotencyKeyFactory.normalizeFaultCode(faultCodeIn),
                IdempotencyKeyFactory.windowBucket(epochSecond, windowSeconds),
                blankToNull(deviceModel),
                summary,
                blankToNull(ticketCategory),
                TicketDraftStatus.PENDING_APPROVAL,
                Instant.ofEpochSecond(epochSecond),
                false,
                keySource);

        Objects.requireNonNull(proposal.draftId(), "draftId");
        return store.putIfAbsent(proposal);
    }

    /** 回读既有草稿（审计/测试取证位）。 */
    public TicketDraftRecord findByKey(String draftKey) {
        return store.findByKey(draftKey).orElse(null);
    }

    /** 台账行数（并发测试终态断言位）。 */
    public long rowCount() {
        return store.countAll();
    }

    public String storeLayer() {
        return store.layerName();
    }

    /**
     * 草稿业务标识：服务端生成，模型不可供（防外部指定 ID 顶替既有草稿）。
     *
     * <p><b>生成方式裁决（ 任务书 §11.3 开放问题 3）</b>：采 <b>UUID v4 随机</b>
     * 而非仓内既有 v5 稳定 ID 手法。理由是幂等锚已经由 {@code draft_key} 承担——
     * {@code draft_id} 只是行的外部标识，若也用确定性 ID，则「同键同 id」变成双重约束，
     * 一旦未来改键构成就会连带改写历史 id；且 v5 需新定义命名空间 UUID，属新增契约
     * （L1 硬熔断面）。故 v4 + {@code TD-} 前缀，定长可控、无新契约。</p>
     */
    private static String newDraftId() {
        return "TD-" + UUID.randomUUID().toString().replace("-", "");
    }

    private static String blankToNull(String v) {
        return (v == null || v.isBlank()) ? null : v.trim();
    }
}