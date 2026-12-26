package com.example.mvp.identity.user;

/**
 * ★ 模块化重构：<b>演示数据播种的端口</b>（定义在使用方 identity）。
 *
 * <h3>为什么要有它</h3>
 * <p>注册成功后要给新用户播种几条他自己的演示订单（没有自己的单就没法验证订单隔离）。
 * 播种器是<b>演示数据</b>，属于应用装配（app 模块）；
 * 而账号服务在 identity ⇒ 直接依赖就是 {@code identity → app}，
 * 而 app 依赖 identity ⇒ <b>模块成环</b>。</p>
 * <p>⇒ 端口定义在 identity，实现在 app ⇒ 依赖方向变成 app → identity。</p>
 */
public interface DemoDataSeeder {

    /**
     * 给指定用户播种演示数据（失败不影响注册流程）。
     */
    void seedFor(String userId);
}
