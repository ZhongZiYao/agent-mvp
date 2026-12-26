<script setup lang="ts">
/**
 * ★ 站 106：<b>意图规则</b>管理面。
 *
 * <p>意图原本是【代码里的规则】⇒ 运营改不动。现在规则进库、可维护。</p>
 *
 * <p>★ 页面顶部明确写着：规则<b>尚未接进判定链路</b> ⇒ 改这里不会立刻改变对话行为。
 * （宁可把话说透，也不要让人以为「改了就好了」。）</p>
 */
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  deleteIntentRule,
  fetchIntentRules,
  saveIntentRule,
  type IntentRuleRow,
} from '@/api/intentRules'
import { fmtTime } from '@/views/knowledge/format'

const rows = ref<IntentRuleRow[]>([])
const loading = ref(false)
const failed = ref('')
const caliber = ref('')

const dialogOpen = ref(false)
const saving = ref(false)
const draft = reactive({ intent: '', keywords: '', category: '', enabled: true })

async function load(): Promise<void> {
  loading.value = true
  failed.value = ''
  try {
    const result = await fetchIntentRules()
    rows.value = result.rows ?? []
    caliber.value = result.口径 ?? ''
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

function openCreate(): void {
  draft.intent = ''
  draft.keywords = ''
  draft.category = ''
  draft.enabled = true
  dialogOpen.value = true
}

function openEdit(row: IntentRuleRow): void {
  draft.intent = row.intent
  draft.keywords = row.keywords ?? ''
  draft.category = row.category ?? ''
  draft.enabled = row.enabled === 1
  dialogOpen.value = true
}

async function save(): Promise<void> {
  if (!draft.intent.trim()) {
    ElMessage.warning('意图名不能为空')
    return
  }
  saving.value = true
  try {
    await saveIntentRule({
      intent: draft.intent.trim(),
      keywords: draft.keywords,
      category: draft.category,
      enabled: draft.enabled,
    })
    ElMessage.success('规则已保存')
    dialogOpen.value = false
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  } finally {
    saving.value = false
  }
}

async function remove(row: IntentRuleRow): Promise<void> {
  try {
    await ElMessageBox.confirm(`删除规则「${row.intent}」？`, '删除规则', { type: 'warning' })
    await deleteIntentRule(row.intent)
    ElMessage.success('规则已删除')
    await load()
  } catch (e) {
    if (e instanceof Error && e.message) {
      ElMessage.error(e.message)
    }
  }
}

function asRow(row: unknown): IntentRuleRow {
  return row as IntentRuleRow
}

onMounted(load)
</script>

<template>
  <section class="ops">
    <header class="page-head">
      <div>
        <h2 class="page-title">意图树配置</h2>
        <p class="page-sub">
          意图原本写在代码里 ⇒ 运营改不动。现在规则进库、可维护。
        </p>
      </div>
      <el-button type="primary" @click="openCreate">新建规则</el-button>
    </header>

    <el-alert
      type="warning"
      :closable="false"
      :title="caliber || '★ 规则表尚未接进意图判定链路 ⇒ 改这里不会立刻改变对话行为'"
      class="ops-alert"
    />
    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="ops-alert" />

    <div class="panel">
      <el-table :data="rows" v-loading="loading" size="small" empty-text="还没有规则">
        <el-table-column label="意图" width="140">
          <template #default="{ row }">
            <span class="op">{{ asRow(row).intent }}</span>
          </template>
        </el-table-column>
        <el-table-column label="关键词" min-width="240">
          <template #default="{ row }">
            <span class="muted">{{ asRow(row).keywords || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="分类" width="120">
          <template #default="{ row }">{{ asRow(row).category || '—' }}</template>
        </el-table-column>
        <el-table-column label="启用" width="80">
          <template #default="{ row }">
            <span :class="asRow(row).enabled === 1 ? 'on' : 'off'">
              {{ asRow(row).enabled === 1 ? '启用' : '停用' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="更新" width="120">
          <template #default="{ row }">
            <span class="mono muted">{{ fmtTime(asRow(row).updateTime) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(asRow(row))">编辑</el-button>
            <el-button link type="danger" @click="remove(asRow(row))">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="dialogOpen" title="意图规则" width="460px">
      <el-form label-width="80px">
        <el-form-item label="意图">
          <el-input v-model="draft.intent" placeholder="例如：refund" />
        </el-form-item>
        <el-form-item label="关键词">
          <el-input v-model="draft.keywords" placeholder="逗号分隔，例如：退款,退货,退单" />
        </el-form-item>
        <el-form-item label="分类">
          <el-input v-model="draft.category" placeholder="例如：refund" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="draft.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogOpen = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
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

.op {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ops-brand-ink);
}

.on {
  color: var(--ops-good);
  font-size: 12px;
}

.off {
  color: var(--ops-faint);
  font-size: 12px;
}
</style>
