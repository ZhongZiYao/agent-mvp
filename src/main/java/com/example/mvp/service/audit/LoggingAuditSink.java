package com.example.mvp.service.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ★ 站 14：<b>审计写入方（日志降级）</b> —— 没有数据库时的兜底。
 *
 * <p>形状照 customer_work：{@code AuditSink} 有两个实现，
 * 按「有没有数据源」选一个，<b>调用方无感</b>。</p>
 */
public class LoggingAuditSink implements AuditSink {

    private static final Logger log = LoggerFactory.getLogger(LoggingAuditSink.class);

    @Override
    public void record(String userId, String sessionId, String action, String detail) {
        log.info("[audit] action={} userId={} sessionId={} detail={}",
                action, userId, sessionId, detail);
    }
}
