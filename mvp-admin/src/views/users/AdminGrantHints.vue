<script setup lang="ts">
/**
 * ★ 站 98：<b>「怎么成为管理员」的三条路</b>。
 *
 * <p>★ 为什么要抽成组件：登录页与 403 页都要说同一段话
 * ⇒ 复制两份就会漂移（改了口径忘了改另一处）。</p>
 *
 * <p>★ 这三条路的分工：</p>
 * <ol>
 *   <li><b>让管理员提权</b> —— 日常路径（人已经在系统里）；</li>
 *   <li><b>运维改配置名单</b> —— 库里已经有管理员、但你自己不是；
 *       名单里的登录名在<b>登录时</b>自动被提为管理员（配置即授权，且留审计）；</li>
 *   <li><b>运维直接改库</b> —— 兜底（配置也不方便改时）。</li>
 * </ol>
 */
</script>

<template>
  <div class="grant-hints">
    <p class="grant-title">没有管理员权限？三条路：</p>
    <ol class="grant-list">
      <li>让管理员在「账号与角色」里把你提为 ADMIN（提权会进变更审计）；</li>
      <li>
        运维把登录名写进配置 <code>MVP_ADMIN_BOOTSTRAP_USERNAMES</code> 后重启 ——
        下次登录自动生效；
      </li>
      <li>
        运维直接改库：<code>update cs_user set role='ADMIN' where username='你的登录名';</code>
      </li>
    </ol>
  </div>
</template>

<style scoped>
.grant-hints {
  max-width: 520px;
  margin-top: 14px;
  text-align: left;
  font-size: 12px;
  line-height: 1.9;
  color: var(--mvp-text-dim);
  background: var(--mvp-surface);
  border: 1px solid var(--mvp-border);
  border-radius: 6px;
  padding: 10px 14px;
}

.grant-title {
  margin: 0 0 4px;
  font-weight: 600;
}

.grant-list {
  margin: 0;
  padding-left: 18px;
}

.grant-list code {
  padding: 1px 4px;
  border-radius: 3px;
  background: var(--mvp-bg);
  border: 1px solid var(--mvp-border);
  font-size: 11px;
}
</style>
