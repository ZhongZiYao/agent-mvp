package com.example.mvp.service;

import com.example.mvp.dao.entity.TurnTraceDO;
import com.example.mvp.dao.mapper.TurnTraceMapper;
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

    public IntentEvalService(TurnTraceMapper turnMapper) {
        this.turnMapper = turnMapper;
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
                        classifiedGroups, ruleGroups, evalCase.expectedIntent(), evalCase.expectedGroups()));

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
                row.put("ruleCovers", IntentClassificationMetrics.covers(ruleGroups, evalCase.expectedGroups()));
                row.put("classifiedCovers",
                        IntentClassificationMetrics.covers(classifiedGroups, evalCase.expectedGroups()));
                details.add(row);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("metrics", IntentClassificationMetrics.groupOf(facts).toMap());
        out.put("details", details);
        out.put("口径", List.of(
                "分类准确率 = 分类器判的意图 == 人工标注意图（分母 = 分类器给出结论的轮次）",
                "规则覆盖 / 分类覆盖 = 给的工具组【含】标注组（该给的都给了）",
                "★ 误伤率 = 1 − 分类覆盖 ⇒ 「该给工具时不给」",
                "★ 比规则更差 = 分类错 且 规则对（分类器把事情做坏了）",
                "降级轮次（分类器没给结论）单独计 degradedTurns，不进分类口径"));
        return out;
    }
}
