<script setup lang="ts">
/**
 * ★ 站 110（批次 A）：<b>关键词映射</b>（从「示例与映射」拆成独立页）。
 *
 * <p>同义说法 ⇒ 同一个检索词：用户说「退货」「退款」「怎么退钱」，检索词只留一个。</p>
 */
import { useAdminConfig } from './useAdminConfig'

const { mappings, loading, failed, mCaliber, mDialog, saving, mDraft, saveMapping, removeMapping } =
  useAdminConfig()

function asMapping(row: unknown) {
  return row as {
    sourceTerm: string
    targetTerm: string
    matchType: string
    priority: number
    enabled: number
  }
}
</script>

<template>
  <section class="ops">
    <header class="page-head">
      <div>
        <h2 class="page-title">关键词映射</h2>
        <p class="page-sub">
          同义说法 ⇒ 同一个检索词：用户说「退货」「退款」「怎么退钱」，检索词只留一个。
          <span v-if="mCaliber"> {{ mCaliber }}</span>
        </p>
      </div>
      <el-button size="small" type="primary" @click="mDialog = true">新增映射</el-button>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="ops-alert" />

    <div class="panel">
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
            <el-button link type="danger" @click="removeMapping(asMapping(row) as never)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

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
