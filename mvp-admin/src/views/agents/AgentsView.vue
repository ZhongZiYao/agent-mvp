<script setup lang="ts">
/**
 * ★ 站 112（批次 B）：<b>智能体管理</b>页。
 *
 * <h3>★ 这一页管的是「系统以什么身份说话」</h3>
 * <p>每个智能体 = 一套独立的人设（两个提示词槽位）+ 一个「是否被新会话采用」的开关。
 * ⇒ 激活一个 ⇒ <b>新建会话立即</b>用它的槽位（不用发版）。</p>
 *
 * <p>★ 为什么槽位要按智能体分：原先只有<b>全局两个</b>槽位，
 * 改一次就是改整个系统的说话方式 ⇒ 想给「退款助手」单独一套，只能不停加槽位键，键会爆炸。
 * ⇒ 现在键 = <b>前缀 + 基础键</b>（{@code refund.} + {@code system.core}）。</p>
 */
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  activateAgent,
  createAgent,
  deleteAgent,
  fetchAgents,
  updateAgent,
  type AgentRow,
} from '@/api/agents'

const router = useRouter()

const rows = ref<AgentRow[]>([])
const activeId = ref('')
const loading = ref(false)
const failed = ref('')
const caliber = ref('')

const dialogOpen = ref(false)
const saving = ref(false)
const editing = ref<AgentRow | null>(null)
const draft = ref({ name: '', description: '', promptPrefix: '' })

async function load(): Promise<void> {
  loading.value = true
  failed.value = ''
  try {
    const result = await fetchAgents()
    rows.value = result.rows ?? []
    activeId.value = result.activeId ?? ''
    caliber.value = result.口径 ?? ''
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

function openCreate(): void {
  editing.value = null
  draft.value = { name: '', description: '', promptPrefix: '' }
  dialogOpen.value = true
}

function openEdit(row: AgentRow): void {
  editing.value = row
  draft.value = {
    name: row.name,
    description: row.description ?? '',
    // ★ 前缀创建后不可改 ⇒ 编辑时不带它
    promptPrefix: row.promptPrefix ?? '',
  }
  dialogOpen.value = true
}

async function save(): Promise<void> {
  if (!draft.value.name.trim()) {
    ElMessage.warning('名称不能为空')
    return
  }
  saving.value = true
  try {
    if (editing.value) {
      await updateAgent(editing.value.id, {
        name: draft.value.name.trim(),
        description: draft.value.description,
      })
      ElMessage.success('已保存')
    } else {
      await createAgent({
        name: draft.value.name.trim(),
        description: draft.value.description,
        promptPrefix: draft.value.promptPrefix,
      })
      ElMessage.success('已新建（★ 还要「激活」才会被新会话采用）')
    }
    dialogOpen.value = false
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  } finally {
    saving.value = false
  }
}

async function activate(row: AgentRow): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `激活「${row.name}」？★ 激活后【新建会话】立即用这套人设，已有会话不受影响。`,
      '激活智能体',
      { type: 'warning' },
    )
    await activateAgent(row.id)
    ElMessage.success('已激活（★ 对新建会话立即生效）')
    await load()
  } catch (e) {
    if (e instanceof Error && e.message) {
      ElMessage.error(e.message)
    }
  }
}

async function remove(row: AgentRow): Promise<void> {
  try {
    await ElMessageBox.confirm(`删除智能体「${row.name}」？`, '删除', { type: 'warning' })
    await deleteAgent(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    if (e instanceof Error && e.message) {
      ElMessage.error(e.message)
    }
  }
}

function openPrompts(row: AgentRow): void {
  void router.push(`/agents/${encodeURIComponent(row.id)}/prompts`)
}

/**
 * ★ el-table 的插槽行类型是宽松的 {@code DefaultRow}（Record），
 * 而这里的处理函数要的是 {@code AgentRow} ⇒ 统一在这里做一次窄化。
 */
function asAgent(row: unknown): AgentRow {
  return row as AgentRow
}

onMounted(load)
</script>

<template>
  <section class="agents">
    <header class="page-head">
      <div>
        <h2 class="page-title">智能体管理</h2>
        <p class="page-sub">
          每个智能体 = 一套独立的人设（提示词槽位）+ 一个「是否被新会话采用」的开关。
          ★ 激活后<b>新建会话立即</b>用它的槽位，不用发版。
          <span v-if="caliber"> {{ caliber }}</span>
        </p>
      </div>
      <div class="toolbar">
        <el-button size="small" @click="load">刷新</el-button>
        <el-button size="small" type="primary" @click="openCreate">新建智能体</el-button>
      </div>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="agents-alert" />

    <div class="panel">
      <el-table :data="rows" v-loading="loading" size="small" empty-text="还没有智能体">
        <el-table-column label="名称" min-width="160">
          <template #default="{ row }">
            <span class="agent-name">{{ row.name }}</span>
            <span v-if="row.active" class="agent-active">生效中</span>
          </template>
        </el-table-column>
        <el-table-column label="描述" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">{{ row.description || '—' }}</template>
        </el-table-column>
        <el-table-column label="槽位前缀" width="150">
          <template #default="{ row }">
            <span class="mono muted">{{ row.promptPrefix || '（默认）' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="更新时间" width="150">
          <template #default="{ row }">
            <span class="mono muted">{{ row.updateTime || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="250" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openPrompts(asAgent(row))">人设</el-button>
            <el-button v-if="!row.active" link type="success" @click="activate(asAgent(row))">激活</el-button>
            <el-button link @click="openEdit(asAgent(row))">编辑</el-button>
            <el-button link type="danger" @click="remove(asAgent(row))">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="dialogOpen" :title="editing ? '编辑智能体' : '新建智能体'" width="520px">
      <el-form label-width="92px">
        <el-form-item label="名称">
          <el-input v-model="draft.name" placeholder="例如：退款助手" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="draft.description" placeholder="这个智能体负责什么" />
        </el-form-item>
        <el-form-item label="槽位前缀">
          <el-input
            v-model="draft.promptPrefix"
            :disabled="!!editing"
            placeholder="例如 refund.（留空 = 默认智能体）"
          />
          <p class="muted agents-hint">
            ★ 槽位键 = 前缀 + 基础键（refund. + system.core = refund.system.core）。
            <template v-if="editing">★ 前缀创建后不可改（改了等于换一套槽位）。</template>
          </p>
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
.agents {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.agents-alert {
  margin: 0;
}

.agent-name {
  font-weight: 600;
  color: var(--ops-ink);
}

/* 「生效中」：用状态点的语言（紫 = 当前在用），不用彩色徽章 */
.agent-active {
  margin-left: 8px;
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 11px;
  color: var(--ops-brand-ink);
  background: var(--ops-brand-soft);
}

.agents-hint {
  margin: 4px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
}
</style>
