package com.example.mvp.identity.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * ★ 站 98：<b>初始管理员名单</b>（{@code mvp.admin.bootstrap-usernames}）。
 *
 * <h3>★ 它解决的是「死锁」，不是「权限」</h3>
 * <p>管理端（看板 / 变更审计 / 知识写侧 / 账号管理）都要求 ADMIN 角色。
 * 而注册默认给 USER ⇒ 出现一个典型的死锁：</p>
 * <ol>
 *   <li>系统里<b>已经有一个管理员</b>（比如历史数据、演示账号）；</li>
 *   <li>新用户注册 ⇒ 拿到 USER ⇒ 进不去管理端；</li>
 *   <li>想提权 ⇒ <b>得先进管理端</b> ⇒ 死锁。</li>
 * </ol>
 * <p>★ 「首个账号自动成为管理员」的自举<b>救不了这个场景</b>
 * —— 自举只在「一个管理员都没有」时生效，自举之后它就永远不再触发。</p>
 *
 * <h3>★ 所以补这一条：配置即授权</h3>
 * <p>把要信任的登录名写进配置（环境变量 {@code MVP_ADMIN_BOOTSTRAP_USERNAMES}），
 * 这些账号<b>登录时</b>自动被提为 ADMIN，并<b>留一条变更审计</b>
 * ⇒ 不用改数据库、不用写 SQL、提权过程有账可查。</p>
 *
 * <p>⚠️ <b>名单里的账号一旦被提权，就该从配置里删掉</b>：
 * 名单是「装机时的授权」，不是「永久白名单」。</p>
 */
@ConfigurationProperties(prefix = "mvp.admin")
public class AdminBootstrapProperties {

    /**
     * 初始管理员登录名（逗号分隔）。
     *
     * <p>⚠️ 默认为空 ⇒ <b>默认不给任何人额外权限</b>
     * （不配名单时，只有「库里没有管理员时的首个注册账号」能自举成管理员）。</p>
     */
    private String bootstrapUsernames = "";

    public String getBootstrapUsernames() {
        return bootstrapUsernames;
    }

    public void setBootstrapUsernames(String bootstrapUsernames) {
        this.bootstrapUsernames = bootstrapUsernames;
    }

    /**
     * 解析成「小写登录名集合」。
     *
     * <p>★ 为什么转小写：{@code cs_user.username} 是 {@code citext}
     * ⇒ 数据库层面大小写不敏感 ⇒ 名单的匹配口径必须与之一致，
     * 否则「配了 {@code Alice}、登录 {@code alice}」会匹配不上（看着像 bug 的玄学问题）。</p>
     */
    public Set<String> resolvedBootstrapUsernames() {
        if (bootstrapUsernames == null || bootstrapUsernames.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(bootstrapUsernames.split(","))
                .map(String::trim)
                .filter(name -> !name.isEmpty())
                .map(name -> name.toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    /** 这个登录名是否在名单里（大小写不敏感）。 */
    public boolean isBootstrapAdmin(String username) {
        if (username == null || username.isBlank()) {
            return false;
        }
        return resolvedBootstrapUsernames().contains(username.trim().toLowerCase(Locale.ROOT));
    }
}
