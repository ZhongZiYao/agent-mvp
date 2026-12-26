<script setup lang="ts">
/**
 * ★ 站 101：<b>会话与消息</b>（管理员视角，跨用户）。
 *
 * <h3>★ 它回答运营最常问的那个问题</h3>
 * <p>「用户到底聊了什么？」⇒ 现在只能进库看 ⇒ 这一页把
 * {@code cs_session} / {@code cs_message} 摆到台面上。</p>
 *
 * <p>★ 正文可能是<b>用户原文</b>（含个人信息）⇒ 页面明确提示，
 * 且后端把超长正文截断（{@code truncated} 标记）。</p>
 */
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  fetchAdminMessages,
  fetchAdminSessions,
  type AdminMessageRow,
  type AdminSessionRow,
} from '@/api/adminOps'
import { fmtTime } from '@/views/knowledge/format'

const rows = ref<AdminSessionRow[]>([])
const total = ref(0)
const offset = ref(0)
const limit = 20
const keyword = ref('')
const loading = ref(false)
const failed = ref('')
const caliber = ref('')

/** 消息抽屉。 */
const drawerOpen = ref(false)
const drawerSession = ref<AdminSessionRow | null>(null)
const messages = ref<AdminMessageRow[]>([])
const messagesTotal = ref(0)
const messagesLoading = ref(false)

async function load(): Promise<void> {
  loading.value = true
  failed.value = ''
  try {
    const page = await fetchAdminSessions(limit, offset.value, keyword.value)
    rows.value = page.rows ?? []
    total.value = page.total ?? 0
    caliber.value = page.口径 ?? ''
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function search(): void {
  offset.value = 0
  void load()
}

function onPage(page: number): void {
  offset.value = (page - 1) * limit
  void load()
}

async function openMessages(row: AdminSessionRow): Promise<void> {
  drawerSession.value = row
  drawerOpen.value = true
  messagesLoading.value = true
  try {
    const page = await fetchAdminMessages(row.sessionId, 100, 0)
    messages.value = page.rows ?? []
    messagesTotal.value = page.total ?? 0
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
    messages.value = []
  } finally {
    messagesLoading.value = false
  }
}

function asRow(row: unknown): AdminSessionRow {
  return row as AdminSessionRow
}

function asMessage(row: unknown): AdminMessageRow {
  return row as AdminMessageRow
}

onMounted(load)
</script>

<template>
  <section class="ops">
    <header class="page-head">
      <div>
        <h2 class="page-title">会话与消息</h2>
        <p class="page-sub">
          跨用户看所有会话与消息。★ <b>正文是用户原文，可能含个人信息</b>，
          超长正文会被截断；页面只用于排障与体验抽查。
        </p>
      </div>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="ops-alert" />

    <div class="toolbar ops-toolbar">
      <el-input
        v-model="keyword"
        placeholder="按会话号 / 用户 / 标题过滤"
        clearable
        class="ops-search"
        @keyup.enter="search"
        @clear="search"
      />
      <el-button @click="search">查询</el-button>
      <span class="muted ops-caliber">{{ caliber }}</span>
    </div>

    <div class="panel">
      <el-table :data="rows" v-loading="loading" size="small" empty-text="还没有会话">
        <el-table-column label="会话" min-width="200">
          <template #default="{ row }">
            <div class="row-title">{{ asRow(row).title || '（无标题）' }}</div>
            <div class="mono muted">{{ asRow(row).sessionId }}</div>
          </template>
        </el-table-column>
        <el-table-column label="用户" width="150">
          <template #default="{ row }">
            <span class="mono">{{ asRow(row).userId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="渠道" width="90">
          <template #default="{ row }">{{ asRow(row).channel || '—' }}</template>
        </el-table-column>
        <el-table-column label="轮次" width="80">
          <template #default="{ row }">
            <span class="mono">{{ asRow(row).turns }}</span>
          </template>
        </el-table-column>
        <el-table-column label="消息" width="80">
          <template #default="{ row }">
            <span class="mono muted">{{ asRow(row).messages }}</span>
          </template>
        </el-table-column>
        <el-table-column label="最后活跃" width="120">
          <template #default="{ row }">
            <span class="mono muted">{{ fmtTime(asRow(row).updateTime) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button link type="primary" @click="openMessages(asRow(row))">看消息</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="ops-pager">
        <el-button size="small" :disabled="offset === 0" @click="onPage(Math.max(1, offset / limit))">
          上一页
        </el-button>
        <span class="mono muted ops-count">
          {{ rows.length ? offset + 1 : 0 }} - {{ offset + rows.length }} / {{ total }}
        </span>
        <el-button
          size="small"
          :disabled="offset + rows.length >= total"
          @click="onPage(offset / limit + 2)"
        >
          下一页
        </el-button>
      </div>
    </div>

    <!-- ── 消息抽屉 ─────────────────────────────────────────────── -->
    <el-drawer v-model="drawerOpen" size="640px" title="会话消息">
      <template v-if="drawerSession">
        <div class="ops-meta">
          <span class="muted">会话</span>
          <span class="mono">{{ drawerSession.sessionId }}</span>
          <span class="muted">用户</span>
          <span class="mono">{{ drawerSession.userId }}</span>
          <span class="muted">消息</span>
          <span class="mono">{{ messagesTotal }}</span>
        </div>

        <div v-if="!messages.length && !messagesLoading" class="empty-state">
          <div class="empty-title">这个会话还没有消息</div>
          <div class="empty-hint">可能还在进行中，或消息未落库。</div>
        </div>

        <ul v-else class="msg-list">
          <li v-for="msg in messages" :key="msg.messageId" class="msg-item" :class="msg.role">
            <div class="msg-head">
              <span class="msg-role">{{ msg.role === 'USER' ? '用户' : '助手' }}</span>
              <span class="mono muted">{{ fmtTime(msg.createTime) }}</span>
              <span v-if="msg.truncated" class="muted">已截断</span>
            </div>
            <pre class="msg-body">{{ asMessage(msg).content }}</pre>
          </li>
        </ul>
      </template>
    </el-drawer>
  </section>
</template>

<style scoped>
.ops {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.ops-alert {
  margin: 0;
}

.ops-toolbar {
  margin-bottom: -4px;
}

.ops-search {
  width: 320px;
  max-width: 100%;
}

.ops-caliber {
  font-size: 12px;
}

.row-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--ops-ink);
}

.ops-pager {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 16px;
  border-top: 1px solid var(--ops-line-soft);
}

.ops-count {
  font-size: 12px;
}

.ops-meta {
  display: grid;
  grid-template-columns: 48px 1fr;
  gap: 4px 12px;
  font-size: 12.5px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--ops-line-soft);
  margin-bottom: 12px;
}

.msg-list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.msg-item {
  padding: 10px 0;
  border-bottom: 1px solid var(--ops-line-soft);
}

.msg-head {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12px;
}

.msg-role {
  font-weight: 600;
  color: var(--ops-brand-ink);
}

.msg-item.ASSISTANT .msg-role {
  color: var(--ops-slate);
}

.msg-body {
  margin: 6px 0 0;
  font-family: var(--ops-font);
  font-size: 12.5px;
  line-height: 1.65;
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--ops-ink);
}
</style>
