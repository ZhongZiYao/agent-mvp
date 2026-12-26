package com.example.mvp.identity.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * ★ 站 28：<b>要求管理员</b>的端点标记。
 *
 * <h3>为什么写侧要单独一道门</h3>
 * <p>知识库的<b>读</b>（{@code search_policy}）对所有登录用户开放；
 * <b>写</b>（上传 / 重切 / 删除）只给管理员 ——
 * 否则任何能登录的人都能改掉售后政策，而模型会把改后的政策当真话说出去。</p>
 *
 * <p>★ 判定口径：<b>每次请求都从库里读角色</b>（不是从 JWT 里读）
 * ⇒ 提权 / 降权<b>立即生效</b>，不需要等令牌过期。</p>
 */
@Documented
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequireAdmin {
}
