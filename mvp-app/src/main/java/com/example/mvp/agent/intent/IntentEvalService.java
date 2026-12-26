package com.example.mvp.agent.intent;

import com.example.mvp.identity.entity.ChatMessageDO;
import com.example.mvp.core.entity.TurnTraceDO;
import com.example.mvp.identity.mapper.ChatMessageMapper;
import com.example.mvp.core.mapper.TurnTraceMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 82：<b>意图分类准确率评测</b>（取数 + 逐条明细 + 汇总指标）。
 *
 * <p>★ 口径要点：<b>只有分类器给出结论的轮次才进分类口径</b>（{@code routing_source = classifier}），
 * 降级轮次单独计（{@code degradedTurns}）——
 * 否则「它没干活」会被算成「它判错」⇒ 指标失真。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class IntentEvalService {

    /** 一条评测样本：会话号 + 用例号。 */
    public record Sample(String sessionId, String caseId) {
    }

    private final TurnTraceMapper turnMapper;
    private final ChatMessageMapper messageMapper;

    public IntentEvalService(TurnTraceMapper turnMapper, ChatMessageMapper messageMapper) {
        this.turnMapper = turnMapper;
        this.messageMapper = messageMapper;
    }

    /**
     * ★ 站 90：<b>分类器的成本观测</b>（它此前完全不可见）。
     *
     * <p>★ 核心数字：<b>分类器占整轮耗时的百分之多少</b>
     * ⇒ 这才是「分类器值不值得开」需要的成本分母
     * （站 83 只量到了「收窄省了多少 token」，那是<b>间接</b>推断）。</p>
     */
    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        java.util.List<java.util.Map<String, Object>> rows = turnMapper.aggregate();
        if (rows == null || rows.isEmpty()) {
            out.put("turns", 0);
            out.put("classifierTurns", 0);
            out.put("classifierCalls", 0);
            out.put("avgClassifierMs", 0L);
            out.put("avgCostMs", 0L);
            out.put("classifierShare", 0d);
            out.put("口径", "分母 = 当前用户的全部轮次；classifierShare = 分类器平均耗时 ÷ 整轮平均耗时");
            return out;
        }
        java.util.Map<String, Object> row = rows.get(0);
        long turns = asLong(row.get("turns"));
        long classifierTurns = asLong(row.get("classifier_turns"));
        long classifierCalls = asLong(row.get("classifier_calls"));
        long avgClassifierMs = asLong(row.get("avg_classifier_ms"));
        long avgCostMs = asLong(row.get("avg_cost_ms"));
        long avgClassifierTokens = asLong(row.get("avg_classifier_tokens"));
        long avgTokens = asLong(row.get("avg_tokens"));
        out.put("turns", turns);
        out.put("classifierTurns", classifierTurns);
        out.put("classifierCalls", classifierCalls);
        out.put("avgClassifierMs", avgClassifierMs);
        out.put("avgClassifierTokens", avgClassifierTokens);
        out.put("avgTokens", avgTokens);
        out.put("classifierTokenShare", avgTokens <= 0 ? 0d : round((double) avgClassifierTokens / avgTokens));
        out.put("avgCostMs", avgCostMs);
        out.put("classifierShare", avgCostMs <= 0 ? 0d : round((double) avgClassifierMs / avgCostMs));
        out.put("degradedTurns", asLong(row.get("degraded")));
        out.put("degradeRate", turns == 0 ? 0d : round((double) asLong(row.get("degraded")) / turns));
        out.put("口径", "分母 = 当前用户的全部轮次（tenant line 自动按 user_id 过滤）；"
                + "classifierShare = 分类器平均耗时 ÷ 整轮平均耗时"
                + "（★ 分类器是前置调用 ⇒ 这部分时间是用户白等的）；"
                + "classifierTokenShare = 分类器平均 token ÷ 整轮平均 token"
                + "（★ 分类器是独立 Agent ⇒ 它的 token 不在主链路的 token 计数里）");
        out.put("★ 怎么读", "classifierShare 是「分类器吃掉多少用户等待时间」；"
                + "degradeRate 是「分类器没跑成、用户白等了一次超时」的比例"
                + "（站 82 的教训：降级 = 5 秒超时 = 用户延迟）");
        return out;
    }

    /** 用例清单（脚本按它提问）。 */
    public List<IntentEvalCases.IntentCase> cases() {
        return IntentEvalCases.all();
    }

    /**
     * 算指标 + 逐条明细。
     *
     * @param samples 样本（会话号 + 用例号）
     */
    public Map<String, Object> evaluate(List<Sample> samples) {
        List<IntentClassificationMetrics.IntentFact> facts = new ArrayList<>();
        List<Map<String, Object>> details = new ArrayList<>();
        if (samples != null) {
            for (Sample sample : samples) {
                IntentEvalCases.IntentCase evalCase = IntentEvalCases.byId(sample.caseId());
                if (evalCase == null) {
                    continue;
                }
                List<TurnTraceDO> turns = turnMapper.findBySession(sample.sessionId());
                if (turns.isEmpty()) {
                    continue;
                }
                TurnTraceDO turn = turns.get(turns.size() - 1);
                boolean classified = "classifier".equals(turn.getRoutingSource());
                String intent = classified ? turn.getRoutingIntent() : null;
                List<String> classifiedGroups = classified
                        ? IntentClassificationMetrics.parseGroups(turn.getRoutingGroups()) : null;
                List<String> ruleGroups = IntentClassificationMetrics.parseGroups(turn.getRuleGroups());

                facts.add(new IntentClassificationMetrics.IntentFact(sample.caseId(), intent,
                        classifiedGroups, ruleGroups, evalCase.expectedIntent(), evalCase.expectedGroups(),
                        // ★ 站 89：标注争议题不进准确率分母
                        IntentEvalCases.isAmbiguous(sample.caseId())));

                Map<String, Object> row = new LinkedHashMap<>();
                row.put("caseId", sample.caseId());
                row.put("question", evalCase.text());
                row.put("expectedIntent", evalCase.expectedIntent());
                row.put("classifiedIntent", intent);
                row.put("classifiedGroups", classifiedGroups);
                row.put("ruleGroups", ruleGroups);
                row.put("expectedGroups", evalCase.expectedGroups());
                row.put("intentCorrect", classified && evalCase.expectedIntent() != null
                        && evalCase.expectedIntent().equalsIgnoreCase(intent == null ? "" : intent.trim()));
                // ★ 站 89：逐条明细里标出「这条的标注有争议」
                row.put("ambiguous", IntentEvalCases.isAmbiguous(sample.caseId()));
                row.put("ruleCovers", IntentClassificationMetrics.covers(ruleGroups, evalCase.expectedGroups()));
                row.put("classifiedCovers",
                        IntentClassificationMetrics.covers(classifiedGroups, evalCase.expectedGroups()));
                details.add(row);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> summary = summary(samples);
        // ★ 站 86：把【成本口径】也并进 metrics 对象 ——
        //   站 83 的核心结论是「按需收窄省 38.5% token、快 10%」，
        //   而那三个数字原本【只在 summary 里】⇒ 评测门禁看不见它们
        //   ⇒ 「token 悄悄涨回去」没有任何东西会报警。
        //   ⇒ 合并后：门禁能比成本（路径 avgTokens / avgCostMs）。
        //   ⚠️ 这会改变 metrics 对象的形状 ⇒ 旧基线与新基线【不可混用】
        //   （门禁的「两边形状不一致 ⇒ 失败」正好会拦住这件事）。
        Map<String, Object> metrics = IntentClassificationMetrics.groupOf(facts).toMap();
        metrics.put("avgTokens", summary.get("avgTokens"));
        metrics.put("avgCostMs", summary.get("avgCostMs"));
        metrics.put("avgGroups", summary.get("avgGroups"));
        metrics.put("avgTools", summary.get("avgTools"));
        out.put("metrics", metrics);
        out.put("details", details);
        out.put("summary", summary);
        out.put("口径", List.of(
                "分类准确率 = 分类器判的意图 == 人工标注意图（分母 = 分类器给出结论的轮次）",
                "规则覆盖 / 分类覆盖 = 给的工具组【含】标注组（该给的都给了）",
                "★ 误伤率 = 1 − 分类覆盖 ⇒ 「该给工具时不给」",
                "★ 比规则更差 = 分类错 且 规则对（分类器把事情做坏了）",
                "降级轮次（分类器没给结论）单独计 degradedTurns，不进分类口径"));
        return out;
    }

    /**
     * ★ 站 83：<b>答案/成本口径的一组汇总</b>（回答质量、平均 token、平均耗时、暴露组数）。
     *
     * <p>「平均暴露组数」是<b>收窄的直接量化</b>：按需收窄开 ⇒ 组更少 ⇒
     * 每轮给模型的 schema 更少 ⇒ token 更少。</p>
     */
    public Map<String, Object> summary(List<Sample> samples) {
        int turns = 0;
        int answered = 0;
        long totalTokens = 0;
        long totalCostMs = 0;
        long totalGroups = 0;
        long totalTools = 0;
        if (samples != null) {
            for (Sample sample : samples) {
                IntentEvalCases.IntentCase evalCase = IntentEvalCases.byId(sample.caseId());
                if (evalCase == null) {
                    continue;
                }
                List<TurnTraceDO> turnsOf = turnMapper.findBySession(sample.sessionId());
                if (turnsOf.isEmpty()) {
                    continue;
                }
                TurnTraceDO turn = turnsOf.get(turnsOf.size() - 1);
                String answer = lastAssistantAnswer(sample.sessionId());
                turns++;
                if (matchesAny(answer, evalCase.expectedFacts())) {
                    answered++;
                }
                totalTokens += (turn.getPromptTokens() == null ? 0 : turn.getPromptTokens())
                        + (turn.getCompletionTokens() == null ? 0 : turn.getCompletionTokens());
                totalCostMs += turn.getCostMs() == null ? 0 : turn.getCostMs();
                totalGroups += IntentClassificationMetrics.parseGroups(turn.getRoutingGroups()).size();
                totalTools += turn.getToolCalls() == null ? 0 : turn.getToolCalls();
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("turns", turns);
        m.put("answered", answered);
        m.put("answerRate", turns == 0 ? 0d : round((double) answered / turns));
        m.put("avgTokens", turns == 0 ? 0L : totalTokens / turns);
        m.put("avgCostMs", turns == 0 ? 0L : totalCostMs / turns);
        m.put("avgGroups", turns == 0 ? 0d : round((double) totalGroups / turns));
        m.put("avgTools", turns == 0 ? 0d : round((double) totalTools / turns));
        m.put("口径", "answerRate = 答复含任一期望事实关键词的比例（宽松代理指标）；"
                + "avgGroups = 平均暴露的工具组数（★ 收窄的直接效果）；"
                + "avgTokens = 平均 prompt+completion token；avgCostMs = 平均整轮耗时");
        return m;
    }

    /**
     * ★ 站 83：<b>两组对比</b>（收窄开 vs 收窄关）。
     *
     * @param treated 处理组（例如「按需收窄开」）
     * @param control 对照组（例如「不收窄，用默认激活组」）
     */
    public Map<String, Object> compare(List<Sample> treated, List<Sample> control) {
        Map<String, Object> t = summary(treated);
        Map<String, Object> c = summary(control);
        Map<String, Object> gain = new LinkedHashMap<>();
        gain.put("answerRateDelta", round(num(t.get("answerRate")) - num(c.get("answerRate"))));
        gain.put("avgTokensDelta", (long) num(t.get("avgTokens")) - (long) num(c.get("avgTokens")));
        gain.put("avgCostMsDelta", (long) num(t.get("avgCostMs")) - (long) num(c.get("avgCostMs")));
        gain.put("avgGroupsDelta", round(num(t.get("avgGroups")) - num(c.get("avgGroups"))));
        gain.put("avgToolsDelta", round(num(t.get("avgTools")) - num(c.get("avgTools"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("treated", t);
        out.put("control", c);
        out.put("gain", gain);
        out.put("口径", "gain = 处理组 − 对照组；两组是【同一批问法】、同一模型，"
                + "只差「工具面收窄」这一个变量");
        return out;
    }

    /** 该会话里最后一条助手答复。 */
    private String lastAssistantAnswer(String sessionId) {
        List<ChatMessageDO> messages = messageMapper.selectList(
                new LambdaQueryWrapper<ChatMessageDO>()
                        .eq(ChatMessageDO::getSessionId, sessionId)
                        .eq(ChatMessageDO::getRole, "ASSISTANT")
                        .orderByAsc(ChatMessageDO::getId));
        if (messages.isEmpty()) {
            return "";
        }
        ChatMessageDO last = messages.get(messages.size() - 1);
        return last.getContent() == null ? "" : last.getContent();
    }

    /** 答复是否命中任一期望事实关键词。 */
    static boolean matchesAny(String answer, java.util.List<String> facts) {
        if (answer == null || facts == null || facts.isEmpty()) {
            return false;
        }
        for (String fact : facts) {
            if (fact != null && !fact.isBlank() && answer.contains(fact)) {
                return true;
            }
        }
        return false;
    }

    private static long asLong(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static double num(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0d;
    }

    private static double round(double v) {
        return Math.round(v * 10000.0d) / 10000.0d;
    }
}
