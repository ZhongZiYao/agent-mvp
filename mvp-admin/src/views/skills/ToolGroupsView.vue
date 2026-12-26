<script setup lang="ts">
/**
 * ★ 站 113（批次 C）：<b>工具组</b>（工具面分组）管理页。
 *
 * <p>★ 与「技能（Skill）」是<b>两件事</b>：工具组是【路由单位】，
 * 技能是【写给模型看的办事手册】⇒ 技能在 {@code ./SkillsView.vue}。</p>
 *
 * <h3>★ 这一页管的是「模型这一轮能用什么工具」</h3>
 * <p>工具面成本落在<b>每一轮对话的每一次模型调用</b>上 ⇒ 工具目录从 6 个涨到 20+ 后，
 * 全量暴露会吃掉大半个上下文预算 ⇒ 解法是「目录全量、暴露按需」，
 * 而<b>哪些组开着、哪些组默认激活</b>由这一页决定。</p>
 *
 * <p>★ 「停用」是<b>真的生效</b>的：停用的组既不进默认激活、也会被路由结果剔除
 * ⇒ 模型看不到它的 schema、也调不到它。</p>
 */
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { fetchSkills, updateSkill, type SkillRow } from '@/api/toolGroups'

const rows = ref<SkillRow[]>([])
const loading = ref(false)
const failed = ref('')
const caliber = ref('')

const dialogOpen = ref(false)
const saving = ref(false)
const editing = ref<SkillRow | null>(null)
const draft = ref({
  label: '',
  enabled: true,
  defaultActive: false,
  boundIntents: '',
})

async function load(): Promise<void> {
  loading.value = true
  failed.value = ''
  try {
    const result = await fetchSkills()
    rows.value = result.rows ?? []
    caliber.value = result.口径 ?? ''
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

function openEdit(row: SkillRow): void {
  editing.value = row
  draft.value = {
    label: row.label,
    enabled: row.enabled,
    defaultActive: row.defaultActive,
    boundIntents: (row.boundIntents ?? []).join(', '),
  }
  dialogOpen.value = true
}

async function save(): Promise<void> {
  if (!editing.value) {
    return
  }
  saving.value = true
  try {
    await updateSkill(editing.value.group, {
      label: draft.value.label,
      enabled: draft.value.enabled,
      defaultActive: draft.value.defaultActive,
      boundIntents: draft.value.boundIntents
        .split(',')
        .map((s) => s.trim())
        .filter(Boolean),
      tools: editing.value.tools ?? [],
    })
    ElMessage.success('已保存（★ 下一轮起生效）')
    dialogOpen.value = false
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  } finally {
    saving.value = false
  }
}

async function toggleEnabled(row: SkillRow, enabled: boolean): Promise<void> {
  try {
    await updateSkill(row.group, {
      label: row.label,
      enabled,
      defaultActive: row.defaultActive,
      boundIntents: row.boundIntents ?? [],
      tools: row.tools ?? [],
    })
    ElMessage.success(enabled ? `已启用「${row.label}」` : `已停用「${row.label}」`)
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

function asSkill(row: unknown): SkillRow {
  return row as SkillRow
}

onMounted(load)
</script>

<template>
  <section class="skills">
    <header class="page-head">
      <div>
        <h2 class="page-title">工具分组</h2>
        <p class="page-sub">
          技能 = 一组工具。★ <b>停用</b>后该组工具不再进工具面（模型看不到、也调不到）；
          「默认激活」= 每轮开始时先激活。
          <span v-if="caliber"> {{ caliber }}</span>
        </p>
      </div>
      <el-button size="small" @click="load">刷新</el-button>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="skills-alert" />

    <div class="panel">
      <el-table :data="rows" v-loading="loading" size="small" empty-text="还没有技能">
        <el-table-column label="技能" min-width="170">
          <template #default="{ row }">
            <span class="skill-name">{{ asSkill(row).label }}</span>
            <span class="mono muted skill-group">{{ asSkill(row).group }}</span>
          </template>
        </el-table-column>
        <el-table-column label="工具" min-width="230">
          <template #default="{ row }">
            <span v-if="!(asSkill(row).tools || []).length" class="muted">（按代码注册）</span>
            <span v-else class="mono muted">{{ (asSkill(row).tools || []).join('、') }}</span>
          </template>
        </el-table-column>
        <el-table-column label="绑定意图" width="140">
          <template #default="{ row }">
            <span v-if="!(asSkill(row).boundIntents || []).length" class="muted">—</span>
            <span v-else class="mono">{{ (asSkill(row).boundIntents || []).join('、') }}</span>
          </template>
        </el-table-column>
        <el-table-column label="默认激活" width="100">
          <template #default="{ row }">
            <span :class="asSkill(row).defaultActive ? 'on' : 'off'">
              {{ asSkill(row).defaultActive ? '是' : '否' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="启用" width="90">
          <template #default="{ row }">
            <el-switch
              :model-value="asSkill(row).enabled"
              @change="(v: any) => toggleEnabled(asSkill(row), !!v)"
            />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="90" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(asSkill(row))">编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="dialogOpen" title="编辑技能" width="520px">
      <el-form label-width="92px">
        <el-form-item label="名称">
          <el-input v-model="draft.label" placeholder="给人看的名字" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="draft.enabled" />
          <p class="muted skills-hint">★ 关掉 = 该组工具不再进工具面（模型看不到、也调不到）。</p>
        </el-form-item>
        <el-form-item label="默认激活">
          <el-switch v-model="draft.defaultActive" />
        </el-form-item>
        <el-form-item label="绑定意图">
          <el-input v-model="draft.boundIntents" placeholder="英文逗号分隔，例如 refund, after_sale" />
          <p class="muted skills-hint">★ 已落库，但尚未接进路由判定（等批次 D 的意图树）。</p>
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
.skills {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.skills-alert {
  margin: 0;
}

.skill-name {
  font-weight: 600;
  color: var(--ops-ink);
  margin-right: 8px;
}

.skill-group {
  font-size: 11.5px;
}

.on {
  color: var(--ops-good);
  font-size: 12px;
}

.off {
  color: var(--ops-faint);
  font-size: 12px;
}

.skills-hint {
  margin: 4px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
}
</style>
