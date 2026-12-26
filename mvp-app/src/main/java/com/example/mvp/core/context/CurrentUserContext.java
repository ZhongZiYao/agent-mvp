package com.example.mvp.core.context;

import reactor.core.publisher.Mono;

import java.util.function.Supplier;

/**
 * ★ 站 11 阶段 C4：<b>当前用户上下文</b>（ThreadLocal）。
 *
 * <h3>它解决什么</h3>
 * <p>阶段 A 之后，Service 层取身份靠<b>显式参数</b>
 * （{@code OrderService.queryByOrderNo(orderNo, userId)}）—— 可测、无隐式依赖。
 * 但阶段 C 的目标是「DAO 层自动补 {@code user_id}」，
 * 那时查询的 SQL 里并没有 userId 这个参数 ⇒ 需要一个<b>当前线程的身份</b>。</p>
 *
 * <h3>⚠️ 三条纪律</h3>
 * <ol>
 *   <li><b>入口写、出口清</b>：由 {@link AuthInterceptor} 在验签通过后写入，
 *       在 {@code afterCompletion} 里清理 —— 否则 Tomcat 线程池会把它带到下一个请求
 *       （<b>串号</b>：A 的身份泄漏到 B 的请求里）。</li>
 *   <li><b>拿不到就失败</b>（{@link #require()}）：DAO 层要补 {@code user_id} 时，
 *       身份缺失必须抛异常，<b>绝不能兜底成「不限制」</b> ——
 *       过滤条件消失 = 全表可见 = 越权。</li>
 *   <li><b>作用域优先</b>：{@link #callWith} 写入并在 finally 恢复，
 *       用于「以某个身份执行一小段代码」（例如注册后播种该用户的订单）。</li>
 * </ol>
 *
 * <h3>跨线程</h3>
 * <p>Agent 调用跑在 {@code boundedElastic} 上（{@code ChatController#chat} 的
 * {@code subscribeOn}），<b>ThreadLocal 不会自动跟过去</b> ⇒ 需要
 * {@link CurrentUserContextConfig} 注册 accessor + 开 Reactor 自动上下文传播。</p>
 */
public final class CurrentUserContext {

    /** Reactor Context 里的键（与 accessor 注册时一致）。 */
    public static final String CONTEXT_KEY = "mvp.currentUser";

    /** 当前线程的用户标识。 */
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private CurrentUserContext() {
    }

    /** 写入当前用户；传空视为清理（避免半初始化状态被后续 SQL 读到）。 */
    public static void set(String userId) {
        if (userId == null || userId.isBlank()) {
            CURRENT.remove();
            return;
        }
        CURRENT.set(userId);
    }

    /** 当前用户（可能为 null —— 只用于「有没有」的判断）。 */
    public static String get() {
        return CURRENT.get();
    }

    /**
     * 当前用户，<b>没有就抛异常</b>。
     *
     * <p>DAO 层补过滤条件时必须用它：身份缺失时「不补条件」等于「放开全表」。</p>
     */
    public static String require() {
        String userId = CURRENT.get();
        if (userId == null || userId.isBlank()) {
            throw new IllegalStateException(
                    "当前线程没有用户身份上下文（DAO 层不能在没有身份的情况下查询用户范围的数据）");
        }
        return userId;
    }

    /** 清理（请求结束时调用）。 */
    public static void clear() {
        CURRENT.remove();
    }

    /**
     * ThreadLocal 本体 —— 供上下文传播注册使用。
     *
     * <p>{@code ContextRegistry#registerThreadLocalAccessor(String, ThreadLocal)} 需要它；
     * 暴露成 public 是因为注册发生在另一个包的配置类里。</p>
     */
    public static ThreadLocal<String> threadLocal() {
        return CURRENT;
    }

    /**
     * 以某个身份执行一段代码，执行完恢复原身份。
     *
     * <p>用于「当前线程本来没有身份，但这段操作明确属于某个用户」的场景 ——
     * 例如注册成功后播种该用户的演示订单。</p>
     */
    public static <T> T callWith(String userId, Supplier<T> action) {
        String previous = CURRENT.get();
        set(userId);
        try {
            return action.get();
        } finally {
            set(previous);
        }
    }

    /**
     * 同上，但作用于响应式链路（异常/取消也会恢复）。
     *
     * <p>⚠️ 名字带 {@code Mono} 后缀：{@code Supplier<T>} 与 {@code Supplier<Mono<T>>}
     * 两个重载的<b>类型擦除后签名相同</b>，同名会编译不过。</p>
     */
    public static <T> Mono<T> callWithMono(String userId, Supplier<Mono<T>> action) {
        return Mono.defer(() -> {
            String previous = CURRENT.get();
            set(userId);
            return action.get()
                    .doFinally(signal -> set(previous));
        });
    }
}
