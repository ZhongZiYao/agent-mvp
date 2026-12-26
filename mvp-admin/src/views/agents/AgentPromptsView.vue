<script setup lang="ts">
/**
 * ★ 站 104 → ★ 站 112（批次 B）：<b>智能体人设</b>页（提示词槽位并入智能体）。
 *
 * <h3>★ 这一页解决的是「改一句话要发版」</h3>
 * <p>提示词本体与运营追加约束都能在这里改 ⇒ 改完<b>新建会话立即生效</b>，
 * 不用改代码、不用发版、不用重启。</p>
 *
 * <p>★ 站 112 的变化：槽位不再是「全局两个」而是<b>每个智能体各有两个</b>
 * （槽位键 = 前缀 + 基础键）⇒ 这一页按路由里的 {@code :id} 取对应智能体的槽位。</p>
 *
 * <p>★ 页面同时给出<b>内置值</b>（代码里的那份）⇒ 能并排看「改了什么」，
 * 也能一键恢复默认 ⇒ 运营改错了不会把系统改坏。</p>
 */
import { onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchAgentPrompts,
  resetAgentPrompt,
  saveAgentPrompt,
} from '@/api/agents'
import type { PromptSlotRow } from '@/api/promptSlots'

const route = useRoute()

/** 当前智能体 id（★ 来自路由 /agents/:id/prompts）。 */
const agentId = ref(String(route.params.id ?? ''))
/** 当前智能体名（★ 用于页面标题）。 */
const agentName = ref('')

const rows = ref<PromptSlotRow[]>([])
const currentKey = ref('')
const draft = ref('')
const loading = ref(false)
const saving = ref(false)
const failed = ref('')
const caliber = ref('')

const current = ref<PromptSlotRow | null>(null)

async function load(): Promise<void> {
  if (!agentId.value) {
    failed.value = '缺少智能体 id'
    return
  }
  loading.value = true
  failed.value = ''
  try {
    const result = await fetchAgentPrompts(agentId.value)
    rows.value = result.rows ?? []
    agentName.value = result.agentName ?? ''
    caliber.value = result.口径 ?? ''
    if (!currentKey.value && rows.value.length) {
      select(rows.value[0])
    }
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

function select(row: PromptSlotRow): void {
  currentKey.value = row.slotKey
  current.value = row
  draft.value = row.content ?? ''
}

async function save(): Promise<void> {
  if (!current.value) {
    return
  }
  saving.value = true
  try {
    await saveAgentPrompt(agentId.value, current.value.slotKey, draft.value)
    ElMessage.success('已保存（★ 对新建会话立即生效）')
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  } finally {
    saving.value = false
  }
}

async function reset(): Promise<void> {
  if (!current.value) {
    return
  }
  try {
    await ElMessageBox.confirm('恢复成代码里的内置值？', '恢复默认', { type: 'warning' })
    await resetAgentPrompt(agentId.value, current.value.slotKey)
    ElMessage.success('已恢复默认')
    await load()
  } catch (e) {
    if (e instanceof Error && e.message) {
      ElMessage.error(e.message)
    }
  }
}

onMounted(load)

// ★ 路由换了智能体（同一页内切换）⇒ 重新取该智能体的槽位
watch(
  () => route.params.id,
  (id) => {
    agentId.value = String(id ?? '')
    currentKey.value = ''
    current.value = null
    void load()
  },
)
</script>

<template>
  <section class="ops">
    <header class="page-head">
      <div>
        <h2 class="page-title">智能体人设{{ agentName ? ` · ${agentName}` : '' }}</h2>
        <p class="page-sub">
          ★ 提示词不再只活在代码里：改完<b>新建会话立即生效</b>，不用发版。
          改动会记在变更审计里。★ 每个智能体有<b>自己的一套槽位</b>（键 = 前缀 + 基础键）。
        </p>
      </div>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="ops-alert" />

    <div class="ops-layout">
      <!-- 槽位列表 -->
      <aside class="panel ops-side">
        <div class="panel-head">
          <h3 class="panel-title">槽位</h3>
        </div>
        <ul class="ops-slot-list">
          <li
            v-for="row in rows"
            :key="row.slotKey"
            class="ops-slot"
            :class="{ active: row.slotKey === currentKey }"
            @click="select(row)"
          >
            <span class="ops-slot-label">{{ row.label }}</span>
            <span class="mono muted">{{ row.slotKey }}</span>
            <span v-if="row.overridden" class="ops-badge">已改</span>
          </li>
        </ul>
        <p class="muted ops-side-note">{{ caliber }}</p>
      </aside>

      <!-- 编辑区 -->
      <div class="panel ops-editor">
        <template v-if="current">
          <div class="panel-head">
            <h3 class="panel-title">{{ current.label }}</h3>
            <div class="toolbar">
              <el-button size="small" @click="reset">恢复默认</el-button>
              <el-button size="small" type="primary" :loading="saving" @click="save">
                保存
              </el-button>
            </div>
          </div>
          <div class="panel-body">
            <p class="ops-meta">
              槽位 <code>{{ current.slotKey }}</code>
              <template v-if="current.overridden">
                ｜★ 已被改过（{{ current.updatedBy }} · {{ current.updateTime }}）
              </template>
              <template v-else>｜当前用的是代码里的内置值</template>
            </p>
            <el-input v-model="draft" type="textarea" :rows="22" class="ops-textarea" />
            <details class="ops-builtin">
              <summary>看内置值（代码里的那份）</summary>
              <pre class="ops-builtin-text">{{ current.builtin || '（这个槽位默认是空的）' }}</pre>
            </details>
          </div>
        </template>
        <div v-else class="empty-state">
          <div class="empty-title">还没有可编辑的槽位</div>
          <div class="empty-hint">数据库未启用时提示词槽位不可用（此时用代码里的内置值）。</div>
        </div>
      </div>
    </div>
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

.ops-layout {
  display: grid;
  grid-template-columns: 260px 1fr;
  gap: 16px;
  align-items: start;
}

.ops-side {
  overflow: hidden;
}

.ops-slot-list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.ops-slot {
  display: flex;
  /* ★ 允许换行：加了前缀后槽位键变长（refund.system.policy.override），
     不换行会把中文标签挤成竖排 */
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 8px;
  padding: 10px 14px;
  border-bottom: 1px solid var(--ops-line-soft);
  cursor: pointer;
  font-size: 12.5px;
}

.ops-slot:hover {
  background: var(--ops-elevated);
}

.ops-slot.active {
  background: var(--ops-brand-soft);
}

.ops-slot-label {
  flex: 1 1 auto;
  min-width: 96px;
  color: var(--ops-ink);
  font-weight: 600;
  white-space: nowrap;
}

.ops-badge {
  font-size: 11px;
  color: var(--ops-warn);
  border: 1px solid var(--ops-warn);
  border-radius: 3px;
  padding: 0 4px;
}

.ops-side-note {
  margin: 10px 14px;
  font-size: 11.5px;
  line-height: 1.6;
}

.ops-meta {
  margin: 0 0 10px;
  font-size: 12px;
  color: var(--ops-slate);
}

.ops-meta code {
  padding: 1px 4px;
  border-radius: 3px;
  background: var(--ops-elevated);
  border: 1px solid var(--ops-line-soft);
}

.ops-textarea :deep(textarea) {
  font-family: var(--ops-mono);
  font-size: 12.5px;
  line-height: 1.7;
}

.ops-builtin {
  margin-top: 12px;
  font-size: 12px;
  color: var(--ops-slate);
}

.ops-builtin-text {
  margin: 8px 0 0;
  padding: 10px 12px;
  background: var(--ops-elevated);
  border: 1px solid var(--ops-line-soft);
  border-radius: var(--ops-radius-sm);
  font-family: var(--ops-mono);
  font-size: 11.5px;
  line-height: 1.6;
  white-space: pre-wrap;
  max-height: 320px;
  overflow: auto;
}
</style>
