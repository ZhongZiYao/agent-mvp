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

/**
 * ★ 站 110（批次 A）：<b>示例问题 + 查询词映射</b> 的共享逻辑。
 *
 * <h3>★ 为什么抽成 composable</h3>
 * <p>这两块原来挤在<b>同一个页面</b>的两个 tab 里（{@code AdminConfigView}），
 * 而目标 IA 要把它们<b>拆成两个独立页面</b>（关键词映射 / 示例问题）。
 * ⇒ 直接复制脚本会得到两份重复逻辑 ⇒ 抽成 composable，两个页面各取一半。</p>
 */
export function useAdminConfig() {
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

  onMounted(load)

  return {
    questions,
    mappings,
    loading,
    failed,
    qCaliber,
    mCaliber,
    qDialog,
    mDialog,
    saving,
    qDraft,
    mDraft,
    load,
    saveQuestion,
    saveMapping,
    removeQuestion,
    removeMapping,
  }
}
