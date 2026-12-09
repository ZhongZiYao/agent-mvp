<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowDown } from '@element-plus/icons-vue'
import { useAuthStore } from '@/store/auth'
import { useKnowledgeStore } from '@/store/knowledge'
import { useTabsStore } from '@/store/tabs'

/**
 * 顶栏 —— <b>品牌名 + 后端状态提示 + 用户下拉</b>。
 *
 * <h3>★ 「后端状态提示」显示的是什么</h3>
 * <p>是<b>知识状态流（SSE）的连接状态</b>，不是「后端进程是否活着」——
 * 后端活着但 SSE 断了，管理员看到的状态就会停在旧值，
 * 所以这个提示必须显示<b>流本身</b>的状态：已连接 / 连接中 / 重连中 / 已断开。</p>
 */
const auth = useAuthStore()
const knowledge = useKnowledgeStore()
const tabs = useTabsStore()
const router = useRouter()

/** Element Plus 的 tag 类型。 */
type TagType = 'primary' | 'success' | 'info' | 'warning' | 'danger'

const statusText = computed(() => {
  switch (knowledge.streamStatus) {
    case 'open':
      return '已连接'
    case 'connecting':
      return '连接中'
    case 'reconnecting':
      return '重连中'
    case 'failed':
      return '已断开'
    case 'closed':
      return '已断开'
    default:
      return '未连接'
  }
})

const statusType = computed<TagType>(() => {
  switch (knowledge.streamStatus) {
    case 'open':
      return 'success'
    case 'connecting':
    case 'reconnecting':
      return 'warning'
    case 'failed':
      return 'danger'
    default:
      return 'info'
  }
})

const statusTitle = computed(() => {
  if (knowledge.streamDetail) {
    return `状态推送：${statusText.value}（${knowledge.streamDetail}）`
  }
  return `状态推送：${statusText.value}`
})

/** 用户下拉菜单命令。 */
async function onCommand(command: string): Promise<void> {
  if (command !== 'logout') {
    return
  }
  await auth.logout()
  // ★ 换人了：知识列表与标签页一起清（别人的数据不能留在界面上）
  knowledge.reset()
  tabs.reset()
  await router.replace('/login')
  ElMessage.success('已退出登录')
}
</script>

<template>
  <header class="app-header">
    <div class="header-left">
      <span class="brand-mark" aria-hidden="true"></span>
      <span class="brand-name">agent-mvp · 知识库管理</span>
    </div>

    <div class="header-right">
      <!-- ★ 后端状态提示：SSE 通道的状态 -->
      <el-tooltip :content="statusTitle" placement="bottom">
        <el-tag class="status-tag" :type="statusType" size="small" effect="plain">
          状态推送：{{ statusText }}
        </el-tag>
      </el-tooltip>

      <el-dropdown trigger="click" @command="onCommand">
        <span class="user-trigger">
          <span class="user-name">{{ auth.user?.nickname || auth.user?.username }}</span>
          <el-tag size="small" effect="plain" :type="auth.isAdmin ? 'warning' : 'info'">
            {{ auth.isAdmin ? '管理员' : '普通用户' }}
          </el-tag>
          <el-icon><ArrowDown /></el-icon>
        </span>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item disabled>
              账号：{{ auth.user?.username }}
            </el-dropdown-item>
            <el-dropdown-item divided command="logout">退出登录</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>
  </header>
</template>

<style scoped>
.app-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: var(--mvp-header-h);
  padding: 0 16px;
  flex: 0 0 auto;
  background: var(--mvp-surface);
  border-bottom: 1px solid var(--mvp-border);
}

.header-left {
  display: flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
}

.brand-mark {
  width: 9px;
  height: 9px;
  border-radius: 3px;
  background: var(--el-color-primary);
  flex: 0 0 auto;
}

.brand-name {
  font-size: 14px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 14px;
  flex: 0 0 auto;
}

.user-trigger {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  outline: none;
}

.user-name {
  font-size: 13px;
  color: var(--mvp-text-dim);
}
</style>
