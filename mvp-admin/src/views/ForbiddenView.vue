<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useAuthStore } from '@/store/auth'
import AdminGrantHints from '@/views/users/AdminGrantHints.vue'

/**
 * 403 页 —— <b>已登录，但不是管理员</b>。
 *
 * <h3>★ 为什么不是「跳登录页」</h3>
 * <p>重新登录<b>不会</b>让普通用户变成管理员。
 * 跳登录页只会让用户反复登录却还是进不去 —— 那是「把人绕晕」而不是「说清楚」。</p>
 *
 * <h3>★ 为什么不能是空白页</h3>
 * <p>空白页会被当成 bug 上报。这里明确写出「为什么被拦」和「怎么办」。</p>
 *
 * <h3>★ 「刷新权限」是干什么的</h3>
 * <p>后端的角色是<b>每次从库里读</b>（{@code AuthInterceptor}），
 * 所以管理员在库里给这个账号提权后，点一下「刷新权限」就能看到管理入口 ——
 * 不必重新登录，也不必重启后端。</p>
 */
const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

async function onRefreshPermission(): Promise<void> {
  await auth.refreshProfile()
  if (auth.isAdmin) {
    ElMessage.success('权限已更新')
    // ★ 回到刚才想去的那个页面（而不是硬跳知识库）
    await router.replace(route.fullPath)
    return
  }
  ElMessage.warning('当前账号仍不是管理员')
}

async function onLogout(): Promise<void> {
  await auth.logout()
  await router.replace('/login')
}
</script>

<template>
  <div class="forbidden-page">
    <el-result
      icon="warning"
      title="403 · 没有管理权限"
      sub-title="管理台只对管理员开放。★ 如果你是被降了权，重新登录即可。"
    >
      <template #extra>
        <div class="forbidden-extra">
          <p class="forbidden-meta">
            当前账号：<b>{{ auth.user?.username }}</b> ｜ 当前角色：<b>{{ auth.user?.role || 'USER' }}</b>
          </p>
          <div class="forbidden-actions">
            <el-button type="primary" @click="onRefreshPermission">刷新权限</el-button>
            <el-button @click="onLogout">换个账号登录</el-button>
          </div>
          <AdminGrantHints />
        </div>
      </template>
    </el-result>
  </div>
</template>

<style scoped>
.forbidden-page {
  padding-top: 40px;
}

.forbidden-extra {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
}

.forbidden-meta {
  margin: 0;
  font-size: 13px;
  color: var(--mvp-text-dim);
}

.forbidden-actions {
  display: flex;
  gap: 10px;
}
</style>
