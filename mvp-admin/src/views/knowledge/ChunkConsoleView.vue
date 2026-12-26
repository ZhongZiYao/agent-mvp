<script setup lang="ts">
/**
 * ★ 站 100：<b>块纠错台</b>（知识域的人工纠错面）。
 *
 * <h3>★ 这一页解决什么</h3>
 * <p>知识库原本是「上传 → 自动切块 → 只读产物」：运营发现「这一块抽错了」
 * 只能提研发单 ⇒ 知识库在生产上等于<b>不可运营</b>。</p>
 *
 * <p>这一页让运营能<b>改 / 停 / 加 / 删</b>单个块，
 * 并且每一次改动都<b>留痕可回滚</b>（块变更日志 + 带字段级 diff 的变更审计）。</p>
 *
 * <h3>★ 三条纪律（与后端一一对应）</h3>
 * <ol>
 *   <li><b>停用的块不进召回</b> ⇒ 界面上必须写清楚（否则运营会以为「还在生效」）；</li>
 *   <li><b>改块会同步重建该文档的索引</b>（正文改了，向量文本必须跟着改）；</li>
 *   <li><b>删除不可恢复</b> ⇒ 但块变更日志里留着改前正文，可人工找回。</li>
 * </ol>
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { batchSetChunksEnabled, listDocuments } from '@/api/knowledge'
import {
  createChunk,
  deleteChunk,
  fetchChunkLogs,
  fetchChunks,
  setChunkEnabled,
  updateChunk,
  type ChunkLogRow,
  type ChunkRow,
} from '@/api/chunks'
import type { KnowledgeDocumentVO } from '@/types/api'
import { enabledHint, fmtTime, operationLabel, summarize } from './format'
import { useRoute } from 'vue-router'

const documents = ref<KnowledgeDocumentVO[]>([])
const currentDocId = ref('')

/**
 * ★ 站 110（批次 A）：<b>路由带 docId ⇒ 直接定位到那个文档</b>。
 *
 * <p>块纠错现在是「知识库管理 › 文档 › 块」的一层（{@code /knowledge/:docId/chunks}），
 * 而不是一个游离的独立页 ⇒ 从知识库点进来时不用再选一次文档。</p>
 */
const route = useRoute()
const routeDocId = computed(() => {
  const raw = route.params.docId
  return typeof raw === 'string' ? raw : ''
})
const chunks = ref<ChunkRow[]>([])
const logs = ref<ChunkLogRow[]>([])
const loading = ref(false)
const failed = ref('')

/** 抽屉状态：编辑哪个块（空 = 新增）。 */
const drawerOpen = ref(false)
const drawerMode = ref<'edit' | 'create'>('edit')
const draft = reactive({ id: 0, title: '', content: '', category: '' })
const saving = ref(false)

/** ★ 站 102：批量选择的块（批量启停用）。 */
const selected = ref<ChunkRow[]>([])

const currentDoc = computed(() =>
  documents.value.find((doc) => doc.docId === currentDocId.value) ?? null,
)

const enabledCount = computed(() => chunks.value.filter((chunk) => chunk.enabled === 1).length)
const disabledCount = computed(() => chunks.value.length - enabledCount.value)

async function loadDocuments(): Promise<void> {
  try {
    documents.value = await listDocuments(100)
    if (!currentDocId.value && documents.value.length > 0) {
      currentDocId.value =
        routeDocId.value || (documents.value[0] ? documents.value[0].docId : '')
    }
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  }
}

async function loadChunks(): Promise<void> {
  if (!currentDocId.value) {
    chunks.value = []
    return
  }
  loading.value = true
  failed.value = ''
  try {
    chunks.value = await fetchChunks(currentDocId.value)
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
    chunks.value = []
  } finally {
    loading.value = false
  }
}

async function loadLogs(): Promise<void> {
  if (!currentDocId.value) {
    logs.value = []
    return
  }
  try {
    logs.value = (await fetchChunkLogs(currentDocId.value, 50, 0)).rows ?? []
  } catch {
    logs.value = []
  }
}

async function reload(): Promise<void> {
  await Promise.all([loadChunks(), loadLogs()])
}

watch(currentDocId, () => {
  void reload()
})

onMounted(async () => {
  await loadDocuments()
  await reload()
})

/** 打开抽屉（edit = 改已有块，create = 新增块）。 */
function openDrawer(mode: 'edit' | 'create', chunk?: ChunkRow): void {
  drawerMode.value = mode
  if (mode === 'edit' && chunk) {
    draft.id = chunk.id
    draft.title = chunk.title ?? ''
    draft.content = chunk.content ?? ''
    draft.category = chunk.category ?? ''
  } else {
    draft.id = 0
    draft.title = ''
    draft.content = ''
    draft.category = ''
  }
  drawerOpen.value = true
}

/** 保存块（新增或修改）。 */
async function save(): Promise<void> {
  if (!draft.content.trim()) {
    ElMessage.warning('块内容不能为空')
    return
  }
  saving.value = true
  try {
    if (drawerMode.value === 'create') {
      await createChunk(currentDocId.value, {
        title: draft.title,
        content: draft.content,
        category: draft.category,
      })
      ElMessage.success('块已新增，索引已重建')
    } else {
      await updateChunk(draft.id, {
        title: draft.title,
        content: draft.content,
        category: draft.category,
      })
      ElMessage.success('块已保存，索引已重建')
    }
    drawerOpen.value = false
    await reload()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  } finally {
    saving.value = false
  }
}

/** ★ 站 102：批量启停（★ 逐块记日志与审计）。 */
async function batchEnable(value: boolean): Promise<void> {
  const ids = selected.value.map((row) => row.id)
  if (!ids.length) {
    ElMessage.warning('先勾选要操作的块')
    return
  }
  try {
    const result = await batchSetChunksEnabled(ids, value)
    ElMessage.success(`${value ? '启用' : '停用'}了 ${result.affected ?? ids.length} 个块`)
    selected.value = []
    await reload()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

/** 启停一个块。 */
async function toggleEnabled(row: ChunkRow, value: boolean): Promise<void> {
  try {
    await setChunkEnabled(row.id, value)
    ElMessage.success(value ? '块已启用' : '块已停用（不再进入召回）')
    await reload()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
    await loadChunks()
  }
}

/** 删一个块。 */
async function removeChunk(row: ChunkRow): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确定删除第 ${row.chunkIndex + 1} 块？★ 不可恢复（块变更日志里会留一份改前正文）。`,
      '删除块',
      { type: 'warning' },
    )
  } catch {
    return
  }
  try {
    await deleteChunk(row.id)
    ElMessage.success('块已删除')
    await reload()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

/** 表格插槽里的 row 是 Element Plus 的 DefaultRow ⇒ 收口在一处断言。 */
function asChunk(row: unknown): ChunkRow {
  return row as ChunkRow
}
</script>

<template>
  <section class="chunks">
    <header class="page-head">
      <div>
        <h2 class="page-title">块纠错</h2>
        <p class="page-sub">
          知识库里每一块都可以单独改。★ 改完会立刻重建该文档的索引；
          <b>停用的块不再进入召回结果</b>（政策写错了先停用，比删掉安全）。
        </p>
      </div>
      <div class="toolbar">
        <el-select
          v-model="currentDocId"
          placeholder="选一个文档"
          class="doc-select"
          filterable
        >
          <el-option
            v-for="doc in documents"
            :key="doc.docId"
            :label="doc.docName"
            :value="doc.docId"
          />
        </el-select>
        <el-button type="primary" :disabled="!currentDocId" @click="openDrawer('create')">
          新增块
        </el-button>
      </div>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="chunks-alert" />

    <div class="metrics chunks-metrics">
      <div class="metric">
        <div class="metric-label">块总数</div>
        <div class="metric-value">{{ chunks.length }}</div>
        <div class="metric-note">{{ currentDoc ? currentDoc.docName : '未选文档' }}</div>
      </div>
      <div class="metric">
        <div class="metric-label">启用中</div>
        <div class="metric-value">{{ enabledCount }}</div>
        <div class="metric-note">进入召回结果</div>
      </div>
      <div class="metric">
        <div class="metric-label">已停用</div>
        <div class="metric-value">{{ disabledCount }}</div>
        <div class="metric-note">不进入召回结果</div>
      </div>
      <div class="metric">
        <div class="metric-label">人工改动</div>
        <div class="metric-value">{{ logs.length }}</div>
        <div class="metric-note">本文件的块变更记录</div>
      </div>
    </div>

    <div class="panel chunks-panel">
      <div class="panel-head">
        <h3 class="panel-title">块列表</h3>
        <span class="muted">序号即原文顺序；删除会留下序号空档，但不影响顺序。</span>
        <el-button size="small" :disabled="!selected.length" @click="batchEnable(true)">
          启用选中
        </el-button>
        <el-button size="small" :disabled="!selected.length" @click="batchEnable(false)">
          停用选中
        </el-button>
      </div>

      <el-table
          :data="chunks"
          v-loading="loading"
          size="small"
          row-key="id"
          empty-text="这个文档还没有块"
          @selection-change="(rows: unknown[]) => (selected = rows as ChunkRow[])"
        >
          <el-table-column type="selection" width="42" />
        <el-table-column label="#" width="56">
          <template #default="{ row }">
            <span class="mono muted">{{ asChunk(row).chunkIndex + 1 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="内容" min-width="240">
          <template #default="{ row }">
            <div class="chunk-title">
              {{ asChunk(row).title || '（无标题）' }}
            </div>
            <div class="chunk-summary">{{ summarize(asChunk(row).content) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="分类" width="110">
          <template #default="{ row }">
            <span class="muted">{{ asChunk(row).category || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="130">
          <template #default="{ row }">
            <el-switch
              :model-value="asChunk(row).enabled === 1"
              @change="(value: string | number | boolean) => toggleEnabled(asChunk(row), value === true)"
            />
            <span class="chunk-state" :class="asChunk(row).enabled === 1 ? 'on' : 'off'">
              {{ asChunk(row).enabled === 1 ? '启用' : '停用' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="字数" width="80">
          <template #default="{ row }">
            <span class="mono muted">{{ asChunk(row).charCount }}</span>
          </template>
        </el-table-column>
        <el-table-column label="更新时间" width="120">
          <template #default="{ row }">
            <span class="mono muted">{{ fmtTime(asChunk(row).updateTime) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="130">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDrawer('edit', asChunk(row))">编辑</el-button>
            <el-button link type="danger" @click="removeChunk(asChunk(row))">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <!-- ── 抽屉：编辑块 / 变更历史 ─────────────────────────────────── -->
    <el-drawer v-model="drawerOpen" size="560px" :title="drawerMode === 'create' ? '新增块' : '编辑块'">
      <el-tabs>
        <el-tab-pane label="块内容">
          <el-form label-position="top">
            <el-form-item label="标题">
              <el-input v-model="draft.title" placeholder="可空（检索时用正文）" />
            </el-form-item>
            <el-form-item label="分类">
              <el-input v-model="draft.category" placeholder="可空，如：退款 / 物流" />
            </el-form-item>
            <el-form-item label="正文">
              <el-input
                v-model="draft.content"
                type="textarea"
                :rows="14"
                placeholder="这一块对外的原文。★ 改完会同步重建该文档的索引。"
              />
            </el-form-item>
          </el-form>
          <p class="drawer-hint">
            {{ enabledHint(1) }} ★ 停用/启用在列表里用开关切换，改这里只改内容。
          </p>
          <div class="drawer-actions">
            <el-button @click="drawerOpen = false">取消</el-button>
            <el-button type="primary" :loading="saving" @click="save">保存块</el-button>
          </div>
        </el-tab-pane>

        <el-tab-pane label="变更历史">
          <p class="drawer-hint">
            每一次人工改动都留了痕：谁在什么时候把这一块改成了什么。
            ★ 日志里保留<b>改动前的正文</b> ⇒ 改错了能人工找回。
          </p>
          <div v-if="!logs.length" class="empty-state">
            <div class="empty-title">还没有人工改动</div>
            <div class="empty-hint">这个文件的块目前都是自动切块出来的。</div>
          </div>
          <ul v-else class="log-list">
            <li v-for="log in logs" :key="log.id" class="log-item">
              <div class="log-head">
                <span class="log-op">{{ operationLabel(log.operation) }}</span>
                <span class="muted mono">{{ fmtTime(log.createTime) }}</span>
                <span class="muted">{{ log.operator }}</span>
                <span class="muted mono">#{{ (log.chunkIndex ?? 0) + 1 }}</span>
              </div>
              <div class="log-summary">{{ log.summary }}</div>
              <details v-if="log.beforeContent || log.afterContent" class="log-detail">
                <summary>看改动前后的正文</summary>
                <div class="log-pair">
                  <div>
                    <div class="log-pair-label">改动前</div>
                    <pre class="log-text">{{ log.beforeContent || '（新增，无改动前内容）' }}</pre>
                  </div>
                  <div>
                    <div class="log-pair-label">改动后</div>
                    <pre class="log-text">{{ log.afterContent || '（已删除）' }}</pre>
                  </div>
                </div>
              </details>
            </li>
          </ul>
        </el-tab-pane>
      </el-tabs>
    </el-drawer>
  </section>
</template>

<style scoped>
.chunks {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.doc-select {
  width: 260px;
  max-width: 100%;
}

.chunks-alert {
  margin: 0;
}

.chunks-metrics {
  margin-bottom: 2px;
}

.chunks-panel {
  overflow: hidden;
}

.chunk-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--ops-ink);
}

.chunk-summary {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.55;
  color: var(--ops-slate);
}

.chunk-state {
  margin-left: 8px;
  font-size: 12px;
}

.chunk-state.on {
  color: var(--ops-good);
}

.chunk-state.off {
  color: var(--ops-faint);
}

.drawer-hint {
  margin: 0 0 12px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--ops-slate);
}

.drawer-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 4px;
}

.log-list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.log-item {
  padding: 12px 0;
  border-bottom: 1px solid var(--ops-line-soft);
}

.log-head {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12px;
}

.log-op {
  font-weight: 600;
  color: var(--ops-brand-ink);
}

.log-summary {
  margin-top: 4px;
  font-size: 12.5px;
  color: var(--ops-ink);
}

.log-detail {
  margin-top: 8px;
  font-size: 12px;
  color: var(--ops-slate);
}

.log-detail summary {
  cursor: pointer;
}

.log-pair {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
  margin-top: 8px;
}

.log-pair-label {
  font-size: 11px;
  color: var(--ops-faint);
  margin-bottom: 4px;
}

.log-text {
  margin: 0;
  padding: 8px 10px;
  background: var(--ops-elevated);
  border: 1px solid var(--ops-line-soft);
  border-radius: var(--ops-radius-sm);
  font-family: var(--ops-mono);
  font-size: 11.5px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 220px;
  overflow: auto;
}
</style>
