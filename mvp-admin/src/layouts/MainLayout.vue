<script setup lang="ts">
import { computed, watch } from 'vue'
import { useRoute } from 'vue-router'
import {
  Aim,
  ChatDotRound,
  Clock,
  Collection,
  Connection,
  DataAnalysis,
  EditPen,
  Files,
  Setting,
  Tickets,
  User,
} from '@element-plus/icons-vue'
import AppBreadcrumb from './AppBreadcrumb.vue'
import AppHeader from './AppHeader.vue'
import TabsBar from './TabsBar.vue'
import ForbiddenView from '@/views/ForbiddenView.vue'
// ★ 站 98：哪些页面要管理员（纯函数，可单测）⇒ 不再只管知识库
import { isAdminOnlyPath } from '@/views/users/access'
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
 * <p>「不是管理员」时<b>左侧不渲染「知识库」入口</b>（别给普通用户看入口），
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

      <!-- ★ 站 100：导航按「运营 / 知识 / 系统」分组
           （分组是为了回答「我现在在管哪一类东西」，不是为了装饰） -->
      <el-menu class="aside-menu" :default-active="route.path" router>
        <el-menu-item-group v-if="auth.isAdmin" title="运营">
          <el-menu-item index="/dashboard">
            <el-icon><DataAnalysis /></el-icon>
            <span>管理看板</span>
          </el-menu-item>
          <el-menu-item index="/changes">
            <el-icon><Clock /></el-icon>
            <span>变更审计</span>
          </el-menu-item>
          <!-- ★ 站 101：运营视角的对话数据（跨用户） -->
          <el-menu-item index="/conversations">
            <el-icon><ChatDotRound /></el-icon>
            <span>会话与消息</span>
          </el-menu-item>
          <el-menu-item index="/dialog-audit">
            <el-icon><Clock /></el-icon>
            <span>对话审计</span>
          </el-menu-item>
        </el-menu-item-group>

        <el-menu-item-group v-if="auth.isAdmin" title="知识">
          <el-menu-item index="/knowledge">
            <el-icon><Collection /></el-icon>
            <span>知识库</span>
          </el-menu-item>
          <el-menu-item index="/chunks">
            <el-icon><Files /></el-icon>
            <span>块纠错</span>
          </el-menu-item>
          <!-- ★ 站 103：知识运营闭环 -->
          <el-menu-item index="/knowledge-ops">
            <el-icon><Collection /></el-icon>
            <span>知识运营</span>
          </el-menu-item>
          <!-- ★ 站 104：提示词槽位（改提示词不用发版） -->
          <el-menu-item index="/prompts">
            <el-icon><EditPen /></el-icon>
            <span>提示词槽位</span>
          </el-menu-item>
          <!-- ★ 站 105：系统总览（只读 + 脱敏） -->
          <el-menu-item index="/system">
            <el-icon><Setting /></el-icon>
            <span>系统总览</span>
          </el-menu-item>
          <!-- ★ 站 106：意图规则 -->
          <el-menu-item index="/intent-rules">
            <el-icon><Aim /></el-icon>
            <span>意图规则</span>
          </el-menu-item>
          <!-- ★ 站 107：链路追踪 -->
          <el-menu-item index="/traces">
            <el-icon><Connection /></el-icon>
            <span>链路追踪</span>
          </el-menu-item>
          <!-- ★ 站 108：示例问题 + 查询词映射 -->
          <el-menu-item index="/admin-config">
            <el-icon><Tickets /></el-icon>
            <span>示例与映射</span>
          </el-menu-item>
        </el-menu-item-group>

        <el-menu-item-group v-if="auth.isAdmin" title="系统">
          <el-menu-item index="/users">
            <el-icon><User /></el-icon>
            <span>账号与角色</span>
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

.layout-aside {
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

/* ★ 站 100：分组标题（小字 + 弱色 + 字距，不做成 ALL-CAPS eyebrow） */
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

.aside-menu :deep(.el-menu-item.is-active) {
  background: var(--ops-brand-soft);
  color: var(--ops-brand-ink);
  font-weight: 600;
}
</style>
