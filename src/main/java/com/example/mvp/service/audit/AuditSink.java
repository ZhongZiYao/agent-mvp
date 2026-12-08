package com.example.mvp.service.audit;

/**
 * ★ 站 14：<b>审计写入 SPI</b>。
 *
 * <p><b>为什么是 SPI</b>：有数据库时落 {@code cs_audit_log}（可查询、可合规导出），
 * 没有数据库时退化成日志（开发态也能留痕）。形状照 customer_work 的 {@code AuditSink}。</p>
 */
public interface AuditSink {

    /**
     * 记一条审计。
     *
     * @param userId    用户标识
     * @param sessionId 会话号
     * @param action    动作（CHAT_REPLY / CHAT_REPLY_INTERRUPTED …）
     * @param detail    明细：<b>用户实际看到的（脱敏后）正文</b>
     */
    void record(String userId, String sessionId, String action, String detail);
}
