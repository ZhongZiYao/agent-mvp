package com.example.mvp.knowledge.parser.mineru;

/**
 * ★ 站 30：MinerU <b>Agent 轻量 API</b>的上传凭证。
 *
 * <p>与 {@link BatchUploadTicket}（精准解析 API 的批量凭证）的区别：
 * 轻量 API 是<b>单文件</b>、<b>免 Token</b>（按 IP 限频）⇒ 凭证里是
 * {@code task_id}（任务 id，轮询用）+ {@code file_url}（单文件的预签名上传地址）。</p>
 *
 * @param taskId    任务 id（轮询与排障都用它）
 * @param uploadUrl 预签名上传地址（PUT 字节，不带 Content-Type）
 */
public record AgentUploadTicket(String taskId, String uploadUrl) {
}
