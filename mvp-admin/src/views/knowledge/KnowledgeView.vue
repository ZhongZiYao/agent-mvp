<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import {
  ElMessage,
  ElMessageBox,
  type UploadFile,
  type UploadInstance,
  type UploadProps,
} from 'element-plus'
import { UploadFilled } from '@element-plus/icons-vue'
import { useRoute, useRouter } from 'vue-router'
import { useKnowledgeStore } from '@/store/knowledge'
import * as knowledgeApi from '@/api/knowledge'
import { describeDeleteOutcome } from './deleteOutcome'
import KnowledgeOpsPanel from './KnowledgeOpsPanel.vue'
import type { KnowledgeDocumentVO, KnowledgeChunk, KnowledgeStatus } from '@/types/api'

/**
 * 知识库页 —— <b>上传 / 列表 / 详情 / 重切 / 预览 / 移除</b>。
 *
 * <h3>★ 状态刷新靠 SSE，不靠轮询</h3>
 * <p>上传后文档要经历「待切块 → 就绪 / 失败」，这个过程是<b>异步</b>的
 * （后端发 MQ，消费端解析 + 抽规则 + 建索引）。
 * 页面订阅 {@code GET /api/knowledge/stream}，收到 {@code document} 帧就按
 * {@code docId} <b>合并</b>进列表 —— 合并而不是整表替换，
 * 否则会把「列表接口还没返回的其它文档」抹掉。</p>
 *
 * <h3>★ 上传是「手动触发」</h3>
 * <p>{@code el-upload} 设 {@code auto-upload=false}：用户选好文件后点「开始上传」才发。
 * <b>理由</b>：一次可以选多个文件，手动触发能让人先看清选了什么、
 * 补上默认分类，再一次性提交；顺带避免了「选错一个文件就立刻传上去」。</p>
 */
const store = useKnowledgeStore()

/**
 * ★ 站 110（批次 A）：<b>「文档 / 候选与缺口」两个 tab</b>。
 *
 * <p>★ 旧的「知识运营」是独立入口（{@code /knowledge-ops}），
 * 现在并进这一页的「候选与缺口」tab ⇒ 旧链接 301 到 {@code /knowledge?tab=gaps}。</p>
 */
const route = useRoute()
const activeTab = ref<string>(route.query.tab === 'gaps' ? 'gaps' : 'docs')

/**
 * ★ 站 30：支持的文件类型 —— 与后端【解析器注册表】的口径一致。
 *
 * <p>⚠️ **Excel（xls / xlsx）现在不在清单里**：站 28 是「Tika 抽纯文本」，
 * 什么都能抽一点；站 30 照参考实现改成「每个格式有专属解析器」，
 * 而 Excel 需要 POI 解析器（参考实现有 {@code ExcelDocumentParser}，本站还没搬）
 * ⇒ **注册表不认领它 ⇒ 上传会被明确拒**。
 * 清单与后端必须一致，否则就是「界面说支持、后端拒收」。</p>
 *
 * <p>pdf / doc / docx / ppt / pptx 走 <b>MinerU 云端版面解析</b>
 * ⇒ <b>文件内容会发到 MinerU SaaS</b>（含个人信息/商业机密的文件要考虑这一点）；
 * 没配 {@code MVP_MINERU_API_KEY} 时用官方<b>免登录的轻量接口</b>（≤10MB / ≤20页）。</p>
 */
const ACCEPTED_EXT = [
  // ★ 站 37：这份清单必须与后端 `ParserRegistry.SUPPORTED_EXTENSIONS`【逐项一致】——
  //   两边不一致就会出现「界面说支持、后端拒收」（或者反过来：界面拦住了、后端其实能解析）。
  //   ★ 图片是站 37 补上的：服务侧（自建 MinerU）本来就支持图片，是我们的解析器没认领。
  'pdf',
  'doc',
  'docx',
  'ppt',
  'pptx',
  'md',
  'markdown',
  'txt',
  'text',
  'csv',
  'html',
  'htm',
  'json',
  'xml',
  'png',
  'jpg',
  'jpeg',
  'gif',
  'webp',
  'bmp',
  'tif',
  'tiff',
]

/** 单文件上限：10 MB —— 与后端 {@code max-file-bytes} 一致。 */
const MAX_FILE_SIZE = 10 * 1024 * 1024

/** Element Plus 的 tag 类型。 */
type TagType = 'primary' | 'success' | 'info' | 'warning' | 'danger'

const STATUS_LABEL: Record<KnowledgeStatus, string> = {
  PENDING: '待处理',
  READY: '就绪',
  FAILED: '失败',
}

const STATUS_TAG_TYPE: Record<KnowledgeStatus, TagType> = {
  PENDING: 'info',
  READY: 'success',
  FAILED: 'danger',
}

// ────────────────────────────── 上传区 ──────────────────────────────

const uploadProps: UploadProps = {
  drag: true,
  // ★ 用户点「开始上传」才真的发
  autoUpload: false,
  multiple: true,
  accept: ACCEPTED_EXT.map((ext) => `.${ext}`).join(','),
}

/** 上传组件实例（用它清空已选列表、踢掉不合规的文件）。 */
const uploadRef = ref<UploadInstance>()

/** 已选中的文件（自己维护一份：上传组件只暴露了 submit/clearFiles 等方法）。 */
const selectedFiles = ref<UploadFile[]>([])
/** 默认分类（可选）—— 文档里没声明分类时用它。 */
const category = ref('')
const uploading = ref(false)

/**
 * 选文件时的校验。
 *
 * <p>⚠️ <b>前端校验只是「早点提示」</b>，真正的门在服务端
 * （{@code KnowledgeAdminService#upload}：类型不支持 / 超限都会拒收）。
 * 两边都做是有意的：前端少一次往返，后端不漏。</p>
 */
const handleChange: UploadProps['onChange'] = (file) => {
  const raw = file.raw
  if (!raw) {
    return
  }
  const ext = (raw.name.split('.').pop() ?? '').toLowerCase()
  if (!ACCEPTED_EXT.includes(ext)) {
    ElMessage.error(`不支持的文件类型：${raw.name}（支持 ${ACCEPTED_EXT.join(' / ')}）`)
    removeFromSelection(file)
    return
  }
  if (raw.size > MAX_FILE_SIZE) {
    ElMessage.error(`文件超过 10 MB：${raw.name}`)
    removeFromSelection(file)
    return
  }
  selectedFiles.value = [
    ...selectedFiles.value.filter((item) => item.uid !== file.uid),
    file,
  ]
}

/** 用户在列表里点了删除。 */
const handleRemove: UploadProps['onRemove'] = (file) => {
  selectedFiles.value = selectedFiles.value.filter((item) => item.uid !== file.uid)
}

/** 把不合规的文件从选中列表里踢掉。 */
function removeFromSelection(file: UploadFile): void {
  selectedFiles.value = selectedFiles.value.filter((item) => item.uid !== file.uid)
  uploadRef.value?.handleRemove(file)
}

/** 手动触发上传。 */
async function startUpload(): Promise<void> {
  const files = selectedFiles.value.filter((file) => file.raw)
  if (files.length === 0) {
    ElMessage.warning('请先选择要上传的文件')
    return
  }
  uploading.value = true
  let ok = 0
  let failed = 0
  for (const file of files) {
    const raw = file.raw
    if (!raw) {
      continue
    }
    const form = new FormData()
    // ⚠️ 字段名必须是 file —— 后端是 @RequestParam("file")
    form.append('file', raw)
    const trimmedCategory = category.value.trim()
    if (trimmedCategory) {
      form.append('category', trimmedCategory)
    }
    try {
      const doc = await knowledgeApi.uploadDocument(form)
      // 立刻插进列表（后端也会推一帧 PENDING，这里先插一次更跟手）
      store.mergeDocument(doc)
      ok += 1
    } catch (e) {
      failed += 1
      ElMessage.error(
        `${raw.name} 上传失败：${e instanceof Error ? e.message : '未知错误'}`,
      )
    }
  }
  uploading.value = false
  if (ok > 0) {
    ElMessage.success(`成功上传 ${ok} 个文件`)
  }
  if (failed > 0) {
    ElMessage.error(`${failed} 个文件上传失败`)
  }
  selectedFiles.value = []
  uploadRef.value?.clearFiles()
}

// ────────────────────────────── 列表操作 ──────────────────────────────

/**
 * 表格行 → 文档视图。
 *
 * <p>⚠️ {@code el-table} 的插槽行类型是宽松的 {@code DefaultRow}（Record），
 * 而操作函数要的是 {@code KnowledgeDocumentVO} ——
 * <b>在这里收窄一次</b>，比在每个按钮上写 as 断言干净。</p>
 */
function toDoc(row: unknown): KnowledgeDocumentVO {
  return row as KnowledgeDocumentVO
}

/** 打开详情抽屉。 */
async function openDetail(doc: KnowledgeDocumentVO): Promise<void> {
  drawerVisible.value = true
  detail.value = doc
  chunks.value = []
  chunksLoading.value = true
  try {
    const fresh = await knowledgeApi.getDocument(doc.docId)
    detail.value = fresh
    store.mergeDocument(fresh)
    chunks.value = await knowledgeApi.listChunks(doc.docId)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '加载文档详情失败')
  } finally {
    chunksLoading.value = false
  }
}

/** 重新切块（异步 / 同步由抽屉底部的切换决定）。 */
async function reindex(doc: KnowledgeDocumentVO): Promise<void> {
  try {
    const updated = await knowledgeApi.reindexDocument(doc.docId, reindexMode.value)
    store.mergeDocument(updated)
    if (detail.value?.docId === updated.docId) {
      detail.value = updated
    }
    ElMessage.success(
      reindexMode.value === 'async' ? '已提交重新切块任务（异步）' : '已重新切块（同步）',
    )
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '重新切块失败')
  }
}

/** 移除文档（二次确认）。 */
async function remove(doc: KnowledgeDocumentVO): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确定移除《${doc.docName}》吗？该文档切出的块与向量索引会一并删除，且不可恢复。`,
      '移除文档',
      {
        type: 'warning',
        confirmButtonText: '移除',
        cancelButtonText: '取消',
      },
    )
  } catch {
    // 用户取消
    return
  }
  try {
    const outcome = await knowledgeApi.deleteDocument(doc.docId)
    store.removeDocument(doc.docId)
    if (detail.value?.docId === doc.docId) {
      drawerVisible.value = false
    }
    // ★ 站 35：「DB 删了」≠「原文件删了」—— 对象存储不可用时文件会残留在桶里，
    //   管理台必须把这事说出来，否则管理员以为清干净了（对象存储只增不减）。
    //   判定逻辑抽成纯函数（deleteOutcome.ts）⇒ 有单测钉住两个分支。
    const message = describeDeleteOutcome(outcome)
    if (message.type === 'warning') {
      ElMessage.warning(message.message)
    } else {
      ElMessage.success(message.message)
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '移除失败')
  }
}

/**
 * 预览内容（★ 站 31）。
 *
 * <p>★ 后端现在按 MIME 分流（文本类给原文、富文档给解析后的文本）⇒
 * 前端要把「这是哪一种」说清楚，否则管理员会以为看到的是原件。</p>
 */
async function preview(doc: KnowledgeDocumentVO): Promise<void> {
  previewVisible.value = true
  previewLoading.value = true
  previewContent.value = ''
  previewName.value = doc.docName
  previewNote.value = ''
  previewMode.value = 'text'
  try {
    const result = await knowledgeApi.previewDocument(doc.docId)
    previewContent.value = result.content
    previewMode.value = result.mode ?? 'text'
    previewNote.value = result.note ?? ''
  } catch (e) {
    previewContent.value = `（读取失败：${e instanceof Error ? e.message : '未知错误'}）`
    previewNote.value = ''
  } finally {
    previewLoading.value = false
  }
}

// ────────────────────────────── 详情抽屉 ──────────────────────────────

const drawerVisible = ref(false)
const detail = ref<KnowledgeDocumentVO | null>(null)
const chunks = ref<KnowledgeChunk[]>([])
const chunksLoading = ref(false)
/** 重新切块的模式：异步（发 MQ）/ 同步（当前线程当场做）。 */
const reindexMode = ref<'async' | 'sync'>('async')

// ────────────────────────────── 原文预览 ──────────────────────────────

const previewVisible = ref(false)
const previewLoading = ref(false)
const previewContent = ref('')
const previewName = ref('')
/** ★ 站 31：预览给的是「原文」还是「解析后的文本」。 */
const previewMode = ref<'text' | 'parsed'>('text')
/** ★ 站 31：后端给的说明（为什么不是原文 / 是否截断）。 */
const previewNote = ref('')

// ────────────────────────────── 展示辅助 ──────────────────────────────

/**
 * 短类型（★ 站 31）——**优先取文件扩展名**，取不到才回退到 mime。
 *
 * <h3>★ 为什么不用 mime 推导</h3>
 * <p>第一版是「从 mime 尾巴推」⇒ <b>被 OpenXML 那套命名打穿了</b>：
 * {@code application/vnd.openxmlformats-officedocument.wordprocessingml.document}
 * 的尾巴是 {@code document}（不是 {@code wordprocessingml}）⇒ 没映射到 {@code docx}
 * ⇒ 表格里显示成「document」，还因为 86px 装不下而<b>折成两行</b>。</p>
 * <p>⇒ 改成直接看<b>文件名扩展名</b>：{@code docx / pdf / pptx / md / txt …}
 * 既短又准（扩展名本来就是给人看的那个名字），扩展名都没有时才回退 mime。</p>
 */
function shortType(docName: string | null | undefined, mime: string | null | undefined): string {
  const name = (docName ?? '').trim()
  const dot = name.lastIndexOf('.')
  if (dot > 0 && dot < name.length - 1) {
    const ext = name.slice(dot + 1).toLowerCase()
    if (ext.length <= 5) {
      return ext
    }
  }
  if (!mime) return '—'
  if (mime.startsWith('text/')) return mime.slice(5) || 'text'
  const slash = mime.indexOf('/')
  return slash < 0 ? mime : mime.slice(slash + 1)
}

/** 文件大小 → 人类可读。 */
function formatSize(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined) {
    return '—'
  }
  if (bytes < 1024) {
    return `${bytes} B`
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KB`
  }
  return `${(bytes / 1024 / 1024).toFixed(2)} MB`
}

/**
 * 上传时间格式化。
 *
 * <p>后端是 {@code LocalDateTime} ⇒ 序列化成 ISO 字符串（{@code 2026-12-09T14:32:17.035515}）。
 * <b>没有时区信息</b>，所以这里按本地时间解析（不要加 {@code Z}，
 * 加了会差一个时区）。</p>
 */
function formatTime(value: string | null | undefined): string {
  if (!value) {
    return '—'
  }
  const normalized = value.includes('T') ? value : value.replace(' ', 'T')
  const date = new Date(normalized)
  if (Number.isNaN(date.getTime())) {
    return value
  }
  const pad = (n: number): string => String(n).padStart(2, '0')
  // ⚠️ 不显示秒：表头列宽有限，带秒会折行
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(
    date.getHours(),
  )}:${pad(date.getMinutes())}`
}

/** 状态 → 文案。 */
function statusLabel(status: KnowledgeStatus): string {
  return STATUS_LABEL[status] ?? status
}

/** 状态 → 标签色。 */
function statusType(status: KnowledgeStatus): TagType {
  return STATUS_TAG_TYPE[status] ?? 'info'
}

// ────────────────────────────── 生命周期 ──────────────────────────────

onMounted(async () => {
  await store.loadDocuments()
  // ★ 状态刷新靠 SSE（不是轮询）
  void store.startStream()
})

onUnmounted(() => {
  // 离开页面就断开流 —— 否则切来切去会开出多条流
  store.stopStream()
})
// ── ★ 站 102：文档级启停 + 全局搜索 ─────────────────────────────────
/** 全局搜索命中（★ 后端只搜启用中的文档）。 */
const router = useRouter()
const searchHits = ref<{ docId: string; docName: string; chunkCount?: number; enabled?: number }[]>([])
const searchKeyword = ref('')

/** ★ 跳到块纠错页并选中该文档（两个页面联动）。 */
/** 表格插槽里的 row 是 DefaultRow ⇒ 收口在一处断言。 */
function docRow(row: unknown): { docId: string; enabled?: number } {
  return row as { docId: string; enabled?: number }
}

function goToChunks(docId: string): void {
  void router.push({ path: '/chunks', query: { doc: docId } })
}
const searching = ref(false)

async function onSearch(keyword: string): Promise<void> {
  if (!keyword.trim()) {
    searchHits.value = []
    return
  }
  searching.value = true
  try {
    const result = await knowledgeApi.searchDocuments(keyword.trim(), 10)
    searchHits.value = (result.rows ?? []) as never
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
    searchHits.value = []
  } finally {
    searching.value = false
  }
}

/** 文档级启停（★ 作用于该文档的所有块）。 */
async function onToggleDoc(row: { docId: string; enabled?: number }, value: boolean): Promise<void> {
  try {
    await knowledgeApi.setDocumentEnabled(row.docId, value)
    ElMessage.success(value ? '文档已启用' : '文档已停用（不再进入召回）')
    await store.loadDocuments()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}
</script>

<template>
  <div class="knowledge-page">
    <!-- ── 统计条 ───────────────────────────────────────────────────── -->
    <section class="stats">
      <div class="stat">
        <span class="stat-label">文档数</span>
        <span class="stat-value">{{ store.stats.total }}</span>
      </div>
      <div class="stat">
        <span class="stat-label">块数</span>
        <span class="stat-value">{{ store.stats.blocks }}</span>
      </div>
      <div class="stat">
        <span class="stat-label">分块数</span>
        <span class="stat-value">{{ store.stats.chunks }}</span>
      </div>
      <div class="stat">
        <span class="stat-label">待处理</span>
        <span class="stat-value">{{ store.stats.pending }}</span>
      </div>
      <div class="stat stat--danger">
        <span class="stat-label">失败</span>
        <span class="stat-value">{{ store.stats.failed }}</span>
      </div>
    </section>

    <!-- ★ 站 110（批次 A）：「文档 / 候选与缺口」两个 tab
         （旧的「知识运营」独立入口 /knowledge-ops 并进「候选与缺口」tab）。 -->
    <el-tabs v-model="activeTab" class="knowledge-tabs">
      <el-tab-pane label="文档" name="docs">

    <!-- ── 上传区 ───────────────────────────────────────────────────── -->
    <section class="panel">
      <div class="panel-head">
        <h2 class="panel-title">上传知识文档</h2>
        <el-input
          v-model="category"
          class="category-input"
          placeholder="默认分类（可选，如：退款 / 物流）"
          clearable
        />
      </div>

      <el-upload
        ref="uploadRef"
        v-bind="uploadProps"
        class="upload-dragger"
        :on-change="handleChange"
        :on-remove="handleRemove"
      >
        <el-icon class="el-icon--upload"><UploadFilled /></el-icon>
        <div class="el-upload__text">把文件拖到此处，或<em>点击选择</em></div>
        <template #tip>
          <div class="el-upload__tip">
            支持 md / txt / csv / html / json / xml / pdf / doc / docx / ppt / pptx
            与 png / jpg / gif / webp / bmp / tiff 图片，单个文件 ≤ 10 MB。
            可多选，选好后点「开始上传」。
            ★ pdf / doc / docx / ppt / pptx 与图片走 <b>版面解析</b>：
            默认走<b>本机自建 MinerU</b>（文件不出本机）。
            · 图片做 <b>OCR</b>：抽出图里的文字（没文字就只剩图片本身）；
            · pdf 的<b>表格</b>保留成结构化表格；
            · pdf 里的<b>公式会转成 LaTeX</b> 并一起进向量
            （前提是公式本身是文字/矢量；整块公式是<b>位图</b>时只能当图片）。
            Excel 暂不支持（还没有 Excel 解析器）。
          </div>
        </template>
      </el-upload>

      <div class="upload-actions">
        <el-button type="primary" :loading="uploading" @click="startUpload">
          开始上传
        </el-button>
        <span class="upload-hint">已选 {{ selectedFiles.length }} 个文件</span>
      </div>
    </section>

    <!-- ── ★ 站 102：全局搜索（只搜启用中的文档） ─────────────────── -->
    <div class="panel ops-search-panel">
      <div class="ops-search-row">
        <el-input
          v-model="searchKeyword"
          placeholder="全局搜索文档（只搜启用中的）"
          clearable
          class="ops-search-input"
          @keyup.enter="onSearch(searchKeyword)"
          @clear="onSearch('')"
        />
        <el-button :loading="searching" @click="onSearch(searchKeyword)">搜索</el-button>
      </div>
      <ul v-if="searchHits.length" class="ops-hit-list">
        <li v-for="hit in searchHits" :key="hit.docId" class="ops-hit">
          <span class="ops-hit-name">{{ hit.docName }}</span>
          <span class="mono muted">{{ hit.chunkCount ?? 0 }} 块</span>
          <el-button
            link
            type="primary"
            @click="goToChunks(hit.docId)"
          >去纠错</el-button>
        </li>
      </ul>
      <p v-else-if="searchKeyword && !searching" class="muted ops-search-empty">
        没有命中的文档（★ 停用的文档不会被搜出来）。
      </p>
    </div>

    <!-- ── 文档列表 ─────────────────────────────────────────────────── -->
    <section class="panel">
      <div class="panel-head">
        <h2 class="panel-title">文档列表</h2>
        <el-button :loading="store.loading" @click="store.loadDocuments()">刷新</el-button>
      </div>

      <el-alert
        v-if="store.error"
        class="list-error"
        type="error"
        show-icon
        :closable="false"
        :title="store.error"
      />

      <el-table
        v-loading="store.loading"
        :data="store.documents"
        stripe
        empty-text="还没有文档，先在上面上传一个"
      >
        <el-table-column prop="docName" label="文件名" min-width="170" show-overflow-tooltip />
        <!--
          ★ 站 31：类型列显示【短类型】而不是完整 mime。
          完整 mime（application/vnd.openxmlformats-officedocument.presentationml.presentation，86 字符）
          在 130px 的列里必然溢出 ⇒ 文本被截成 "application/vnd…"，
          还会引出「悬停弹出的 tooltip 盖住表头」那个烦人的浮层。
          ⇒ 这里显示 pptx / pdf / md 这种短类型，完整 mime 仍可悬停查看。
        -->
        <el-table-column label="启用" width="86">
          <template #default="{ row }">
            <el-switch
              :model-value="(row.enabled ?? 1) === 1"
              @change="(value: string | number | boolean) => onToggleDoc(docRow(row), value === true)"
            />
          </template>
        </el-table-column>
        <el-table-column label="类型" width="86">
          <template #default="{ row }">
            <el-tooltip :content="row.mimeType || '—'" placement="top" :show-after="300">
              <span class="type-cell">{{ shortType(row.docName, row.mimeType) }}</span>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="大小" width="82" align="right">
          <template #default="{ row }">{{ formatSize(row.fileSize) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="86">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)" effect="plain">
              {{ statusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <!-- ★ 站 31：块数与分块数并成一列（窄容器里少一列就少挤一分） -->
        <el-table-column label="块 / 分块" width="92" align="right">
          <template #default="{ row }">{{ row.blockCount ?? 0 }} / {{ row.chunkCount ?? 0 }}</template>
        </el-table-column>
        <!-- ★ 站 31：上传人与上传时间并成一列（完整信息在详情抽屉里都有） -->
        <el-table-column label="上传" min-width="130">
          <template #default="{ row }">
            <el-tooltip :content="`${row.createdBy || '—'} · ${formatTime(row.createTime)}`" placement="top" :show-after="300">
              <span>{{ row.createdBy || '—' }} · {{ formatTime(row.createTime) }}</span>
            </el-tooltip>
          </template>
        </el-table-column>
        <!--
          ★ 站 31：操作列保留 fixed="right"，但列宽已经瘦下来。
          之前盖住内容是因为列宽总和 1165px ≫ 可用 690px（面板窄）；
          现在合并列 + 短类型之后只剩 ~916px ⇒ 固定列只盖住
          「块/分块」「上传」这两列（详情抽屉里都有），关键列与操作按钮始终可见。
        -->
        <el-table-column label="操作" min-width="262" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(toDoc(row))">详情</el-button>
            <el-button link type="primary" @click="reindex(toDoc(row))">重新切块</el-button>
            <el-button link type="primary" @click="preview(toDoc(row))">预览原文</el-button>
            <el-button link type="danger" @click="remove(toDoc(row))">移除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <!-- ── 详情抽屉 ─────────────────────────────────────────────────── -->
    <el-drawer v-model="drawerVisible" title="文档详情" size="46%" destroy-on-close>
      <div v-if="detail" class="detail">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="文件名">{{ detail.docName }}</el-descriptions-item>
          <el-descriptions-item label="类型">{{ detail.mimeType || '—' }}</el-descriptions-item>
          <el-descriptions-item label="大小">{{ formatSize(detail.fileSize) }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="statusType(detail.status)" effect="plain">
              {{ statusLabel(detail.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="块数">{{ detail.blockCount ?? 0 }}</el-descriptions-item>
          <el-descriptions-item label="分块数">{{ detail.chunkCount ?? 0 }}</el-descriptions-item>
          <el-descriptions-item label="上传人">{{ detail.createdBy || '—' }}</el-descriptions-item>
          <el-descriptions-item label="上传时间">{{ formatTime(detail.createTime) }}</el-descriptions-item>
        </el-descriptions>

        <!-- ★ 失败原因：有就红框摆出来，别让管理员对着「一直待处理」猜 -->
        <el-alert
          v-if="detail.lastError"
          class="last-error"
          type="error"
          show-icon
          :closable="false"
          title="处理失败"
          :description="detail.lastError"
        />

        <h3 class="section-title">块（{{ chunks.length }} 块）</h3>
        <div v-loading="chunksLoading" class="rules">
          <p v-if="!chunksLoading && chunks.length === 0" class="empty-hint">
            这个文档还没有切出块（可能仍在处理中）。
          </p>
          <el-collapse v-else>
            <el-collapse-item
              v-for="(chunk, index) in chunks"
              :key="index"
              :title="chunk.title || `块 ${index + 1}`"
            >
              <p class="rule-meta">
                章节：{{ chunk.outlinePath || '—' }} ｜ 分类：{{ chunk.category || '—' }} ｜ 来源：{{ chunk.source || '—' }}
              </p>
              <pre class="rule-content">{{ chunk.content }}</pre>
            </el-collapse-item>
          </el-collapse>
        </div>
      </div>

      <template #footer>
        <div class="drawer-footer">
          <el-radio-group v-model="reindexMode" size="small">
            <el-radio-button value="async">异步</el-radio-button>
            <el-radio-button value="sync">同步</el-radio-button>
          </el-radio-group>
          <el-button :disabled="!detail" @click="detail && reindex(detail)">重新切块</el-button>
          <el-button type="danger" plain :disabled="!detail" @click="detail && remove(detail)">
            移除
          </el-button>
        </div>
      </template>
    </el-drawer>

    <!-- ── 原文预览 ─────────────────────────────────────────────────── -->
    <el-dialog
      v-model="previewVisible"
      :title="`${previewMode === 'parsed' ? '解析后内容' : '原文'}预览 · ${previewName}`"
      width="820px"
      top="6vh"
    >
      <el-alert
        v-if="previewNote"
        class="preview-note"
        type="info"
        show-icon
        :closable="false"
        :title="previewNote"
      />
      <pre v-loading="previewLoading" class="preview-body">{{ previewContent }}</pre>
    </el-dialog>
      </el-tab-pane>

      <el-tab-pane label="候选与缺口" name="gaps">
        <KnowledgeOpsPanel />
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<style scoped>
.knowledge-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

/* ── 统计条 ─────────────────────────────────────────────────────────── */
/* ★ 站 100：统计条与看板的指标条同一套视觉
   （白底 + 1px 细线 + 竖分隔线；数字用等宽 ⇒ 刷新时不左右跳） */
.stats {
  display: flex;
  flex-wrap: wrap;
  background: var(--ops-surface);
  border: 1px solid var(--ops-line);
  border-radius: var(--ops-radius);
  overflow: hidden;
}

.stat {
  flex: 1 1 130px;
  min-width: 130px;
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 13px 18px;
  border-right: 1px solid var(--ops-line-soft);
}

.stat:last-child {
  border-right: none;
}

.stat-label {
  font-size: 11.5px;
  color: var(--ops-faint);
}

.stat-value {
  font-family: var(--ops-mono);
  font-size: 21px;
  font-weight: 600;
  line-height: 1.2;
  color: var(--ops-ink);
  font-variant-numeric: tabular-nums;
}

.stat--danger .stat-value {
  color: var(--el-color-danger);
}

/* ── ★ 站 102：全局搜索 ──────────────────────────────────────────── */
.ops-search-panel {
  padding: 12px 16px;
}

.ops-search-row {
  display: flex;
  gap: 8px;
  align-items: center;
}

.ops-search-input {
  max-width: 360px;
  width: 100%;
}

.ops-hit-list {
  margin: 10px 0 0;
  padding: 0;
  list-style: none;
}

.ops-hit {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 6px 0;
  border-bottom: 1px solid var(--ops-line-soft);
  font-size: 12.5px;
}

.ops-hit-name {
  flex: 1;
  color: var(--ops-ink);
}

.ops-search-empty {
  margin: 10px 0 0;
  font-size: 12px;
}

/* ── 面板 ───────────────────────────────────────────────────────────── */
.panel {
  padding: 14px 16px 16px;
  background: var(--ops-surface);
  border: 1px solid var(--ops-line);
  border-radius: var(--ops-radius);
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.panel-title {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
}

.category-input {
  /* ★ 输入框内层只有 216px，而占位文字「默认分类（可选，如：退款 / 物流）」
     实测宽 222px ⇒ 末尾几个字会被浏览器裁掉（原生 input 的 placeholder
     不会换行，是直接裁）。给到 300px（内层 256px）才放得下。
     【实测：量出来的 —— 用同字体 span 量文字宽度，与 input 的可用宽度比】 */
  width: 300px;
}

.upload-dragger {
  width: 100%;
}

.upload-dragger :deep(.el-upload),
.upload-dragger :deep(.el-upload-dragger) {
  width: 100%;
}

.upload-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 12px;
}

.upload-hint {
  font-size: 12.5px;
  color: var(--mvp-text-faint);
}

.list-error {
  margin-bottom: 12px;
}

/* ── 详情 ───────────────────────────────────────────────────────────── */
.detail {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.last-error {
  margin-top: 4px;
}

.section-title {
  margin: 4px 0 0;
  font-size: 13.5px;
  font-weight: 600;
}

.rules {
  min-height: 60px;
}

.empty-hint {
  margin: 0;
  font-size: 12.5px;
  color: var(--mvp-text-faint);
}

.rule-meta {
  margin: 0 0 6px;
  font-size: 12px;
  color: var(--mvp-text-faint);
}

.rule-content {
  margin: 0;
  padding: 10px 12px;
  background: var(--mvp-bg);
  border-radius: 6px;
  font-size: 12.5px;
  line-height: 1.7;
  white-space: pre-wrap;
  word-break: break-word;
}

.drawer-footer {
  display: flex;
  align-items: center;
  gap: 10px;
}

/* ── 类型列：短类型不折行 ─────────────────────────────────────────── */
.type-cell {
  white-space: nowrap;
}

/* ── 预览 ───────────────────────────────────────────────────────────── */
.preview-note {
  margin-bottom: 10px;
}

.preview-body {
  margin: 0;
  max-height: 62vh;
  overflow: auto;
  padding: 12px 14px;
  background: var(--mvp-bg);
  border-radius: 8px;
  font-size: 12.5px;
  line-height: 1.8;
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
