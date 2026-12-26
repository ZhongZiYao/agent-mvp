<script setup lang="ts">
/**
 * ★ 站 114（批次 C）：<b>技能管理</b>（列表页）。
 *
 * <h3>★ 技能是什么</h3>
 * <p>一份<b>写给模型看的办事手册</b>：模型每轮看得到「名称 + 适用场景」，
 * 要用的时候才主动加载正文；正文里勾的工具在加载前不露给模型。</p>
 */
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { deleteSkill, fetchSkills, setSkillEnabled, type SkillRow } from '@/api/skills'

const router = useRouter()

const rows = ref<SkillRow[]>([])
const loading = ref(false)
const failed = ref('')
const caliber = ref('')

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

function openCreate(): void {
  void router.push('/skills/new')
}

/** 工具分组（工具面分组）是另一件事 ⇒ 单独一页，不占导航位。 */
function openToolGroups(): void {
  void router.push('/tool-groups')
}

function openEdit(row: SkillRow): void {
  void router.push(`/skills/${encodeURIComponent(row.skillCode)}`)
}

async function toggleEnabled(row: SkillRow, enabled: boolean): Promise<void> {
  try {
    await setSkillEnabled(row.skillCode, enabled)
    ElMessage.success(enabled ? `已启用「${row.name}」` : `已停用「${row.name}」`)
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

async function remove(row: SkillRow): Promise<void> {
  try {
    await ElMessageBox.confirm(`删除技能「${row.name}」？`, '删除', { type: 'warning' })
    await deleteSkill(row.skillCode)
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    if (e instanceof Error && e.message) {
      ElMessage.error(e.message)
    }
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
        <h2 class="page-title">技能管理</h2>
        <p class="page-sub">
          技能 = 写给模型看的办事手册。★ 每轮给模型的是「名称 + 适用场景」，
          <b>正文只在模型主动加载时才进上下文</b>；正文里勾的工具加载后才解锁。
          <span v-if="caliber"> {{ caliber }}</span>
        </p>
      </div>
      <div class="toolbar">
        <el-button size="small" @click="openToolGroups">工具分组</el-button>
        <el-button size="small" @click="load">刷新</el-button>
        <el-button size="small" type="primary" @click="openCreate">新建技能</el-button>
      </div>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="skills-alert" />

    <div class="panel">
      <el-table :data="rows" v-loading="loading" size="small" empty-text="还没有技能">
        <el-table-column label="技能" min-width="190">
          <template #default="{ row }">
            <span class="skill-name">{{ asSkill(row).name }}</span>
            <span class="mono muted skill-code">{{ asSkill(row).skillCode }}</span>
          </template>
        </el-table-column>
        <el-table-column label="适用场景" min-width="260" show-overflow-tooltip>
          <template #default="{ row }">{{ asSkill(row).description }}</template>
        </el-table-column>
        <el-table-column label="解锁工具" width="90">
          <template #default="{ row }">
            <span class="mono">{{ (asSkill(row).toolIds || []).length }}</span>
          </template>
        </el-table-column>
        <el-table-column label="排序" width="80">
          <template #default="{ row }">
            <span class="mono muted">{{ asSkill(row).sortOrder ?? 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-switch
              :model-value="asSkill(row).enabled"
              @change="(v: any) => toggleEnabled(asSkill(row), !!v)"
            />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="140" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(asSkill(row))">编辑</el-button>
            <el-button link type="danger" @click="remove(asSkill(row))">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>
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

.skill-code {
  font-size: 11.5px;
}
</style>
