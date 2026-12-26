package com.example.mvp.identity.audit;

import com.example.mvp.identity.entity.AuditLogDO;
import com.example.mvp.identity.mapper.AuditLogMapper;
import com.example.mvp.core.context.CurrentUserContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * ★ 站 14：<b>审计写入方</b>的用例。
 *
 * <h3>这里守的是三件事</h3>
 * <ol>
 *   <li><b>写入带着身份</b>：{@code cs_audit_log} 有 {@code user_id} 列，
 *       而 DAO 层的用户范围拦截器在 INSERT 时会自动补它 ——
 *       <b>没有身份上下文就会 fail-closed 抛异常</b>；</li>
 *   <li><b>detail 写的就是给的那份正文</b>：不加工、不截断、不改写
 *       （否则「审计 == 用户所见」这条承诺就是假的）；</li>
 *   <li><b>审计写失败不许打断对话</b>：用户已经拿到答复了，
 *       不能因为留痕失败而让他看到错误。</li>
 * </ol>
 */
class AuditSinkTest {

    /**
     * 假 Mapper —— 用动态代理 intercepted {@code insert}，
     * <b>不引入 Mockito</b>（本项目的纪律：测试不引新依赖）。
     */
    private static AuditLogMapper fakeMapper(AtomicReference<AuditLogDO> inserted,
                                            AtomicReference<String> identityAtInsert,
                                            boolean failOnInsert) {
        return (AuditLogMapper) Proxy.newProxyInstance(
                AuditLogMapper.class.getClassLoader(),
                new Class<?>[]{AuditLogMapper.class},
                (proxy, method, args) -> {
                    if ("insert".equals(method.getName())) {
                        if (failOnInsert) {
                            throw new IllegalStateException("数据库连不上");
                        }
                        inserted.set((AuditLogDO) args[0]);
                        identityAtInsert.set(CurrentUserContext.get());
                        return 1;
                    }
                    return null;
                });
    }

    @Test
    @DisplayName("站14-10：写入时带着身份上下文 —— 拦截器要靠它补 user_id")
    void insertCarriesIdentity() {
        AtomicReference<AuditLogDO> inserted = new AtomicReference<>();
        AtomicReference<String> identity = new AtomicReference<>();
        JdbcAuditSink sink = new JdbcAuditSink(fakeMapper(inserted, identity, false));

        sink.record("u-alice", "s-1", "CHAT_REPLY", "您好，您的订单已发货。");

        assertEquals("s-1", inserted.get().getSessionId());
        assertEquals("CHAT_REPLY", inserted.get().getAction());
        assertEquals("您好，您的订单已发货。", inserted.get().getDetail(),
                "detail 必须是给的那份正文（用户所见 = 落库 = 审计）");
        assertEquals("u-alice", identity.get(),
                "写库那一刻线程上必须带着身份 —— 否则拦截器 fail-closed，审计写不进去");
    }

    @Test
    @DisplayName("站14-11：user_id 不由应用显式写 —— 留给 DAO 拦截器自动补")
    void userIdIsNotSetExplicitly() {
        AtomicReference<AuditLogDO> inserted = new AtomicReference<>();
        JdbcAuditSink sink = new JdbcAuditSink(fakeMapper(inserted, new AtomicReference<>(), false));

        sink.record("u-alice", "s-1", "CHAT_REPLY", "正文");

        assertNull(inserted.get().getUserId(),
                "user_id 由拦截器补 —— 应用显式写会与拦截器的值打架");
    }

    @Test
    @DisplayName("站14-12：审计写失败不许打断对话")
    void auditFailureDoesNotBreakTheConversation() {
        JdbcAuditSink sink = new JdbcAuditSink(
                fakeMapper(new AtomicReference<>(), new AtomicReference<>(), true));

        // 不抛异常 —— 用户已经拿到答复了，不能因为留痕失败而报错
        sink.record("u-alice", "s-1", "CHAT_REPLY", "正文");
    }

    @Test
    @DisplayName("站14-13：没有身份时直接跳过 —— 不写「无主的行」")
    void blankUserIdIsSkipped() {
        AtomicReference<AuditLogDO> inserted = new AtomicReference<>();
        JdbcAuditSink sink = new JdbcAuditSink(fakeMapper(inserted, new AtomicReference<>(), false));

        sink.record(null, "s-1", "CHAT_REPLY", "正文");
        sink.record("  ", "s-1", "CHAT_REPLY", "正文");

        assertNull(inserted.get(), "没有身份就不该写 —— 写了也是一行查不到自己的记录");
    }

    @Test
    @DisplayName("站14-14：身份上下文在写完之后要还原 —— 不能串到下一个请求")
    void identityIsRestoredAfterWrite() {
        CurrentUserContext.set("u-bob");
        try {
            JdbcAuditSink sink = new JdbcAuditSink(
                    fakeMapper(new AtomicReference<>(), new AtomicReference<>(), false));

            sink.record("u-alice", "s-1", "CHAT_REPLY", "正文");

            assertEquals("u-bob", CurrentUserContext.get(),
                    "写完必须恢复原身份 —— 否则线程池会把身份带到下一个请求（串号）");
        } finally {
            CurrentUserContext.clear();
        }
    }

    @Test
    @DisplayName("站14-15：日志降级实现也留痕 —— 开发态没有数据库也能查")
    void loggingSinkRecordsSomething() {
        // 只断言它不抛异常且把内容打出去（日志内容由日志配置决定）
        LoggingAuditSink sink = new LoggingAuditSink();
        sink.record("u-alice", "s-1", "CHAT_REPLY", "正文");
    }

    @Test
    @DisplayName("站14-16：Mapper 为 null 时不炸 —— 降级路径必须可达")
    void nullMapperIsSafe() {
        JdbcAuditSink sink = new JdbcAuditSink(null);
        sink.record("u-alice", "s-1", "CHAT_REPLY", "正文");
    }
}
