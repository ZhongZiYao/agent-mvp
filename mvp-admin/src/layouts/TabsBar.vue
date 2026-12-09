<script setup lang="ts">
import { useRouter } from 'vue-router'
import { useTabsStore } from '@/store/tabs'

/**
 * 标签页栏 —— <b>已访问路由的投影</b>。
 *
 * <h3>★ 状态只存在一处</h3>
 * <p>标签页本身不存任何业务状态，只是「去过的路由」的列表：
 * 路由一变就开页（{@code MainLayout} 里的 watch），关闭就跳到相邻页。
 * <b>不存状态 ⇒ 不会出现「标签页显示的是旧的、页面内容是新的」这种对不上的情况。</b></p>
 *
 * <h3>★ 关闭标签后的落点</h3>
 * <p>关掉当前激活标签 ⇒ 跳到<b>右边</b>相邻标签；右边没有就跳左边；
 * 都没有就停在空态（不会跳到登录页 —— 那是守卫的事）。</p>
 */
const tabs = useTabsStore()
const router = useRouter()

/**
 * 点击标签。
 *
 * <p>参数用 {@code unknown} 再收窄：Element Plus 的事件参数类型
 * （{@code TabsPaneContext}）在版本间会变，
 * <b>写成宽类型比写死窄类型更耐升级</b>。</p>
 */
function onTabClick(pane: unknown): void {
  const context = pane as { props?: { name?: string | number }; paneName?: string | number } | undefined
  const name = context?.props?.name ?? context?.paneName
  if (typeof name === 'string') {
    void router.push(name)
  }
}

/** 关闭标签。 */
function onTabRemove(name: unknown): void {
  if (typeof name !== 'string') {
    return
  }
  const next = tabs.closeTab(name)
  if (next) {
    void router.push(next)
  }
}
</script>

<template>
  <div class="tabs-bar">
    <el-tabs
      class="tabs"
      type="card"
      :model-value="tabs.activeKey"
      @tab-click="onTabClick"
      @tab-remove="onTabRemove"
    >
      <el-tab-pane
        v-for="tab in tabs.tabs"
        :key="tab.key"
        :label="tab.title"
        :name="tab.key"
        closable
      />
    </el-tabs>
  </div>
</template>

<style scoped>
.tabs-bar {
  flex: 0 0 auto;
  background: var(--mvp-surface);
  border-bottom: 1px solid var(--mvp-border);
  padding: 0 8px;
  overflow: hidden;
}

.tabs {
  --el-tabs-header-height: 38px;
}

.tabs :deep(.el-tabs__header) {
  margin: 0;
  border-bottom: none;
}

.tabs :deep(.el-tabs__nav-wrap::after) {
  display: none;
}
</style>
