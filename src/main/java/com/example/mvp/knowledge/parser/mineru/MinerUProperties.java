package com.example.mvp.knowledge.parser.mineru;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ★ 站 30：<b>MinerU SaaS 配置</b>。
 *
 * <p>★ 参照 ragent 的 {@code core/parser/mineru/MinerUProperties.java}，
 * 但<b>配置前缀改成本项目的 {@code mvp.*}</b>（与 {@code mvp.knowledge}、{@code mvp.rag} 一致）。</p>
 *
 * <h3>★ 与 ragent 的差异</h3>
 * <ul>
 *   <li>前缀：ragent 是 {@code mineru.*}，本项目是 {@code mvp.mineru.*}；</li>
 *   <li>Key 的环境变量名：ragent 是 {@code MINERU_API_KEY}，本项目是 {@code MVP_MINERU_API_KEY}；</li>
 *   <li><b>去掉了分布式信号量相关配置</b>（{@code concurrencyLimit} / {@code semaphoreName} / …）——
 *       ragent 用 Redisson 的可过期信号量跨实例限流，本项目没有 Redisson，
 *       留着一堆不生效的配置项比没有更危险（看配置以为限流生效了）。</li>
 * </ul>
 *
 * <h3>接线</h3>
 * <p>类上带 {@code @ConfigurationProperties}，但<b>刻意不加 {@code @Component}</b> ——
 * 本项目的惯例是 {@code @EnableConfigurationProperties(...)}（见 {@code ModelConfiguration}），
 * 避免「组件扫描 + 显式注册」两条路各注册一份、注入时类型歧义。</p>
 */
@ConfigurationProperties(prefix = "mvp.mineru")
public class MinerUProperties {

    /** MinerU SaaS API 根地址（默认官方 v4 接口）。 */
    private String apiUrl = "https://mineru.net/api/v4";

    /** API Key（yml 里写 {@code ${MVP_MINERU_API_KEY:}} 从环境变量注入）。 */
    private String apiKey;

    /** 轮询间隔（秒）。 */
    private int pollIntervalSeconds = 5;

    /** 单任务超时（秒）。 */
    private int timeoutSeconds = 300;

    /** 是否提取表格（默认开）。 */
    private boolean enableTable = true;

    /** 是否提取公式（默认开）。 */
    private boolean enableFormula = true;

    /** 是否强制 OCR（默认关：原生文本 PDF 不需要，开了慢且更容易出错）。 */
    private boolean ocr;

    /** 语言代码（遵循 MinerU/PaddleOCR 规范，默认 ch = 中英文）。 */
    private String language = "ch";

    /**
     * ★ 站 30：<b>没有 API Key 时是否走 MinerU 的「Agent 轻量 API」</b>。
     *
     * <p>★ MinerU 官方有<b>两套</b>接口（{@code https://mineru.net/doc/docs/index.html}）：
     * <ul>
     *   <li><b>精准解析 API</b>（{@code /api/v4/…}）：<b>需要 Token</b>，
     *       ≤200MB / ≤600页 / 批量 ≤50 / 输出 zip（Markdown + JSON，可导出 docx·html·latex），
     *       支持表格与公式识别 —— ★ <b>ragent 用的就是这一套</b>；</li>
     *   <li><b>Agent 轻量 API</b>（{@code /api/v1/agent/…}）：<b>免登录</b>（按 IP 限频），
     *       ≤10MB / ≤20页 / 单文件 / 只输出 Markdown（CDN 链接）—— <b>没有 Key 也能用</b>。</li>
     * </ul>
     * ⇒ 默认：有 Key 走精准模式（与 ragent 一致）；没 Key 走轻量模式
     * （★ <b>仍然不是 Tika</b>：轻量模式给的也是 Markdown ⇒ 照样切得出结构化的块）。
     * 关掉这个开关 ⇒ 没 Key 就明确失败。</p>
     */
    private boolean agentApiEnabled = true;

    /** Agent 轻量 API 的根地址（默认 {@code https://mineru.net/api/v1/agent}）。 */
    private String agentApiUrl = "https://mineru.net/api/v1/agent";

    /**
     * ★ 站 30：结果下载失败时是否<b>换同 bucket 域名重试</b>。
     *
     * <p>★ 实测背景：本机代理按域名分流 —— {@code mineru.net} 与
     * {@code mineru.oss-cn-shanghai.aliyuncs.com} 通，
     * 但结果文件的 CDN 域名（{@code cdn-mineru.openxlab.org.cn}）连不上（TLS 握手中断）。
     * 两者指向<b>同一个 bucket、路径一致</b> ⇒ 换 host 就能取到同一个对象。</p>
     *
     * <p>⚠️ 只在【网络异常】时启用；HTTP 4xx/5xx 不换（那是"对象不存在/被拒"）。</p>
     */
    private boolean sameBucketFallback = true;

    public String getApiUrl() {
        return apiUrl;
    }

    public void setApiUrl(String apiUrl) {
        this.apiUrl = apiUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public int getPollIntervalSeconds() {
        return pollIntervalSeconds;
    }

    public void setPollIntervalSeconds(int pollIntervalSeconds) {
        this.pollIntervalSeconds = pollIntervalSeconds;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    public boolean isEnableTable() {
        return enableTable;
    }

    public void setEnableTable(boolean enableTable) {
        this.enableTable = enableTable;
    }

    public boolean isEnableFormula() {
        return enableFormula;
    }

    public void setEnableFormula(boolean enableFormula) {
        this.enableFormula = enableFormula;
    }

    public boolean isOcr() {
        return ocr;
    }

    public void setOcr(boolean ocr) {
        this.ocr = ocr;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public boolean isAgentApiEnabled() {
        return agentApiEnabled;
    }

    public void setAgentApiEnabled(boolean agentApiEnabled) {
        this.agentApiEnabled = agentApiEnabled;
    }

    public String getAgentApiUrl() {
        return agentApiUrl;
    }

    public void setAgentApiUrl(String agentApiUrl) {
        this.agentApiUrl = agentApiUrl;
    }

    public boolean isSameBucketFallback() {
        return sameBucketFallback;
    }

    public void setSameBucketFallback(boolean sameBucketFallback) {
        this.sameBucketFallback = sameBucketFallback;
    }

    /** API Key 有没有配 —— 没配时解析器必须明确报错，<b>不许退回 Tika</b>。 */
    public boolean isApiKeyConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }
}
