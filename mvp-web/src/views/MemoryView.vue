<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { clearAllMemories, deleteMemory, getMemoryConsent, listMemories, setMemoryConsent } from '@/api/memory'
import type { MemoryItem } from '@/api/memory'

/**
 * ★ 站 32 阶段三：<b>「我的长期记忆」面板</b>。
 *
 * <h3>★ 为什么用户要能看到并删除自己的记忆</h3>
 * <p>长期记忆是从用户自己的话里抽出来的，会长期影响他之后的每一次对话。
 * <b>用户看不到、也删不掉它</b>，等于「系统偷偷记着用户说过的话」——
 * 那不是产品该有的形状。</p>
 *
 * <p>⚠️ 这里刻意<b>不用</b> Element Plus 的编程式组件（{@code ElMessage} / {@code ElMessageBox}）：
 * 本项目的前端按需引入只扫模板，编程式调用拿不到样式（mvp-admin 站 31 踩过）。
 * ⇒ 提示就写在面板里，不弹窗。</p>
 */
const props = defineProps<{ open: boolean }>()
const emit = defineEmits<{ (e: 'close'): void }>()

/** 记忆列表。 */
const items = ref<MemoryItem[]>([])
/** 加载中。 */
const loading = ref(false)
/** 错误提示（写在面板里，不弹窗）。 */
const error = ref('')
/** 正在删除的那条（用于禁用它的按钮）。 */
const deletingId = ref('')
/** ★ 站 32 阶段四：记忆开关（关 = 停止写入与注入，但保留数据）。 */
const consentEnabled = ref(true)
/** 正在执行开关/清空动作。 */
const busy = ref(false)

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    items.value = await listMemories()
    const consent = await getMemoryConsent()
    consentEnabled.value = consent.enabled
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
    items.value = []
  } finally {
    loading.value = false
  }
}

/** 开关记忆（暂停 / 恢复）。 */
async function toggleConsent(): Promise<void> {
  busy.value = true
  error.value = ''
  try {
    const next = !consentEnabled.value
    const consent = await setMemoryConsent(next)
    consentEnabled.value = consent.enabled
    await load()
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    busy.value = false
  }
}

/** 清空全部记忆（不可撤销 ⇒ 二次确认）。 */
async function clearAll(): Promise<void> {
  if (!window.confirm('确定要清空系统记住的关于你的全部信息吗？此操作不可撤销。')) {
    return
  }
  busy.value = true
  error.value = ''
  try {
    await clearAllMemories()
    await load()
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    busy.value = false
  }
}

/** 删除一条记忆 —— 删完就地刷新（不做乐观更新：条目少，刷新更简单也更准）。 */
async function remove(id: string): Promise<void> {
  deletingId.value = id
  error.value = ''
  try {
    await deleteMemory(id)
    await load()
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    deletingId.value = ''
  }
}

onMounted(() => {
  if (props.open) {
    void load()
  }
})
</script>

<template>
  <div v-if="open" class="memory-panel" role="dialog" aria-label="我的长期记忆">
    <div class="memory-head">
      <h2 class="memory-title">我的长期记忆</h2>
      <button class="btn btn-ghost btn-icon" type="button" aria-label="关闭" @click="emit('close')">
        ×
      </button>
    </div>

    <p class="memory-hint">
      这些是从你之前的对话里记下来的偏好与约束，<b>会影响之后的每一次对话</b>。
      不想要了就删掉它。
    </p>

    <div class="memory-actions">
      <button class="btn btn-ghost" type="button" :disabled="busy" @click="toggleConsent">
        {{ consentEnabled ? '暂停记忆（保留数据）' : '开启记忆' }}
      </button>
      <button
        class="btn btn-ghost memory-danger"
        type="button"
        :disabled="busy || items.length === 0"
        @click="clearAll"
      >
        清空全部
      </button>
      <span v-if="!consentEnabled" class="memory-off-note">已暂停：系统不再记录也不再使用。</span>
    </div>

    <p v-if="error" class="memory-error">{{ error }}</p>
    <p v-else-if="loading" class="memory-loading">加载中…</p>
    <p v-else-if="items.length === 0" class="memory-empty">
      还没有记下任何长期偏好。<br />
      （说「记住，我只接受电子发票」这类话，多聊几轮就会记下来。）
    </p>

    <ul v-else class="memory-list">
      <li v-for="item in items" :key="item.id" class="memory-item">
        <div class="memory-body">
          <p class="memory-content">{{ item.content }}</p>
          <p class="memory-meta">
            <span class="memory-tag" :class="`tag-${(item.category || 'PREFERENCE').toLowerCase()}`">
              {{ item.categoryLabel || '偏好' }}
            </span>
            <span v-if="item.category === 'IDENTITY'" class="memory-note">（始终注入）</span>
            <span v-if="item.expressedAt">记于 {{ item.expressedAt }}</span>
            <span v-else>来源：{{ item.sourceType }}</span>
          </p>
        </div>
        <button
          class="btn btn-ghost memory-delete"
          type="button"
          :disabled="deletingId === item.id"
          @click="remove(item.id)"
        >
          {{ deletingId === item.id ? '删除中…' : '删除' }}
        </button>
      </li>
    </ul>
  </div>
</template>

<style scoped>
.memory-panel {
  position: fixed;
  right: 16px;
  bottom: 16px;
  z-index: 40;
  width: min(420px, calc(100vw - 32px));
  max-height: min(70vh, 620px);
  overflow: auto;
  padding: 16px;
  border: 1px solid var(--border, #e5e7eb);
  border-radius: 12px;
  background: var(--panel-bg, #fff);
  box-shadow: 0 12px 32px rgba(0, 0, 0, 0.12);
}
.memory-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.memory-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
}
.memory-hint {
  margin: 8px 0 12px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-muted, #6b7280);
}
.memory-error {
  margin: 8px 0;
  font-size: 12px;
  color: #b91c1c;
}
.memory-loading,
.memory-empty {
  margin: 8px 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--text-muted, #6b7280);
}
.memory-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.memory-danger {
  color: #b91c1c;
}
.memory-off-note {
  font-size: 11px;
  color: #b45309;
}
.memory-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.memory-item {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 12px;
  border: 1px solid var(--border, #e5e7eb);
  border-radius: 8px;
}
.memory-body {
  min-width: 0;
}
.memory-content {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  word-break: break-word;
}
.memory-meta {
  margin: 4px 0 0;
  font-size: 11px;
  color: var(--text-muted, #6b7280);
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.memory-tag {
  padding: 1px 6px;
  border-radius: 4px;
  font-size: 10px;
  line-height: 1.6;
  border: 1px solid transparent;
}
.tag-identity {
  background: #eef2ff;
  color: #4338ca;
  border-color: #c7d2fe;
}
.tag-preference {
  background: #f0fdf4;
  color: #15803d;
  border-color: #bbf7d0;
}
.tag-constraint {
  background: #fff7ed;
  color: #c2410c;
  border-color: #fed7aa;
}
.memory-note {
  font-size: 10px;
}
.memory-delete {
  flex: none;
  font-size: 12px;
}
</style>
