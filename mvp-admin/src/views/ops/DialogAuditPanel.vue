<script setup lang="ts">
/**
 * ★ 站 101：<b>对话链路审计</b>（管理员视角，跨用户）。
 *
 * <h3>★ 它与「变更审计」是两笔账，要能并排看</h3>
 * <p>这一笔答「<b>这一轮对话发生了什么</b>」（工具调用、模型回答、耗时…），
 * 变更审计答「<b>谁在什么时候改了什么</b>」
 * ⇒ 「用户经历了什么」+「谁动过配置」放在一起，才是完整的事故还原。</p>
 */
import { onMounted, ref } from 'vue'
import {
  fetchAuditActions,
  fetchDialogAudit,
  type DialogAuditRow,
} from '@/api/adminOps'
import { fmtTime } from '@/views/knowledge/format'

const rows = ref<DialogAuditRow[]>([])
const total = ref(0)
const offset = ref(0)
const limit = 20
const action = ref('')
const keyword = ref('')
const actions = ref<string[]>([])
const loading = ref(false)
const failed = ref('')
const caliber = ref('')

async function load(): Promise<void> {
  loading.value = true
  failed.value = ''
  try {
    const page = await fetchDialogAudit(limit, offset.value, action.value || undefined, keyword.value || undefined)
    rows.value = page.rows ?? []
    total.value = page.total ?? 0
    caliber.value = page.口径 ?? ''
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function search(): void {
  offset.value = 0
  void load()
}

function onPage(page: number): void {
  offset.value = (page - 1) * limit
  void load()
}

function asRow(row: unknown): DialogAuditRow {
  return row as DialogAuditRow
}

onMounted(async () => {
  await load()
  try {
    actions.value = (await fetchAuditActions()).actions ?? []
  } catch {
    actions.value = []
  }
})
</script>

<template>
  <section class="ops">
    <header class="page-head">
      <div>
        <h2 class="page-title">对话审计</h2>
        <p class="page-sub">
          答的是「<b>这一轮对话发生了什么</b>」——与「变更审计」是两笔账，
          两者并排看才能还原一次事故。
        </p>
      </div>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="ops-alert" />

    <div class="toolbar ops-toolbar">
      <el-select v-model="action" placeholder="全部动作" clearable class="ops-select" @change="search">
        <el-option v-for="item in actions" :key="item" :label="item" :value="item" />
      </el-select>
      <el-input
        v-model="keyword"
        placeholder="按 trace / 会话 / 用户 / 细节过滤"
        clearable
        class="ops-search"
        @keyup.enter="search"
        @clear="search"
      />
      <el-button @click="search">查询</el-button>
      <span class="muted ops-caliber">{{ caliber }}</span>
    </div>

    <div class="panel">
      <el-table :data="rows" v-loading="loading" size="small" empty-text="还没有对话审计">
        <el-table-column label="时间" width="120">
          <template #default="{ row }">
            <span class="mono muted">{{ fmtTime(asRow(row).createTime) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="动作" width="150">
          <template #default="{ row }">
            <span class="op">{{ asRow(row).action }}</span>
          </template>
        </el-table-column>
        <el-table-column label="用户" width="140">
          <template #default="{ row }">
            <span class="mono">{{ asRow(row).userId || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="会话" min-width="170">
          <template #default="{ row }">
            <span class="mono muted">{{ asRow(row).sessionId || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="细节" min-width="260">
          <template #default="{ row }">
            <span class="detail">{{ asRow(row).detail }}</span>
            <span v-if="asRow(row).truncated" class="muted">…</span>
          </template>
        </el-table-column>
        <el-table-column label="trace" width="150">
          <template #default="{ row }">
            <span class="mono muted">{{ asRow(row).traceId || '—' }}</span>
          </template>
        </el-table-column>
      </el-table>

      <div class="ops-pager">
        <el-button size="small" :disabled="offset === 0" @click="onPage(Math.max(1, offset / limit))">
          上一页
        </el-button>
        <span class="mono muted ops-count">
          {{ rows.length ? offset + 1 : 0 }} - {{ offset + rows.length }} / {{ total }}
        </span>
        <el-button
          size="small"
          :disabled="offset + rows.length >= total"
          @click="onPage(offset / limit + 2)"
        >
          下一页
        </el-button>
      </div>
    </div>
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

.ops-toolbar {
  margin-bottom: -4px;
}

.ops-search {
  width: 300px;
  max-width: 100%;
}

.ops-select {
  width: 190px;
}

.ops-caliber {
  font-size: 12px;
}

.op {
  font-size: 12px;
  font-weight: 600;
  color: var(--ops-brand-ink);
}

.detail {
  font-size: 12px;
  color: var(--ops-slate);
}

.ops-pager {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 16px;
  border-top: 1px solid var(--ops-line-soft);
}

.ops-count {
  font-size: 12px;
}
</style>
