package com.example.mvp.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.dao.entity.ChatMessageDO;
import com.example.mvp.dao.entity.TurnTraceDO;
import com.example.mvp.dao.mapper.ChatMessageMapper;
import com.example.mvp.dao.mapper.TurnTraceMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 78：<b>派单触发评测的指标计算</b>。
 *
 * <h3>四个指标与各自的口径</h3>
 * <table border="1">
 *   <caption>口径</caption>
 *   <tr><th>指标</th><th>定义</th><th>分母</th></tr>
 *   <tr><td><b>派单率</b></td><td>派了单的轮次 ÷ 总轮次</td><td>该组跑过的轮次</td></tr>
 *   <tr><td><b>命中率</b></td><td>派了单的轮次里「答复命中期望事实」的比例</td><td>派了单的轮次</td></tr>
 *   <tr><td><b>答案增益</b></td><td>派单组答对率 − 对照组答对率</td><td>两组各自的总轮次</td></tr>
 *   <tr><td><b>耗时成本</b></td><td>派单组平均轮耗时 − 对照组平均轮耗时</td><td>两组各自的总轮次</td></tr>
 * </table>
 *
 * <h3>⚠️ 「答对」的判据是关键词命中</h3>
 * <p>答复里出现该用例的任一「期望事实关键词」即算答对 ——
 * 这是个<b>宽松的代理指标</b>，不是人工判定的正确率。
 * <b>宁可宽松也别假装精确</b>：口径写在返回值里，谁都能复核。</p>
 *
 * <h3>★ 为什么必须有两组</h3>
 * <p>「派了单答得更好」这件事，<b>没有对照组就无从谈起</b> ——
 * 同一批问法在「派单开」与「派单关」两种配置下各跑一遍（脚本负责），
 * 本类负责把两组算成可比的数。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class ExpertDispatchMetrics {

    /** 一条评测样本：会话号 + 用例号。 */
    public record Sample(String sessionId, String caseId) {
    }

    /**
     * ★ 站 78：<b>一轮的原始事实</b>（取数之后的纯输入）。
     *
     * <p>★ <b>为什么把「取数」与「统计」分开</b>：统计口径（派单率 / 命中率 / 增益）
     * 是本类最该被测的部分，而取数要连库 ⇒ 拆开后，
     * <b>口径可以离线确定性单测</b>（不需要数据库、不需要模型）。</p>
     *
     * @param caseId         用例号
     * @param dispatched     这一轮是否派了单
     * @param answered       答复是否命中期望事实
     * @param shouldDispatch 人工判断：这一轮是否<b>应该</b>派单
     * @param costMs         本轮耗时
     * @param tokens         本轮 token（prompt + completion）
     * @param toolCalls      本轮工具调用次数
     * @param rubricHit      本轮命中了几条 rubric
     * @param rubricTotal    该用例的 rubric 条数
     */
    public record TurnFact(String caseId,
                           boolean dispatched,
                           boolean answered,
                           boolean shouldDispatch,
                           long costMs,
                           long tokens,
                           int toolCalls,
                           int rubricHit,
                           int rubricTotal) {

        /** rubric 是否全部命中（严格口径）。 */
        public boolean rubricPassed() {
            return rubricTotal > 0 && rubricHit >= rubricTotal;
        }
    }

    private final TurnTraceMapper turnMapper;
    private final ChatMessageMapper messageMapper;

    public ExpertDispatchMetrics(TurnTraceMapper turnMapper, ChatMessageMapper messageMapper) {
        this.turnMapper = turnMapper;
        this.messageMapper = messageMapper;
    }

    /**
     * ★ 站 80：<b>派单观测面板</b>（跨会话聚合）。
     *
     * <p>口径：分母 = 当前用户的全部轮次（按 {@code user_id} 过滤）；
     * 「派单率」= 有派单的轮次 ÷ 全部轮次。</p>
     */
    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        java.util.List<java.util.Map<String, Object>> rows = turnMapper.aggregate();
        if (rows == null || rows.isEmpty()) {
            out.put("turns", 0);
            out.put("dispatched", 0);
            out.put("dispatchRate", 0d);
            out.put("avgCostMs", 0L);
            out.put("avgTokens", 0L);
            out.put("avgExpertMs", 0L);
            out.put("degradedTurns", 0);
            out.put("degradeRate", 0d);
            out.put("口径", "分母 = 当前用户的全部轮次（tenant line 自动按 user_id 过滤）");
            return out;
        }
        java.util.Map<String, Object> row = rows.get(0);
        long turns = asLong(row.get("turns"));
        long dispatched = asLong(row.get("dispatched"));
        out.put("turns", turns);
        out.put("dispatched", dispatched);
        out.put("dispatchRate", turns == 0 ? 0d : round((double) dispatched / turns));
        out.put("expertFailures", asLong(row.get("expert_failures")));
        // ★ 站 83：分类降级率（降级 = 分类器没给出结论 ⇒ 回落关键词规则）
        long degraded = asLong(row.get("degraded"));
        out.put("degradedTurns", degraded);
        out.put("degradeRate", turns == 0 ? 0d : round((double) degraded / turns));
        out.put("avgCostMs", asLong(row.get("avg_cost_ms")));
        out.put("avgTokens", asLong(row.get("avg_tokens")));
        out.put("avgExpertMs", asLong(row.get("avg_expert_ms")));
        out.put("toolCalls", asLong(row.get("tool_calls")));
        out.put("口径", "分母 = 当前用户的全部轮次（tenant line 自动按 user_id 过滤）；"
                + "avgCostMs = 平均整轮耗时；avgExpertMs = 平均专家派单耗时；"
                + "★ degradeRate = 分类降级率（分类器是同步阻塞的，降级 = 白等了一次超时）");
        return out;
    }

    private static long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return 0L;
    }

    /** 用例清单（脚本按它提问 ⇒ 用例只有一份真相）。 */
    public List<ExpertDispatchEvalCases.EvalCase> cases() {
        return ExpertDispatchEvalCases.all();
    }

    /**
     * 算两组指标并对比。
     *
     * @param treated 派单组（派单开着）
     * @param control 对照组（派单关着，同一批问法）
     */
    public Map<String, Object> evaluate(List<Sample> treated, List<Sample> control) {
        Map<String, Object> out = new LinkedHashMap<>();
        Group treatedGroup = groupOf(factsOf(treated));
        Group controlGroup = groupOf(factsOf(control));
        out.put("treated", treatedGroup.toMap());
        out.put("control", controlGroup.toMap());

        Map<String, Object> gain = new LinkedHashMap<>();
        gain.put("answerRateDelta", round(treatedGroup.answerRate() - controlGroup.answerRate()));
        gain.put("avgCostMsDelta", treatedGroup.avgCostMs() - controlGroup.avgCostMs());
        gain.put("avgTokensDelta", treatedGroup.avgTokens() - controlGroup.avgTokens());
        gain.put("avgToolCallsDelta", round(treatedGroup.avgToolCalls() - controlGroup.avgToolCalls()));
        // ★ 站 79：严格口径的增益（rubric 通过率 / 覆盖率）
        gain.put("rubricPassRateDelta", round(treatedGroup.rubricPassRate() - controlGroup.rubricPassRate()));
        gain.put("rubricCoverageDelta", round(treatedGroup.rubricCoverage() - controlGroup.rubricCoverage()));
        gain.put("口径", "增益 = 派单组 − 对照组；两组是【同一批问法】、同一模型、"
                + "只差「派单开关」这一个变量；"
                + ExpertDispatchEvalCases.environmentNote());
        out.put("gain", gain);

        Map<String, Object> dispatch = new LinkedHashMap<>();
        dispatch.put("dispatchAccuracy", treatedGroup.dispatchAccuracy());
        dispatch.put("overDispatch", treatedGroup.overDispatch);
        dispatch.put("missDispatch", treatedGroup.missDispatch);
        dispatch.put("口径", "派单准确率 = （该派且派了 + 不该派且没派）÷ 总轮次；"
                + "过度派单 = 不该派却派了；漏派 = 该派却没派。"
                + "「该不该派」是人工判断的期望（见 ExpertDispatchEvalCases），"
                + "本指标同时在检验这个判断准不准");
        out.put("dispatchQuality", dispatch);

        out.put("口径总览", List.of(
                "派单率 = 派了单的轮次 ÷ 该组总轮次",
                "命中率 = 派了单的轮次里答复命中期望事实的比例",
                "答案增益 = 派单组答对率 − 对照组答对率",
                "耗时成本 = 派单组平均轮耗时 − 对照组平均轮耗时",
                "「答对」= 答复含该用例任一期望事实关键词（宽松代理指标，非人工判定）",
                "★ 站 79 新增两个口径：rubric 通过率 = rubric 全部命中的轮次 ÷ 总轮次；"
                        + "rubric 覆盖率 = 平均命中条数 ÷ rubric 总条数（连续指标，能看出「更全」）"));
        return out;
    }

    // ── 内部：分组统计 ────────────────────────────────────────────

    /** 一组的统计结果。 */
    static final class Group {
        int turns;
        int dispatched;
        int answered;
        int dispatchedAnswered;
        int shouldDispatch;
        int overDispatch;
        int missDispatch;
        long totalCostMs;
        long totalTokens;
        int totalToolCalls;
        int rubricPassed;
        int rubricHits;
        int rubricTotal;

        double answerRate() {
            return turns == 0 ? 0d : (double) answered / turns;
        }

        double hitRate() {
            return dispatched == 0 ? 0d : (double) dispatchedAnswered / dispatched;
        }

        double dispatchRate() {
            return turns == 0 ? 0d : (double) dispatched / turns;
        }

        /** rubric 通过率（严格口径：全部命中才算通过）。 */
        double rubricPassRate() {
            return turns == 0 ? 0d : (double) rubricPassed / turns;
        }

        /** rubric 覆盖率（平均命中数 ÷ 总条数）—— 能看出「更全」但不一定更对。 */
        double rubricCoverage() {
            return rubricTotal == 0 ? 0d : (double) rubricHits / rubricTotal;
        }

        double dispatchAccuracy() {
            if (turns == 0) {
                return 0d;
            }
            return (double) (turns - overDispatch - missDispatch) / turns;
        }

        long avgCostMs() {
            return turns == 0 ? 0 : totalCostMs / turns;
        }

        long avgTokens() {
            return turns == 0 ? 0 : totalTokens / turns;
        }

        double avgToolCalls() {
            return turns == 0 ? 0d : (double) totalToolCalls / turns;
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("turns", turns);
            m.put("dispatched", dispatched);
            m.put("dispatchRate", round(dispatchRate()));
            m.put("answered", answered);
            m.put("answerRate", round(answerRate()));
            m.put("hitRate", round(hitRate()));
            m.put("avgCostMs", avgCostMs());
            m.put("avgTokens", avgTokens());
            m.put("avgToolCalls", round(avgToolCalls()));
            // ★ 站 79：三个口径同时报（口径演进可追溯）
            m.put("rubricPassRate", round(rubricPassRate()));
            m.put("rubricCoverage", round(rubricCoverage()));
            m.put("rubricHits", rubricHits);
            m.put("rubricTotal", rubricTotal);
            return m;
        }
    }

    /** 取数（要连库）⇒ 组装成纯事实列表。 */
    private List<TurnFact> factsOf(List<Sample> samples) {
        List<TurnFact> facts = new ArrayList<>();
        if (samples == null) {
            return facts;
        }
        for (Sample sample : samples) {
            ExpertDispatchEvalCases.EvalCase evalCase = ExpertDispatchEvalCases.byId(sample.caseId());
            if (evalCase == null) {
                continue;
            }
            List<TurnTraceDO> turns = turnMapper.findBySession(sample.sessionId());
            if (turns.isEmpty()) {
                continue;
            }
            TurnTraceDO turn = turns.get(turns.size() - 1);
            String answer = lastAssistantAnswer(sample.sessionId());
            boolean dispatched = turn.getExpertCalls() != null && turn.getExpertCalls() > 0;
            long tokens = (turn.getPromptTokens() == null ? 0 : turn.getPromptTokens())
                    + (turn.getCompletionTokens() == null ? 0 : turn.getCompletionTokens());
            int rubricHit = countHits(answer, evalCase.rubric());
            facts.add(new TurnFact(sample.caseId(), dispatched,
                    matches(answer, evalCase.expectedFacts()),
                    evalCase.shouldDispatch(),
                    turn.getCostMs() == null ? 0 : turn.getCostMs(),
                    tokens,
                    turn.getToolCalls() == null ? 0 : turn.getToolCalls(),
                    rubricHit,
                    evalCase.rubric().size()));
        }
        return facts;
    }

    /**
     * ★ 站 78：<b>统计（纯函数）</b> —— 口径全在这里，可离线确定性单测。
     */
    static Group groupOf(List<TurnFact> facts) {
        Group g = new Group();
        if (facts == null) {
            return g;
        }
        for (TurnFact f : facts) {
            g.turns++;
            if (f.dispatched()) {
                g.dispatched++;
            }
            if (f.answered()) {
                g.answered++;
                if (f.dispatched()) {
                    g.dispatchedAnswered++;
                }
            }
            if (f.shouldDispatch()) {
                g.shouldDispatch++;
                if (!f.dispatched()) {
                    g.missDispatch++;
                }
            } else if (f.dispatched()) {
                g.overDispatch++;
            }
            g.totalCostMs += f.costMs();
            g.totalTokens += f.tokens();
            g.totalToolCalls += f.toolCalls();
            g.rubricHits += f.rubricHit();
            g.rubricTotal += f.rubricTotal();
            if (f.rubricPassed()) {
                g.rubricPassed++;
            }
        }
        return g;
    }

    /** 该会话里最后一条助手答复。 */
    private String lastAssistantAnswer(String sessionId) {
        List<ChatMessageDO> messages = messageMapper.selectList(
                new LambdaQueryWrapper<ChatMessageDO>()
                        .eq(ChatMessageDO::getSessionId, sessionId)
                        // ⚠️ 角色在库里存的是【大写 ASSISTANT】（实测）——
                        //   写成小写就查不到答复 ⇒ 判分永远是「没答对」
                        //   ⇒ answerRate 全 0，而模型其实答得很好（★ 站78 实测踩到）。
                        .eq(ChatMessageDO::getRole, "ASSISTANT")
                        .orderByAsc(ChatMessageDO::getId));
        if (messages.isEmpty()) {
            return "";
        }
        return messages.get(messages.size() - 1).getContent() == null
                ? "" : messages.get(messages.size() - 1).getContent();
    }

    /**
     * 答复命中了几个 rubric 要点（★ 站 88：<b>按「要点组」判</b>）。
     *
     * <p>★ <b>为什么从「一串词」改成「一组要点，每组是同义表述」</b>：
     * 旧的判据判的是<b>词</b>，于是两种错误同时发生：</p>
     * <ul>
     *   <li><b>假命中</b>：判据只要求「提到运费」⇒「<b>查不到运费政策</b>」也算命中；</li>
     *   <li><b>假失败</b>：判据要求出现「退款资格」⇒ 答案写的是「<b>不满足退款条件</b>」⇒ 被判错。</li>
     * </ul>
     * <p>⇒ 改成「要点 = 同义组」：组内命中任一即算该要点命中；
     * <b>所有要点都命中</b>才算通过 ⇒ 判据表达的是「答复必须包含的事实/行为」，
     * 而不是「必须用哪几个词」。</p>
     */
    static int countHits(String answer, List<List<String>> rubric) {
        if (answer == null || rubric == null || rubric.isEmpty()) {
            return 0;
        }
        int hit = 0;
        for (List<String> group : rubric) {
            if (group == null || group.isEmpty()) {
                continue;
            }
            for (String word : group) {
                if (word != null && !word.isBlank() && answer.contains(word)) {
                    hit++;
                    break;
                }
            }
        }
        return hit;
    }

    /** 答复是否命中全部 rubric 要点（严格口径）。 */
    static boolean rubricPassed(String answer, List<List<String>> rubric) {
        if (answer == null || rubric == null || rubric.isEmpty()) {
            return false;
        }
        return countHits(answer, rubric) >= rubric.size();
    }

    /** 答复是否命中任一期望事实关键词。 */
    static boolean matches(String answer, List<String> expectedFacts) {
        if (answer == null || expectedFacts == null || expectedFacts.isEmpty()) {
            return false;
        }
        for (String fact : expectedFacts) {
            if (fact != null && !fact.isBlank() && answer.contains(fact)) {
                return true;
            }
        }
        return false;
    }

    private static double round(double v) {
        return Math.round(v * 10000.0d) / 10000.0d;
    }
}
