<script setup lang="ts">
/**
 * ★ 站 97：配置变更审计（对齐 ragent 的 BizChangeLog）。
 *
 * <p>★ 与「对话链路审计」是两笔账：这一页答的是
 * <b>「谁、在什么时候、改了什么」</b> ⇒ 没有它，
 * 「上周改了啥导致线上变了」就查不了。</p>
 */
import { onMounted, ref } from 'vue'
import { fetchChanges } from '@/api/dashboard'
import type { ChangeLogPage, ChangeLogRow } from '@/types/api'

const page = ref<ChangeLogPage | null>(null)
const rows = ref<ChangeLogRow[]>([])
const total = ref(0)
const offset = ref(0)
const limit = 20
const bizType = ref('')
const loading = ref(false)
const failed = ref('')

/** 变更类别（空 = 全部）。 */
const BIZ_TYPES = [
  { value: '', label: '全部' },
  { value: 'KNOWLEDGE', label: '知识库' },
  { value: 'PROMPT', label: '提示词' },
  { value: 'TOOL', label: '工具面' },
  { value: 'MODEL', label: '模型' },
  { value: 'SETTING', label: '系统设置' },
]

async function load() {
  loading.value = true
  failed.value = ''
  try {
    const result = await fetchChanges(limit, offset.value, bizType.value || undefined)
    page.value = result
    rows.value = result.rows
    total.value = result.total
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

function go(delta: number) {
  const next = Math.max(0, offset.value + delta * limit)
  offset.value = next
  void load()
}

onMounted(load)
</script>

<template>
  <section class="changes">
    <header class="changes-head">
      <div>
        <h2 class="changes-title">配置变更审计</h2>
        <p class="changes-sub">
          答的是「<b>谁、在什么时候、改了什么</b>」——
          与「对话链路审计」是两笔账。
          <span v-if="page"> {{ page.口径 }}</span>
        </p>
      </div>
      <el-select v-model="bizType" style="width: 140px" @change="((offset = 0), load())">
        <el-option
          v-for="option in BIZ_TYPES"
          :key="option.value"
          :label="option.label"
          :value="option.value"
        />
      </el-select>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="changes-alert" />

    <el-card shadow="never">
      <el-table :data="rows" v-loading="loading" size="small" empty-text="还没有变更记录">
        <el-table-column prop="createTime" label="时间" width="180" />
        <el-table-column prop="userId" label="操作人" width="150" show-overflow-tooltip />
        <el-table-column label="类别" width="100">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ row.bizLabel || row.bizType }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="row.operation === 'DELETE' ? 'danger' : 'info'">
              {{ row.operationLabel || row.operation }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="summary" label="摘要" show-overflow-tooltip />
        <el-table-column prop="targetId" label="对象" width="150" show-overflow-tooltip />
      </el-table>

      <div class="changes-pager">
        <el-button size="small" :disabled="offset === 0" @click="go(-1)">上一页</el-button>
        <span class="changes-count">
          {{ rows.length ? offset + 1 : 0 }} - {{ offset + rows.length }} / {{ total }}
        </span>
        <el-button size="small" :disabled="offset + rows.length >= total" @click="go(1)">
          下一页
        </el-button>
      </div>
    </el-card>
  </section>
</template>

<style scoped>
.changes {
  padding: 16px;
}

.changes-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 12px;
}

.changes-title {
  margin: 0 0 4px;
  font-size: 18px;
}

.changes-sub {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  max-width: 760px;
}

.changes-alert {
  margin-bottom: 12px;
}

.changes-pager {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 10px;
}

.changes-count {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
