<script setup lang="ts">
/**
 * ★ 站 104：<b>提示词槽位</b>管理页。
 *
 * <h3>★ 这一页解决的是「改一句话要发版」</h3>
 * <p>提示词本体与运营追加约束都能在这里改 ⇒ 改完<b>新建会话立即生效</b>，
 * 不用改代码、不用发版、不用重启。</p>
 *
 * <p>★ 页面同时给出<b>内置值</b>（代码里的那份）⇒ 能并排看「改了什么」，
 * 也能一键恢复默认 ⇒ 运营改错了不会把系统改坏。</p>
 */
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchPromptSlots,
  resetPromptSlot,
  savePromptSlot,
  type PromptSlotRow,
} from '@/api/promptSlots'

const rows = ref<PromptSlotRow[]>([])
const currentKey = ref('')
const draft = ref('')
const loading = ref(false)
const saving = ref(false)
const failed = ref('')
const caliber = ref('')

const current = ref<PromptSlotRow | null>(null)

async function load(): Promise<void> {
  loading.value = true
  failed.value = ''
  try {
    const result = await fetchPromptSlots()
    rows.value = result.rows ?? []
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
    await savePromptSlot(current.value.slotKey, draft.value)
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
    await resetPromptSlot(current.value.slotKey)
    ElMessage.success('已恢复默认')
    await load()
  } catch (e) {
    if (e instanceof Error && e.message) {
      ElMessage.error(e.message)
    }
  }
}

onMounted(load)
</script>

<template>
  <section class="ops">
    <header class="page-head">
      <div>
        <h2 class="page-title">提示词槽位</h2>
        <p class="page-sub">
          ★ 提示词不再只活在代码里：改完<b>新建会话立即生效</b>，不用发版。
          改动会记在变更审计里。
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
  align-items: center;
  gap: 8px;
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
  flex: 1;
  color: var(--ops-ink);
  font-weight: 600;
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
