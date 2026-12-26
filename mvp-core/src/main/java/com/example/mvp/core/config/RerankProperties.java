package com.example.mvp.core.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * ★ 站 23：<b>精排（rerank）+ 证据闸门</b> 的装配参数。
 *
 * <h3>⚠️ 这些参数是【量出来的】，不是拍脑袋</h3>
 * <ul>
 *   <li>{@code candidateLimit} —— 送进精排的候选池上限。
 *       参考实现用 40（它的候选池有几百条）；本站语料 51 条 ⇒ 实测 <b>6</b> 最稳。</li>
 *   <li>{@code minScore} —— 证据闸门下限（0~1）。
 *       <b>默认 0（关）</b>：闸门一开就改变「未检索到」的语义 ⇒ 必须先量过才配开
 *       （量法与结果见站 23 文档）。</li>
 * </ul>
 *
 * @param enabled        是否启用精排（关掉 = 只做召回 + 融合）
 * @param provider       精排实现：llm（本地 LLM）/ noop（恒不可用 ⇒ 永远保持召回顺序）
 * @param baseUrl        本地模型服务地址（Ollama 原生 API）
 * @param model          精排用的模型名
 * @param timeoutSeconds 单次精排的超时（秒）—— 超时即降级，不拖垮整轮检索
 *                       （默认 10：实测<b>冷启动首调 7.3 s</b>、热态 0.6~0.8 s ⇒
 *                       5 s 会让模型刚加载完那一次调用直接降级）
 * @param candidateLimit 送进精排的候选池上限
 * @param minScore       证据闸门下限（0 = 关）
 */
@ConfigurationProperties(prefix = "mvp.rag.rerank")
public record RerankProperties(
        Boolean enabled,
        String provider,
        String baseUrl,
        String model,
        Integer timeoutSeconds,
        Integer candidateLimit,
        Double minScore) {

    private static final boolean DEFAULT_ENABLED = true;
    private static final String DEFAULT_PROVIDER = "llm";
    private static final String DEFAULT_BASE_URL = "http://127.0.0.1:11434";
    private static final String DEFAULT_MODEL = "qwen3:8b";
    private static final int DEFAULT_TIMEOUT_SECONDS = 10;
    /**
     * 候选池上限：<b>6</b>。
     *
     * <p>【实测，站 25 扫描，51 条语料】3 ⇒ 50/55、4 ⇒ 49/55（三次复跑都一致）、
     * 6 ⇒ 50/55（三次复跑都一致）、8 ⇒ 50/55 ⇒ 取 <b>6</b>（稳定最优）。</p>
     *
     * <p>★ 站 23 在 24 条语料上的结论是「4 最好」（36/36）——
     * <b>语料一变，结论就得重量</b>，这就是「每次换语料都要重扫」的由来。</p>
     */
    private static final int DEFAULT_CANDIDATE_LIMIT = 6;
    private static final double DEFAULT_MIN_SCORE = 0.0;

    public boolean resolvedEnabled() {
        return enabled == null || enabled;
    }

    public String resolvedProvider() {
        return provider == null || provider.isBlank() ? DEFAULT_PROVIDER : provider.trim();
    }

    public String resolvedBaseUrl() {
        return baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl.trim();
    }

    public String resolvedModel() {
        return model == null || model.isBlank() ? DEFAULT_MODEL : model.trim();
    }

    public int resolvedTimeoutSeconds() {
        return timeoutSeconds == null || timeoutSeconds <= 0 ? DEFAULT_TIMEOUT_SECONDS : timeoutSeconds;
    }

    public Duration resolvedTimeout() {
        return Duration.ofSeconds(resolvedTimeoutSeconds());
    }

    public int resolvedCandidateLimit() {
        return candidateLimit == null || candidateLimit <= 0 ? DEFAULT_CANDIDATE_LIMIT : candidateLimit;
    }

    public double resolvedMinScore() {
        return minScore == null || minScore < 0 ? DEFAULT_MIN_SCORE : minScore;
    }
}
