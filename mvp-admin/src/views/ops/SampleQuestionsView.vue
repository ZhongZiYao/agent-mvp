<script setup lang="ts">
/**
 * ★ 站 110（批次 A）：<b>示例问题</b>（从「示例与映射」拆成独立页）。
 *
 * <p>常见问法清单：评测要用、新人要看、检索兜底也用它。</p>
 */
import { useAdminConfig } from './useAdminConfig'
import { fmtTime } from '@/views/knowledge/format'

const { questions, loading, failed, qCaliber, qDialog, saving, qDraft, saveQuestion, removeQuestion } =
  useAdminConfig()

function asQuestion(row: unknown) {
  return row as { question: string; category: string; enabled: number; updateTime: string }
}
</script>

<template>
  <section class="ops">
    <header class="page-head">
      <div>
        <h2 class="page-title">示例问题</h2>
        <p class="page-sub">
          常见问法的清单：评测集用它、新人用它对齐口径，检索兜底也会命中它们。
          <span v-if="qCaliber"> {{ qCaliber }}</span>
        </p>
      </div>
      <el-button size="small" type="primary" @click="qDialog = true">新增示例问题</el-button>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="ops-alert" />

    <div class="panel">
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
            <el-button link type="danger" @click="removeQuestion(asQuestion(row) as never)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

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

.on {
  color: var(--ops-good);
  font-size: 12px;
}

.off {
  color: var(--ops-faint);
  font-size: 12px;
}
</style>
