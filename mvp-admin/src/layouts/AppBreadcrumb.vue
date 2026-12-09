<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'

/**
 * 面包屑 —— <b>当前位置</b>。
 *
 * <p>标题取自路由元信息（{@code meta.title}），
 * 路由上没写就退回路由名 —— <b>不猜</b>，
 * 猜错了比不显示更难排查。</p>
 */
const route = useRoute()

const title = computed(() => {
  const metaTitle = route.meta?.title
  if (typeof metaTitle === 'string' && metaTitle.length > 0) {
    return metaTitle
  }
  return route.name ? String(route.name) : route.path
})
</script>

<template>
  <div class="breadcrumb-bar">
    <el-breadcrumb separator="/">
      <el-breadcrumb-item>首页</el-breadcrumb-item>
      <el-breadcrumb-item>{{ title }}</el-breadcrumb-item>
    </el-breadcrumb>
  </div>
</template>

<style scoped>
.breadcrumb-bar {
  display: flex;
  align-items: center;
  height: 40px;
  padding: 0 16px;
  flex: 0 0 auto;
  background: var(--mvp-surface);
  border-bottom: 1px solid var(--mvp-border);
}
</style>
