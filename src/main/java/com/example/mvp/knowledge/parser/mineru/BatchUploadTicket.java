package com.example.mvp.knowledge.parser.mineru;

/**
 * ★ 站 30：<b>申请上传链接的返回凭证</b>（单文件）。
 *
 * <p>★ 参照 ragent 的 {@code core/parser/mineru/BatchUploadTicket.java}。</p>
 *
 * @param batchId   MinerU 分配的 batch_id（轮询与排障凭据）
 * @param uploadUrl 预签名 PUT 上传地址（<b>不设 Content-Type、不带 Authorization</b>）
 */
public record BatchUploadTicket(
        String batchId,
        String uploadUrl
) {
}
