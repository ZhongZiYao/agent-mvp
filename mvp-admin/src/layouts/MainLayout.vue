<script setup lang="ts">
import { computed, watch } from 'vue'
import { useRoute } from 'vue-router'
import AppBreadcrumb from './AppBreadcrumb.vue'
import AppHeader from './AppHeader.vue'
import TabsBar from './TabsBar.vue'
import ForbiddenView from '@/views/ForbiddenView.vue'
// ★ 站 98：哪些页面要管理员（纯函数，可单测）⇒ 不再只管知识库
import { isAdminOnlyPath } from '@/views/users/access'
// ★ 站 110（批次 A）：导航配置（单一真相 ⇒ 侧栏与路由表由守卫测试对齐）
import { NAV_GROUPS } from '@/router/nav'
import { useAuthStore } from '@/store/auth'
import { useTabsStore } from '@/store/tabs'

/**
 * 后台壳层 —— <b>顶栏 + 左侧导航 + 面包屑 + 标签页 + 内容区</b>。
 *
 * <h3>★ 为什么壳是「父路由」而不是组件</h3>
 * <p>壳挂在父路由上 ⇒ 切页时<b>壳不重建</b>：
 * 标签页、面包屑、顶栏的状态都留着，
 * 内容区只换 {@code router-view} 里的那一个页面。</p>
 *
 * <h3>★ 403 的处理位置</h3>
 * <p>「不是管理员」时<b>整个侧栏不渲染</b>（别给普通用户看入口），
 * 但如果用户<b>直接敲 URL</b> 进来 ⇒ 内容区显示 <b>403 页</b>，
 * 而不是一片空白（空白页会让人以为是 bug）。</p>
 *
 * <p>⚠️ 这里<b>不跳登录页</b>：重新登录也不会让普通用户变成管理员，
 * 跳来跳去只会让用户反复登录却还是进不去。</p>
 */
const route = useRoute()
const auth = useAuthStore()
const tabs = useTabsStore()

// ★ 路由一变就开一个标签页（immediate ⇒ 首次进入也有）
watch(
  () => route.fullPath,
  () => {
    tabs.openTab(route)
  },
  { immediate: true },
)

/**
 * 非管理员访问管理端 ⇒ 内容区显示 403 页。
 *
 * ★ 站 98 修的真 bug：改造前这里只判了 {@code /knowledge}
 * ⇒ 非管理员直接敲 {@code /dashboard} 的 URL ⇒ 页面<b>照常发请求</b>
 * ⇒ 后端回 403 ⇒ 顶部一条红色报错 ⇒ 看起来就是「看板的请求坏了」。
 * ⇒ 现在所有管理页统一先判角色、<b>不发请求</b>。
 */
const forbidden = computed(() => isAdminOnlyPath(route.path) && !auth.isAdmin)
</script>

<template>
  <el-container class="layout" direction="horizontal">
    <!-- ── 左侧导航 ─────────────────────────────────────────────────── -->
    <el-aside class="layout-aside" width="var(--mvp-aside-w)">
      <div class="aside-brand">
        <span class="brand-mark" aria-hidden="true"></span>
        <span class="brand-name">agent-mvp</span>
      </div>

      <!-- ★ 站 110（批次 A）：导航按【目标后台的信息架构】分组
           （智能体 / 知识 / 意图管理 / 数据通道 / 运营 / 系统），
           配置在 router/nav.ts ⇒ 侧栏与路由表由守卫测试对齐。 -->
      <el-menu v-if="auth.isAdmin" class="aside-menu" :default-active="route.path" router>
        <el-menu-item-group v-for="group in NAV_GROUPS" :key="group.title" :title="group.title">
          <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
            <el-icon><component :is="item.icon" /></el-icon>
            <span>{{ item.title }}</span>
            <span v-if="item.status === 'planned'" class="aside-planned">待交付</span>
          </el-menu-item>
        </el-menu-item-group>
      </el-menu>

      <p v-if="!auth.isAdmin" class="aside-hint">
        当前账号不是管理员，没有可管理的模块。
      </p>
    </el-aside>

    <!-- ── 右侧纵向容器 ─────────────────────────────────────────────── -->
    <el-container class="layout-content" direction="vertical">
      <AppHeader />
      <AppBreadcrumb />
      <TabsBar />

      <el-main class="layout-main">
        <ForbiddenView v-if="forbidden" />
        <router-view v-else />
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.layout {
  height: 100%;
}

/**
 * ★ 站 111：<b>侧栏深色、内容区浅色</b>。
 *
 * <p>★ 实现方式：<b>局部令牌覆盖</b> —— 在侧栏这一层把「表面/文字/细线」换���深色版，
 * 侧栏里的所有组件（菜单、品牌、分组标题、角标）自动跟着变，
 * 而<b>内容区的页面一行样式都不用改</b>。</p>
 *
 * <p>★ 为什么要这样：全深色时紫色无处安放（品牌色、选中态、按钮色抢同一个紫）
 * ⇒ 整个界面被紫统治、久了刺眼；切成「深侧栏 + 浅内容」后，
 * 紫色只出现在「当前选中 / 主操作 / 可点链接」⇒ 一眼看出哪里能动。</p>
 */
.layout-aside {
  /* 深色侧栏的令牌（只在这一层生效） */
  --ops-surface: #14172a;
  --ops-elevated: #1a1e33;
  --ops-ink: #e8eaf4;
  --ops-slate: #a8aec4;
  --ops-faint: #7a8298;
  --ops-line: #262b45;
  --ops-line-soft: #1e2338;
  --ops-brand: #8b6bff;
  --ops-brand-ink: #bcaaff;
  --ops-brand-soft: rgba(139, 107, 255, 0.2);
  --mvp-surface: #14172a;
  --mvp-border: #262b45;
  --mvp-text: #e8eaf4;
  --mvp-text-dim: #a8aec4;
  --mvp-text-faint: #7a8298;
  /* Element Plus 组件在深色底上的取值（菜单文字 / 悬停 / 选中） */
  --el-text-color-regular: #d5d9e8;
  --el-text-color-secondary: #a8aec4;
  --el-menu-text-color: #d5d9e8;
  --el-menu-hover-bg-color: rgba(255, 255, 255, 0.06);
  --el-menu-active-color: #bcaaff;
  --el-fill-color-light: rgba(255, 255, 255, 0.06);
  --el-border-color: #262b45;

  /* ★ 关键：必须在这里【重新声明 color】——
     body 上写的是 `color: var(--ops-ink)`，那是在 body 层就把颜色【算完】了
     ⇒ 子元素继承的是【计算值】，不是 var() ⇒ 侧栏的令牌覆盖对它无效
     （实测：侧栏文字仍是浅色主题的深色字，在深底上几乎看不见）。 */
  color: var(--ops-ink);

  display: flex;
  flex-direction: column;
  background: var(--mvp-surface);
  border-right: 1px solid var(--mvp-border);
  overflow: hidden;
}

.aside-brand {
  display: flex;
  align-items: center;
  gap: 9px;
  height: var(--mvp-header-h);
  padding: 0 16px;
  flex: 0 0 auto;
  border-bottom: 1px solid var(--mvp-border);
}

.brand-mark {
  width: 9px;
  height: 9px;
  border-radius: 3px;
  background: var(--ops-brand);
  flex: 0 0 auto;
}

.brand-name {
  font-size: 13.5px;
  font-weight: 650;
  letter-spacing: -0.01em;
  white-space: nowrap;
}

.aside-menu {
  border-right: none;
  flex: 0 0 auto;
  background: transparent;
}

.aside-hint {
  margin: 12px 16px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--mvp-text-faint);
}

.layout-content {
  min-width: 0;
  min-height: 0;
}

.layout-main {
  min-width: 0;
  padding: 20px 22px 28px;
  background: var(--mvp-bg);
  overflow: auto;
}

/* ★ 分组标题（小字 + 弱色 + 字距，不做成 ALL-CAPS eyebrow） */
.aside-menu :deep(.el-menu-item-group__title) {
  padding: 14px 16px 5px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--ops-faint);
}

.aside-menu :deep(.el-menu-item) {
  height: 36px;
  line-height: 36px;
  font-size: 13px;
  border-radius: 0;
  margin: 0 8px;
  width: calc(100% - 16px);
}

/* ★ 选中态：深侧栏上用「紫底 + 浅紫字」，不用亮色实心块（亮块在深底上很刺眼） */
.aside-menu :deep(.el-menu-item.is-active) {
  background: var(--ops-brand-soft);
  color: var(--ops-brand-ink);
  font-weight: 600;
}

/* ★ 悬停：轻微提亮，不要抢选中态 */
.aside-menu :deep(.el-menu-item:hover) {
  background: rgba(255, 255, 255, 0.05);
}

/* ★ 「待交付」角标：让占位项一眼可辨（功能在后续批次） */
.aside-planned {
  margin-left: auto;
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 10px;
  line-height: 1.5;
  color: var(--ops-faint);
  border: 1px solid var(--ops-line);
}
</style>
