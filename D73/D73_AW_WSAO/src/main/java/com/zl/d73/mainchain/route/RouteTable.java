package com.zl.d73.mainchain.route;

import com.zl.d73.device.model.ConfidenceLevel;
import com.zl.d73.mainchain.route.BranchLexicon;
import com.zl.d73.mainchain.route.BusinessBranch;
import com.zl.d73.mainchain.route.RouteFacts;
import com.zl.d73.mainchain.route.RouteTarget;

import java.util.ArrayList;
import java.util.List;

/**
 * 路由表（当日交付物之一，<b>声明式单点定义</b>）。
 *
 * <p>本类是三样东西的唯一出处：① 每个分支的最低把握度门槛；② 澄清追问文本；③ 判定序与路由图。
 * {@code BranchRouter} 只读本表，不内联任何阈值或问句；演示件、契约件与技术文档同样从本表导出
 * （{@link #tableExport()}／{@link #routeDiagram()}），因此「文档写了 T1 要设备号」与
 * 「代码要求 T1 要设备号」不可能分家——这是本线一贯的同源纪律，也是 D66 用
 * {@code StageContracts.rows()} 已经验证有效的做法。</p>
 *
 * <p><b>门槛为什么按「最低把握度」而不是「是否低置信」写</b>：写面 {@link BusinessBranch#TICKET_DRAFT}
 * 的门槛是 {@code HIGH}，读面是 {@code MEDIUM}——差的那一档就是「要不要为了一张草稿去打扰用户」。
 * 用序数比较表达，规则本身可读，也不需要为每个分支再开一个布尔位。</p>
 */
public final class RouteTable {

    /** 判定序步数（演示与图同源取值）。 */
    public static final int DECISION_STEPS = 6;

    private static final List<Row> ROWS = List.of(
            new Row(BusinessBranch.KNOWLEDGE_QA, ConfidenceLevel.MEDIUM,
                    "进主链阶段 3/4（检索＋生成）", "把握不足时转澄清，禁无证据生成"),
            new Row(BusinessBranch.DEVICE_STATUS, ConfidenceLevel.MEDIUM,
                    "调 T1 get_device_status（受控 ToolContext 七键）", "缺设备号转澄清；不在可见域直接拒"),
            new Row(BusinessBranch.TICKET_QUERY, ConfidenceLevel.MEDIUM,
                    "调 T3 query_maintenance_ticket（禁用位如实回断）", "设备号与工单号至少一个"),
            new Row(BusinessBranch.SPARE_MANUAL, ConfidenceLevel.MEDIUM,
                    "调 T4 query_spare_part（手册摘录文本）", "出参禁含库存/价格语义（C-6）"),
            new Row(BusinessBranch.SPARE_STOCK, ConfidenceLevel.MEDIUM,
                    "调 T5 query_spare_stock（库存事实源）", "与 T4 双轨不可互替（H13）"),
            new Row(BusinessBranch.TICKET_DRAFT, ConfidenceLevel.HIGH,
                    "移交 D64 工作流落 PENDING_APPROVAL 草稿", "路由层不落笔；把握不足或入参缺失一律澄清"),
            new Row(BusinessBranch.CLARIFY, ConfidenceLevel.LOW,
                    "只走澄清面，产一条最高价值追问", "无数据触达，故无授权门槛"),
            new Row(BusinessBranch.OUT_OF_SCOPE_REJECT, ConfidenceLevel.LOW,
                    "无执行面（NONE）", "命中即拒，不再索取补充信息"));

    private RouteTable() {
    }

    /** 全表（按在册分支声明序）。 */
    public static List<Row> rows() {
        return ROWS;
    }

    /** 单分支行。 */
    public static Row rowOf(BusinessBranch branch) {
        for (Row row : ROWS) {
            if (row.branch() == branch) {
                return row;
            }
        }
        throw new IllegalArgumentException("分支不在路由表内: " + branch);
    }

    /** 该分支的最低把握度。 */
    public static ConfidenceLevel minConfidenceOf(BusinessBranch branch) {
        return rowOf(branch).minConfidence();
    }

    /**
     * 把握度是否达到该分支门槛。
     *
     * <p><b>禁按 {@code ordinal()} 比较</b>：既有 {@code ConfidenceLevel} 的声明序是
     * {@code HIGH, MEDIUM, LOW}（D18 起，降序语义），直接用 {@code ordinal() >=} 会把门槛
     * 完全反向——读面 HIGH 永不过线、LOW 全过线，等于把「低置信度转澄清」写成「低置信度放行」。
     * 本代 b4 首轮 8 条红项即此一处（{@code ROUTE_CLARIFY_FALLBACK} 大量出现是其特征）。
     * 因此改为显式定序值，且不复用声明序，防止前代枚举增删值时无声改变比较结果。</p>
     */
    public static boolean meetsThreshold(BusinessBranch branch, ConfidenceLevel confidence) {
        if (confidence == null) {
            return false;
        }
        return rankOf(confidence) >= rankOf(minConfidenceOf(branch));
    }

    /** 把握度定序值（显式，与枚举声明序解耦；值越大把握越高）。 */
    static int rankOf(ConfidenceLevel level) {
        return switch (level) {
            case HIGH -> 3;
            case MEDIUM -> 2;
            case LOW -> 1;
        };
    }

    /** 澄清原因码（按判定序给出唯一归因，禁一条以上）。 */
    public static String clarifyReasonOf(BusinessBranch branch, RouteFacts facts,
                                         BranchLexicon.BranchMatch match, ConfidenceLevel confidence) {
        if (branch == null) {
            return "ROUTE_CLARIFY_NO_BRANCH";
        }
        if (match.conflicted()) {
            return "ROUTE_CLARIFY_BRANCH_CONFLICT";
        }
        if (!facts.satisfies(branch)) {
            return "ROUTE_CLARIFY_FACT_MISSING";
        }
        if (branch.isWriteSide() && confidence != ConfidenceLevel.HIGH) {
            return "ROUTE_CLARIFY_WRITE_GATE";
        }
        if (confidence == ConfidenceLevel.LOW) {
            return "ROUTE_CLARIFY_CONFIDENCE_LOW";
        }
        return "ROUTE_CLARIFY_FALLBACK";
    }

    /**
     * 澄清问句（唯一文本源；每轮只问一件事，沿既有 {@code ClarificationService} 的
     * 「一次只问最高价值的一条」纪律，禁在此堆叠多问）。
     */
    public static String clarifyQuestionOf(BusinessBranch branch, RouteFacts facts,
                                           BranchLexicon.BranchMatch match, String reasonCode) {
        return switch (reasonCode) {
            case "ROUTE_CLARIFY_BRANCH_CONFLICT" -> "您这条消息同时涉及「"
                    + candidateLabels(match) + "」，请先确认本轮要办哪一件，我不代为选择。";
            case "ROUTE_CLARIFY_FACT_MISSING" -> "要按" + branch.label()
                    + "处理，还需要您补充：" + branch.factHint() + "。";
            case "ROUTE_CLARIFY_WRITE_GATE" -> "建单属于写操作，当前信息把握度不足（"
                    + branch.factHint() + "需明确）。请确认后我再移交工单流程。";
            case "ROUTE_CLARIFY_CONFIDENCE_LOW" ->
                    "当前信息不足以确定该走哪个业务面，请补充设备编号或具体故障现象。";
            case "ROUTE_CLARIFY_NO_BRANCH" ->
                    "没能确定您要查的是设备状态、工单、备件还是要报修，请说明具体对象与目的。";
            default -> "请补充设备编号或故障现象，以便确定由哪个业务面处理。";
        };
    }

    /** 冲突分支的中文名（导出与问句共用）。 */
    public static String candidateLabels(BranchLexicon.BranchMatch match) {
        StringBuilder builder = new StringBuilder();
        for (BusinessBranch branch : match.candidates()) {
            if (builder.length() > 0) {
                builder.append('、');
            }
            builder.append(branch.label());
        }
        return builder.toString();
    }

    /** 判定序（文档与图同源取值位）。 */
    public static List<String> decisionSteps() {
        return List.of(
                "1 主链前置：ChainRun 落在拒绝/故障类结论 → BLOCKED_CHAIN_PRECONDITION",
                "2 越界：细轴主判为 OUT_OF_SCOPE_REJECT → DENIED_OUT_OF_SCOPE",
                "3 授权：BranchAuthorizer 不通过 → DENIED_UNAUTHORIZED",
                "4 接线：执行面不支持该分支 → BLOCKED_UNBOUND",
                "5 把握与入参：低于门槛、冲突、缺关键事实或写面非 HIGH → CLARIFY_REQUIRED",
                "6 放行：以上全过 → DISPATCHED（且只派发一次）");
    }

    /** 路由判定图（线规 §6.11：仅 {@code graph TD}，节点文本用英文半角双引号）。 */
    public static String routeDiagram() {
        List<String> lines = new ArrayList<>();
        lines.add("graph TD");
        lines.add("  ROUTER{\"路由判定序 6 步 ROUTER\"}");
        lines.add("  BLOCKED[\"主链前置未过 BLOCKED_CHAIN_PRECONDITION\"]");
        lines.add("  DENIED[\"未授权拒绝 DENIED_UNAUTHORIZED\"]");
        lines.add("  OOS[\"越界拒答 OUT_OF_SCOPE_REJECT\"]");
        lines.add("  UNBOUND[\"执行面未接线 BLOCKED_UNBOUND\"]");
        lines.add("  CLARIFY[\"澄清追问 CLARIFY_REQUIRED\"]");
        lines.add("  DISPATCH[\"放行执行 DISPATCHED\"]");
        lines.add("  TARGET_RAG[\"主链问答面 MAIN_CHAIN_RAG\"]");
        lines.add("  TARGET_TOOL[\"原生工具面 NATIVE_TOOL\"]");
        lines.add("  TARGET_FLOW[\"工作流面 WORKFLOW\"]");
        lines.add("  ROUTER -->|\"1 前置未过（入参违规/身份不可信/配置缺失/端口故障）\"| BLOCKED");
        lines.add("  ROUTER -->|\"2 越界词命中\"| OOS");
        lines.add("  ROUTER -->|\"3 身份缺席或权限不同源\"| DENIED");
        lines.add("  ROUTER -->|\"4 在册但执行面禁用\"| UNBOUND");
        lines.add("  ROUTER -->|\"5 把握不足/分支冲突/关键入参缺失/写面非 HIGH\"| CLARIFY");
        lines.add("  ROUTER -->|\"6 全部通过\"| DISPATCH");
        lines.add("  DISPATCH -->|\"知识问答\"| TARGET_RAG");
        lines.add("  DISPATCH -->|\"设备状态 T1、工单查询 T3、备件库存 T5、备件手册 T4\"| TARGET_TOOL");
        lines.add("  DISPATCH -->|\"工单草稿 T6（移交，不在本层落笔）\"| TARGET_FLOW");
        return String.join("\n", lines);
    }

    /** 表体导出（markdown 行，交付件与文档同取此处）。 */
    public static String tableExport() {
        List<String> lines = new ArrayList<>();
        lines.add("| 分支 | 中文 | 执行面 | 在册工具 | 授权要求 | 最低把握 | 写面 | 交接说明 | 拒绝/澄清口径 |");
        lines.add("|---|---|---|---|---|---|---|---|---|");
        for (Row row : ROWS) {
            BusinessBranch branch = row.branch();
            lines.add("| `" + branch.name() + "` | " + branch.label() + " | `" + branch.target().name() + "` | "
                    + (branch.boundToolName() == null ? "—" : "`" + branch.boundToolName() + "`") + " | "
                    + branch.auth().label() + " | " + row.minConfidence().name() + " | "
                    + (branch.isWriteSide() ? "是" : "否") + " | " + row.handoffNote() + " | "
                    + row.refusalNote() + " |");
        }
        return String.join("\n", lines);
    }

    /** 词表导出（分支 → 词面数与前若干词）。 */
    public static String lexiconExport() {
        List<String> lines = new ArrayList<>();
        lines.add("| 优先级 | 分支 | 词面数 | 词表（越界位取 D66，不复制） |");
        lines.add("|---|---|---|---|");
        int order = 1;
        for (BusinessBranch branch : BranchLexicon.priorityOrder()) {
            List<String> markers = BranchLexicon.markersOf(branch);
            lines.add("| " + order++ + " | `" + branch.name() + "` | " + markers.size() + " | "
                    + (markers.isEmpty() ? "（无词表，兜底分支）" : String.join("、", markers)) + " |");
        }
        return String.join("\n", lines);
    }

    /** 自检（行数、门槛单调性、工具名在册性；异常即抛，供测试与演示共同调用）。 */
    public static String selfCheck() {
        if (ROWS.size() != BusinessBranch.rosterSize()) {
            throw new IllegalStateException("路由表行数与在册分支数不符: "
                    + ROWS.size() + "/" + BusinessBranch.rosterSize());
        }
        int writeRows = 0;
        int toolRows = 0;
        for (Row row : ROWS) {
            if (row.branch().isWriteSide()) {
                writeRows++;
                if (row.minConfidence() != ConfidenceLevel.HIGH) {
                    throw new IllegalStateException("写面分支门槛必须为 HIGH: " + row.branch());
                }
            }
            if (row.branch().target() == RouteTarget.NATIVE_TOOL) {
                toolRows++;
                if (row.branch().boundToolName() == null) {
                    throw new IllegalStateException("工具面分支必须绑定在册工具名: " + row.branch());
                }
            }
        }
        if (writeRows != 1) {
            throw new IllegalStateException("本线唯一写面应恰为 1 个分支，实测 " + writeRows);
        }
        if (toolRows != 4) {
            throw new IllegalStateException("工具面分支应恰为 4 个（T1/T3/T4/T5），实测 " + toolRows);
        }
        if (decisionSteps().size() != DECISION_STEPS) {
            throw new IllegalStateException("判定序步数与声明不符");
        }
        return "selfCheck PASS rows=" + ROWS.size() + " writeRows=" + writeRows + " toolRows=" + toolRows
                + " steps=" + DECISION_STEPS;
    }

    /**
     * 路由表行。
     *
     * @param branch        分支
     * @param minConfidence 最低把握度（含）以上才放行
     * @param handoffNote   交接说明（执行什么）
     * @param refusalNote   拒绝/澄清口径
     */
    public record Row(BusinessBranch branch, ConfidenceLevel minConfidence,
                      String handoffNote, String refusalNote) {

        /** 表体单行导出。 */
        public String line() {
            return branch.name() + "|" + branch.target().name() + "|"
                    + (branch.boundToolName() == null ? "-" : branch.boundToolName())
                    + "|" + branch.auth().name() + "|" + minConfidence.name()
                    + "|" + (branch.isWriteSide() ? "W" : "R");
        }
    }
}
