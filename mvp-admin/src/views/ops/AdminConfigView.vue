<script setup lang="ts">
/**
 * ★ 站 108：<b>示例问题</b>与<b>查询词映射</b>。
 *
 * <p>两块都是「运营要能改」的全局配置：
 * 示例问题 = 常见问法清单（评测与新人参考）；查询词映射 = 同义说法 ⇒ 同一个检索词。</p>
 */
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  deleteQueryMapping,
  deleteSampleQuestion,
  fetchQueryMappings,
  fetchSampleQuestions,
  saveQueryMapping,
  saveSampleQuestion,
  type QueryMappingRow,
  type SampleQuestionRow,
} from '@/api/adminConfig'
import { fmtTime } from '@/views/chunks/format'

const questions = ref<SampleQuestionRow[]>([])
const mappings = ref<QueryMappingRow[]>([])
const loading = ref(false)
const failed = ref('')
const qCaliber = ref('')
const mCaliber = ref('')

const qDialog = ref(false)
const mDialog = ref(false)
const saving = ref(false)

const qDraft = reactive({ question: '', category: '', enabled: true })
const mDraft = reactive({
  id: 0,
  sourceTerm: '',
  targetTerm: '',
  matchType: 'exact',
  priority: 100,
  enabled: true,
  remark: '',
})

async function load(): Promise<void> {
  loading.value = true
  failed.value = ''
  try {
    const [q, m] = await Promise.all([fetchSampleQuestions(), fetchQueryMappings()])
    questions.value = q.rows ?? []
    mappings.value = m.rows ?? []
    qCaliber.value = q.口径 ?? ''
    mCaliber.value = m.口径 ?? ''
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

async function saveQuestion(): Promise<void> {
  if (!qDraft.question.trim()) {
    ElMessage.warning('示例问题不能为空')
    return
  }
  saving.value = true
  try {
    await saveSampleQuestion({
      question: qDraft.question.trim(),
      category: qDraft.category,
      enabled: qDraft.enabled,
    })
    ElMessage.success('已保存')
    qDialog.value = false
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  } finally {
    saving.value = false
  }
}

async function saveMapping(): Promise<void> {
  if (!mDraft.sourceTerm.trim() || !mDraft.targetTerm.trim()) {
    ElMessage.warning('来源词与目标词都要填')
    return
  }
  saving.value = true
  try {
    await saveQueryMapping({
      id: mDraft.id || undefined,
      sourceTerm: mDraft.sourceTerm.trim(),
      targetTerm: mDraft.targetTerm.trim(),
      matchType: mDraft.matchType,
      priority: mDraft.priority,
      enabled: mDraft.enabled,
      remark: mDraft.remark,
    })
    ElMessage.success('已保存')
    mDialog.value = false
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  } finally {
    saving.value = false
  }
}

async function removeQuestion(row: SampleQuestionRow): Promise<void> {
  try {
    await ElMessageBox.confirm(`删除示例问题「${row.question}」？`, '删除', { type: 'warning' })
    await deleteSampleQuestion(row.question)
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    if (e instanceof Error && e.message) {
      ElMessage.error(e.message)
    }
  }
}

async function removeMapping(row: QueryMappingRow): Promise<void> {
  try {
    await ElMessageBox.confirm(`删除映射「${row.sourceTerm} → ${row.targetTerm}」？`, '删除', {
      type: 'warning',
    })
    await deleteQueryMapping(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    if (e instanceof Error && e.message) {
      ElMessage.error(e.message)
    }
  }
}

function asQuestion(row: unknown): SampleQuestionRow {
  return row as SampleQuestionRow
}

function asMapping(row: unknown): QueryMappingRow {
  return row as QueryMappingRow
}

onMounted(load)
</script>

<template>
  <section class="ops">
    <header class="page-head">
      <div>
        <h2 class="page-title">示例问题与查询词映射</h2>
        <p class="page-sub">
          两块都是「运营要能改」的全局配置：常见问法清单（评测与新人参考），
          以及同义说法 ⇒ 同一个检索词的映射。
        </p>
      </div>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="ops-alert" />

    <div class="panel">
      <el-tabs>
        <el-tab-pane :label="`示例问题（${questions.length}）`">
          <div class="ops-tabbar">
            <span class="muted">{{ qCaliber }}</span>
            <el-button size="small" type="primary" @click="qDialog = true">新增示例问题</el-button>
          </div>
          <el-table :data="questions" v-loading="loading" size="small" empty-text="还没有示例问题">
            <el-table-column label="问法" min-width="280">
              <template #default="{ row }">{{ asQuestion(row).question }}</template>
            </el-table-column>
            <el-table-column label="分类" width="120">
              <template #default="{ row }">{{ asQuestion(row).category || '—' }}</template>
            </el-table-column>
            <el-table-column label="启用" width="80">
              <template #default="{ row }">
                <span :class="asQuestion(row).enabled === 1 ? 'on' : 'off'">
                  {{ asQuestion(row).enabled === 1 ? '启用' : '停用' }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="更新" width="120">
              <template #default="{ row }">
                <span class="mono muted">{{ fmtTime(asQuestion(row).updateTime) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="80">
              <template #default="{ row }">
                <el-button link type="danger" @click="removeQuestion(asQuestion(row))">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane :label="`查询词映射（${mappings.length}）`">
          <div class="ops-tabbar">
            <span class="muted">{{ mCaliber }}</span>
            <el-button size="small" type="primary" @click="mDialog = true">新增映射</el-button>
          </div>
          <el-table :data="mappings" v-loading="loading" size="small" empty-text="还没有映射">
            <el-table-column label="来源词" min-width="160">
              <template #default="{ row }">
                <span class="op">{{ asMapping(row).sourceTerm }}</span>
              </template>
            </el-table-column>
            <el-table-column label="目标词" min-width="160">
              <template #default="{ row }">{{ asMapping(row).targetTerm }}</template>
            </el-table-column>
            <el-table-column label="匹配" width="100">
              <template #default="{ row }">{{ asMapping(row).matchType }}</template>
            </el-table-column>
            <el-table-column label="优先级" width="90">
              <template #default="{ row }">
                <span class="mono">{{ asMapping(row).priority }}</span>
              </template>
            </el-table-column>
            <el-table-column label="启用" width="80">
              <template #default="{ row }">
                <span :class="asMapping(row).enabled === 1 ? 'on' : 'off'">
                  {{ asMapping(row).enabled === 1 ? '启用' : '停用' }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="80">
              <template #default="{ row }">
                <el-button link type="danger" @click="removeMapping(asMapping(row))">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </div>

    <!-- 示例问题 -->
    <el-dialog v-model="qDialog" title="新增示例问题" width="440px">
      <el-form label-width="70px">
        <el-form-item label="问法">
          <el-input v-model="qDraft.question" placeholder="例如：我的退款到哪了" />
        </el-form-item>
        <el-form-item label="分类">
          <el-input v-model="qDraft.category" placeholder="例如：refund" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="qDraft.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="qDialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveQuestion">保存</el-button>
      </template>
    </el-dialog>

    <!-- 查询词映射 -->
    <el-dialog v-model="mDialog" title="新增查询词映射" width="480px">
      <el-form label-width="80px">
        <el-form-item label="来源词">
          <el-input v-model="mDraft.sourceTerm" placeholder="例如：退货" />
        </el-form-item>
        <el-form-item label="目标词">
          <el-input v-model="mDraft.targetTerm" placeholder="例如：退款" />
        </el-form-item>
        <el-form-item label="匹配">
          <el-select v-model="mDraft.matchType" style="width: 100%">
            <el-option label="精确（exact）" value="exact" />
            <el-option label="包含（contains）" value="contains" />
          </el-select>
        </el-form-item>
        <el-form-item label="优先级">
          <el-input-number v-model="mDraft.priority" :min="1" :max="999" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="mDraft.enabled" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="mDraft.remark" placeholder="可空" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="mDialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveMapping">保存</el-button>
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

.ops-tabbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 16px 10px;
  font-size: 12px;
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
