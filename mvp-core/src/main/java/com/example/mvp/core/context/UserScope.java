package com.example.mvp.core.context;

import java.util.function.Supplier;

/**
 * ★ 数据隔离改造①/②：<b>显式的「跨范围 / 系统身份」作用域</b>。
 *
 * <h3>它解决什么</h3>
 * <p>行级过滤（{@code UserScopeLineHandler}）默认给每条 SQL 补 {@code user_id = 当前用户}
 * —— 这是<b>默认安全</b>的形态。但系统里必然存在「故意不按当前用户过滤」的查询：
 * 管理台要看全量变更日志、后台任务要跨用户扫描。</p>
 * <p>现状这些地方靠<b>逐方法</b>的 {@code @InterceptorIgnore(tenantLine = "true")} 表达
 * —— 本项目有 <b>59 处</b>。逐方法标注的问题是：<b>漏一处不报错</b>，
 * 查询照样跑通，只是悄悄少了别人的数据 ⇒ 运营会误判「没人改过」。</p>
 *
 * <h3>本类提供什么</h3>
 * <ul>
 *   <li>{@link #runAsAdmin}：<b>管理视图</b> —— 我就是要看跨用户的数据（管理台）。</li>
 *   <li>{@link #runAsSystem}：<b>系统身份</b> —— 后台作业（清理、巡检、播种）。</li>
 *   <li>两者都是<b>作用域</b>（try/finally 恢复），不是全局开关 ⇒ 不会漏恢复。</li>
 * </ul>
 *
 * <h3>★ 为什么身份缺失仍然 fail-closed</h3>
 * <p>本类只放大「显式声明的跨范围」，<b>不放松</b>「没有身份」这件事：
 * 没有身份时 {@link CurrentUserContext#require()} 照样抛异常
 * ⇒ 绝不存在「忘了设身份 ⇒ 悄悄看到全表」的路径。</p>
 */
public final class UserScope {

    /** 作用域枚举。 */
    public enum Scope {
        /** 普通用户域：按当前用户过滤（默认）。 */
        USER,
        /** 管理视图：跨用户。 */
        ADMIN,
        /** 系统身份：跨用户，且明确表达「这是后台作业」。 */
        SYSTEM
    }

    /** 当前线程的作用域（null = 普通用户域）。 */
    private static final ThreadLocal<Scope> SCOPE = new ThreadLocal<>();

    private UserScope() {
    }

    /** 当前作用域（默认 USER）。 */
    public static Scope current() {
        Scope scope = SCOPE.get();
        return scope == null ? Scope.USER : scope;
    }

    /** 是否处于「跨范围」作用域。 */
    public static boolean isCrossScope() {
        return current() != Scope.USER;
    }

    /** 以管理视图执行一段代码（finally 恢复原作用域）。 */
    public static <T> T runAsAdmin(Supplier<T> action) {
        return run(Scope.ADMIN, action);
    }

    /** 以系统身份执行一段代码（finally 恢复原作用域）。 */
    public static <T> T runAsSystem(Supplier<T> action) {
        return run(Scope.SYSTEM, action);
    }

    /** 以管理视图执行一段代码（无返回值）。 */
    public static void runAsAdmin(Runnable action) {
        run(Scope.ADMIN, () -> {
            action.run();
            return null;
        });
    }

    /** 以系统身份执行一段代码（无返回值）。 */
    public static void runAsSystem(Runnable action) {
        run(Scope.SYSTEM, () -> {
            action.run();
            return null;
        });
    }

    /** 作用域执行（统一实现：设置 → 执行 → finally 恢复）。 */
    private static <T> T run(Scope scope, Supplier<T> action) {
        Scope previous = SCOPE.get();
        SCOPE.set(scope);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                SCOPE.remove();
            } else {
                SCOPE.set(previous);
            }
        }
    }
}
