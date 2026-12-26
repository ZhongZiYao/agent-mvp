package com.example.mvp.knowledge.parser.mineru;

/**
 * ★ 站 30：MinerU <b>Agent 轻量 API</b>的任务状态。
 *
 * <p>与 {@link MinerUStatus}（精准解析 API 的状态）形状不同：
 * 轻量 API 完成后给的是 {@code markdown_url}（CDN 链接，只有 Markdown，没有 zip / 图片 / 表格 JSON）。</p>
 *
 * @param state      任务状态：pending / running / converting / uploading / waiting-file / done / failed
 * @param markdownUrl 完成后的 Markdown 地址（done 时有值）
 * @param errorMessage 失败原因（failed 时有值）
 */
public record MinerUAgentStatus(String state, String markdownUrl, String errorMessage) {

    /** 是否已完成。 */
    public boolean completed() {
        return "done".equalsIgnoreCase(state);
    }

    /** 是否失败。 */
    public boolean failed() {
        return "failed".equalsIgnoreCase(state);
    }
}
