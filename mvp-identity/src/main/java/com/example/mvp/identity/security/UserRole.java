package com.example.mvp.identity.security;

/**
 * ★ 站 28：<b>用户角色</b>。
 *
 * <p>知识库的【写侧】必须限管理员 —— 模型在对话里能改知识库
 * = 提示注入的放大器（一条恶意消息就能改掉售后政策）。
 * 读侧（{@code search_policy}）对所有登录用户开放。</p>
 */
public final class UserRole {

    /** 普通用户：能聊天、能查政策。 */
    public static final String USER = "USER";

    /** 管理员：额外能管理知识库（上传 / 重切 / 删除）。 */
    public static final String ADMIN = "ADMIN";

    private UserRole() {
    }

    /** 是不是管理员（空 / 未知一律当普通用户 —— 宁可少给权限）。 */
    public static boolean isAdmin(String role) {
        return ADMIN.equalsIgnoreCase(role);
    }
}
