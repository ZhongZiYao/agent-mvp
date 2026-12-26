package com.example.mvp.agent.api;

import com.example.mvp.core.common.Result;
import com.example.mvp.agent.intent.IntentEvalCases;
import com.example.mvp.agent.intent.IntentEvalService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * ★ 站 82：<b>意图分类准确率评测</b>。
 *
 * <p>给站 71 的「分组误伤率」补上<b>分母</b>：每条问法都有人工标注的
 * 期望意图与期望工具组，于是「该给工具时不给」终于能算成一个数。</p>
 */
@RestController
@RequestMapping("/api/expert/intent")
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class IntentEvalController {

    private final IntentEvalService service;

    public IntentEvalController(IntentEvalService service) {
        this.service = service;
    }

    /**
     * ★ 站 83：<b>两组对比</b>（处理组 vs 对照组）。
     *
     * <p>用于量化「工具面按需收窄」到底省了多少、伤没伤答案。</p>
     */
    @PostMapping("/compare")
    public Result<Map<String, Object>> compare(@RequestBody CompareRequest request) {
        return Result.success(service.compare(request.treated(), request.control()));
    }

    /** 请求体。 */
    public record CompareRequest(List<IntentEvalService.Sample> treated,
                                 List<IntentEvalService.Sample> control) {
    }

    /**
     * ★ 站 90：<b>分类器的成本观测</b>（它此前完全不可见）。
     *
     * <p>⇒ 「分类器占整轮耗时的百分之多少」+「降级率」两个数
     * ⇒ 这是「分类器能不能开」的成本分母。</p>
     */
    @GetMapping("/stats")
    public Result<Map<String, Object>> stats() {
        return Result.success(service.stats());
    }

    /** 评测用例清单（脚本按它提问 ⇒ 唯一真相在服务端）。 */
    @GetMapping("/cases")
    public Result<List<IntentEvalCases.IntentCase>> cases() {
        return Result.success(service.cases());
    }

    /** 算意图分类指标 + 逐条明细。 */
    @PostMapping("/eval")
    public Result<Map<String, Object>> eval(@RequestBody EvalRequest request) {
        return Result.success(service.evaluate(request.samples()));
    }

    /** 请求体。 */
    public record EvalRequest(List<IntentEvalService.Sample> samples) {
    }
}
