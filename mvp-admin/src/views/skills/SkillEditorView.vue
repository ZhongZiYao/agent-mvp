<script setup lang="ts">
/**
 * ★ 站 114（批次 C）：<b>技能编辑页</b>（新建 / 编辑同一页）。
 *
 * <h3>★ 页面结构照参考实现</h3>
 * <p>左边是「这份手册是什么」（名称 / 标识 / 适用场景 / 排序 / 状态 / 解锁哪些工具），
 * 右边是「手册正文」（Markdown）。</p>
 *
 * <p>★ 为什么要把<b>适用场景</b>单列成必填项：模型只有这一句话来判断要不要展开手册
 * ⇒ 它写得含糊，模型就永远不加载（或者乱加载）。</p>
 */
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  createSkill,
  fetchSkill,
  fetchSkillToolOptions,
  updateSkill,
  type ToolOptionGroup,
} from '@/api/skills'

const route = useRoute()
const router = useRouter()

/** 新建还是编辑（★ 标识在编辑时不可改）。 */
const code = computed(() => String(route.params.code ?? ''))
const isNew = computed(() => !code.value)

const loading = ref(false)
const saving = ref(false)
const failed = ref('')
const toolGroups = ref<ToolOptionGroup[]>([])

const draft = ref({
  skillCode: '',
  name: '',
  description: '',
  content: '',
  toolIds: [] as string[],
  sortOrder: 0,
  enabled: true,
})

/** 某个工具被勾上了吗。 */
function checked(tool: string): boolean {
  return draft.value.toolIds.includes(tool)
}

function toggleTool(tool: string, on: boolean): void {
  const set = new Set(draft.value.toolIds)
  if (on) {
    set.add(tool)
  } else {
    set.delete(tool)
  }
  draft.value.toolIds = Array.from(set)
}

async function loadToolOptions(): Promise<void> {
  try {
    toolGroups.value = await fetchSkillToolOptions()
  } catch (e) {
    toolGroups.value = []
  }
}

async function load(): Promise<void> {
  loading.value = true
  failed.value = ''
  try {
    if (isNew.value) {
      draft.value = {
        skillCode: '',
        name: '',
        description: '',
        content: '',
        toolIds: [],
        sortOrder: 0,
        enabled: true,
      }
    } else {
      const detail = await fetchSkill(code.value)
      if (!detail || detail.found === false) {
        failed.value = `技能不存在：${code.value}`
        return
      }
      draft.value = {
        skillCode: detail.skillCode,
        name: detail.name,
        description: detail.description,
        content: detail.content,
        toolIds: detail.toolIds ?? [],
        sortOrder: detail.sortOrder ?? 0,
        enabled: detail.enabled,
      }
    }
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

async function save(): Promise<void> {
  if (!draft.value.name.trim()) {
    ElMessage.warning('技能名称不能为空')
    return
  }
  if (!draft.value.description.trim()) {
    ElMessage.warning('适用场景不能为空（★ 模型靠它判断什么时候该加载这本手册）')
    return
  }
  if (!draft.value.content.trim()) {
    ElMessage.warning('技能正文不能为空')
    return
  }
  saving.value = true
  try {
    if (isNew.value) {
      await createSkill({
        skillCode: draft.value.skillCode.trim(),
        name: draft.value.name.trim(),
        description: draft.value.description.trim(),
        content: draft.value.content,
        toolIds: draft.value.toolIds,
        sortOrder: draft.value.sortOrder,
        enabled: draft.value.enabled,
      })
      ElMessage.success('已新建')
    } else {
      await updateSkill(code.value, {
        name: draft.value.name.trim(),
        description: draft.value.description.trim(),
        content: draft.value.content,
        toolIds: draft.value.toolIds,
        sortOrder: draft.value.sortOrder,
        enabled: draft.value.enabled,
      })
      ElMessage.success('已保存（★ 清单下一轮生效）')
    }
    void router.push('/skills')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  } finally {
    saving.value = false
  }
}

function back(): void {
  void router.push('/skills')
}

onMounted(() => {
  void load()
  void loadToolOptions()
})

watch(
  () => route.params.code,
  () => {
    void load()
  },
)
</script>

<template>
  <section class="editor" v-loading="loading">
    <header class="page-head">
      <div>
        <h2 class="page-title">{{ isNew ? '新建技能' : `编辑技能 · ${draft.name || draft.skillCode}` }}</h2>
        <p class="page-sub">
          ★ 清单里只放名称和适用场景，<b>模型判断对得上才展开正文</b>；
          正文只在模型主动加载时才进上下文。
        </p>
      </div>
      <div class="toolbar">
        <el-button @click="back">返回列表</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </div>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="editor-alert" />

    <div class="editor-grid">
      <!-- ── 左：这份手册是什么 ─────────────────────────────── -->
      <div class="panel editor-side">
        <div class="panel-body">
          <el-form label-position="top">
            <el-form-item label="技能名称" required>
              <el-input v-model="draft.name" placeholder="例如：请假办理" />
            </el-form-item>

            <el-form-item label="技能标识" required>
              <el-input
                v-model="draft.skillCode"
                :disabled="!isNew"
                placeholder="例如：leave_apply"
              />
              <p class="muted editor-hint">
                模型加载正文时报的名字；小写字母开头，只能用字母、数字和下划线。
                <template v-if="!isNew">★ 创建后不可改。</template>
              </p>
            </el-form-item>

            <el-form-item label="适用场景" required>
              <el-input
                v-model="draft.description"
                type="textarea"
                :rows="4"
                placeholder="例如：员工要提交请假申请时用这个技能；只查假期余额不必加载，直接用 leave_query"
              />
              <p class="muted editor-hint">
                ★ 这句话会随技能清单一起交给模型，<b>它只凭这句判断要不要展开正文</b>，写具体点。
              </p>
            </el-form-item>

            <div class="editor-row">
              <el-form-item label="排序">
                <el-input-number v-model="draft.sortOrder" :min="0" :max="999" />
              </el-form-item>
              <el-form-item label="状态">
                <el-select v-model="draft.enabled" style="width: 100%">
                  <el-option label="启用" :value="true" />
                  <el-option label="停用" :value="false" />
                </el-select>
              </el-form-item>
            </div>

            <el-form-item label="配置为加载后解锁的工具">
              <div class="tool-picker">
                <div v-for="group in toolGroups" :key="group.group" class="tool-group">
                  <div class="tool-group-title">{{ group.label || group.group }}</div>
                  <el-checkbox
                    v-for="tool in group.tools"
                    :key="tool"
                    :model-value="checked(tool)"
                    @change="(v: any) => toggleTool(tool, !!v)"
                  >
                    <span class="mono">{{ tool }}</span>
                  </el-checkbox>
                </div>
                <p v-if="!toolGroups.length" class="muted">（没读到工具清单）</p>
              </div>
              <p class="muted editor-hint">
                ★ 勾选的工具要先加载手册才对模型可见；手册会用到、但自己就能调到的不要勾。
              </p>
            </el-form-item>
          </el-form>
        </div>
      </div>

      <!-- ── 右：手册正文 ──────────────────────────────────── -->
      <div class="panel editor-main">
        <div class="panel-head">
          <h3 class="panel-title">技能正文</h3>
          <span class="muted editor-tag">Markdown</span>
        </div>
        <div class="panel-body">
          <el-alert
            type="info"
            show-icon
            :closable="false"
            title="写给模型看的办事手册：先说清楚什么情况下用，再按步骤写清先问什么、再调哪个工具、结果怎么回复"
          />
          <el-input
            v-model="draft.content"
            type="textarea"
            :rows="22"
            class="editor-textarea"
            placeholder="## 什么时候用&#10;&#10;……&#10;&#10;## 办事步骤&#10;&#10;1. ……&#10;&#10;## 注意&#10;&#10;- ……"
          />
          <p class="muted editor-foot">正文只在模型主动加载时才进上下文</p>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.editor {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.editor-alert {
  margin: 0;
}

.editor-grid {
  display: grid;
  grid-template-columns: 380px 1fr;
  gap: 16px;
  align-items: start;
}

@media (max-width: 1080px) {
  .editor-grid {
    grid-template-columns: 1fr;
  }
}

.editor-row {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.editor-hint {
  margin: 4px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
}

.tool-picker {
  max-height: 260px;
  overflow: auto;
  border: 1px solid var(--ops-line-soft);
  border-radius: var(--ops-radius-sm);
  padding: 8px 10px;
}

.tool-group + .tool-group {
  margin-top: 10px;
}

.tool-group-title {
  font-size: 11.5px;
  color: var(--ops-faint);
  margin-bottom: 4px;
}

.editor-tag {
  font-size: 11.5px;
  padding: 1px 8px;
  border-radius: 999px;
  border: 1px solid var(--ops-line);
}

.editor-textarea :deep(textarea) {
  font-family: var(--ops-mono);
  font-size: 12.5px;
  line-height: 1.7;
}

.editor-foot {
  margin: 8px 0 0;
  font-size: 11.5px;
  text-align: right;
}
</style>
