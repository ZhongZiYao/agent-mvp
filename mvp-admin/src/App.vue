<script setup lang="ts">
import { onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { EVENT_UNAUTHORIZED } from '@/api/http'
import { useAuthStore } from '@/store/auth'

/**
 * 应用根组件 —— <b>只做一件事：接住 401 事件</b>。
 *
 * <h3>★ 为什么 401 的处理集中在这一处</h3>
 * <p>统一 HTTP 层（{@code api/http.ts}）负责「清 token + 派发事件」，
 * <b>但它不知道当前路由</b>，所以「跳登录页」这一步必须由上层做。
 * 反过来，<b>各个 store / 组件里都不各自判断 401</b> ——
 * 那样一定会漏掉某条路径（mvp-web 的老坑）。</p>
 */
const auth = useAuthStore()
const router = useRouter()

function onUnauthorized(): void {
  auth.markUnauthorized()
  void router.replace({ path: '/login' })
}

onMounted(() => {
  window.addEventListener(EVENT_UNAUTHORIZED, onUnauthorized)
})

onUnmounted(() => {
  window.removeEventListener(EVENT_UNAUTHORIZED, onUnauthorized)
})
</script>

<template>
  <router-view />
</template>
