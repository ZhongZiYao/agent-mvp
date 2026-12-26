package com.example.mvp.identity.audit;

import com.example.mvp.identity.entity.AuditLogDO;
import com.example.mvp.identity.mapper.AuditLogMapper;
import com.example.mvp.core.context.CurrentUserContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;

/**
 * ★ 站 14：<b>审计写入方（落库）</b> —— 写 {@code cs_audit_log}。
 *
 * <h3>⚠️ 为什么写入点定在【控制器】而不是治理中间件</h3>
 * <p>审计要回答的是「<b>用户实际看到了什么</b>」，而不是「框架内部发生了什么」：</p>
 * <ul>
 *   <li><b>同步出口</b>：用户看到的就是那条脱敏后的答复 ⇒ 控制器手里正是它；</li>
 *   <li><b>SSE 出口</b>：用户看到的是<b>逐片累积</b>的正文；
 *       中途出错时<b>没有「最终结果」事件</b>（框架不会发），
 *       只有控制器手里的<b>累积缓冲</b>知道用户已经看到了什么。</li>
 * </ul>
 * <p>⇒ 中间件（{@code AuditTrailMiddleware}）只能覆盖「正常收尾」，
 * <b>覆盖不了「中途断了」这一类</b> —— 而那一类恰恰最需要留痕。</p>
 *
 * <h3>⚠️ 写入必须带身份上下文</h3>
 * <p>{@code cs_audit_log} 有 {@code user_id} 列，而 DAO 层的用户范围拦截器
 * 会在 INSERT 时自动补上它 ⇒ 没有身份上下文就会 fail-closed 抛异常。
 * 所以这里用 {@link CurrentUserContext#callWith} 把身份「带着」写。</p>
 */
public class JdbcAuditSink implements AuditSink {

    private static final Logger log = LoggerFactory.getLogger(JdbcAuditSink.class);

    private final AuditLogMapper mapper;

    public JdbcAuditSink(AuditLogMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void record(String userId, String sessionId, String action, String detail) {
        if (mapper == null || userId == null || userId.isBlank()) {
            return;
        }
        try {
            // ★ 带着身份写：拦截器要靠它补 user_id（也保证落的是「这个用户」的行）
            CurrentUserContext.callWith(userId, () -> {
                AuditLogDO row = new AuditLogDO();
                row.setSessionId(sessionId);
                row.setAction(action);
                // ⚠️ 不显式 setUserId —— 由拦截器自动补（见 AuditLogDO 的说明）
                row.setDetail(detail == null ? "" : detail);
                row.setCreateTime(LocalDateTime.now());
                mapper.insert(row);
                return null;
            });
            log.info("[audit] 已落库 action={} sessionId={} chars={}", action, sessionId,
                    detail == null ? 0 : detail.length());
        } catch (RuntimeException e) {
            // ★ 审计写失败【不许】打断对话 —— 用户已经拿到答复了，不能因为留痕失败而报错
            log.warn("[audit] 落库失败 action={} sessionId={}: {}", action, sessionId, e.getMessage());
        }
    }
}
