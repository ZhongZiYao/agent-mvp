<script setup lang="ts">
/**
 * ★ 站 105：<b>系统与工具总览</b>（只读 + 脱敏）+ <b>摄取档位</b>。
 *
 * <h3>★ 为什么要有这一页</h3>
 * <p>配置散在 yml / .env / 环境变量里 ⇒「这台机器现在跑的是什么配置」只能靠翻文件
 * ⇒ 排障第一步就卡住。这一页把它<b>聚合成一页</b>。</p>
 *
 * <p>★ 密钥只显示「已配置 / 未配置」⇒ 页面可以放心截图。</p>
 */
import { onMounted, ref } from 'vue'
import {
  fetchIngestionSchema,
  fetchSystemOverview,
  toFields,
  type IngestionSchema,
  type SystemOverview,
} from '@/api/systemOps'

const overview = ref<SystemOverview | null>(null)
const schema = ref<IngestionSchema | null>(null)
const loading = ref(false)
const failed = ref('')

/** 本地选的档位（★ 还没接进上传链路 ⇒ 页面明示）。 */
const pickedProfile = ref('')

async function load(): Promise<void> {
  loading.value = true
  failed.value = ''
  try {
    const [o, s] = await Promise.all([fetchSystemOverview(), fetchIngestionSchema()])
    overview.value = o
    schema.value = s
    if (!pickedProfile.value && s?.options?.length) {
      pickedProfile.value = s.options[0].value
    }
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <section class="ops">
    <header class="page-head">
      <div>
        <h2 class="page-title">系统总览</h2>
        <p class="page-sub">
          这台机器现在跑的到底是什么配置。★ <b>密钥只显示「已配置 / 未配置」</b>，不显示片段
          ⇒ 页面可以放心截图。
        </p>
      </div>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="ops-alert" />

    <div v-if="overview" class="ops-grid">
      <!-- 运行时 -->
      <div class="panel">
        <div class="panel-head"><h3 class="panel-title">运行时</h3></div>
        <div class="panel-body">
          <dl class="kv">
            <template v-for="field in toFields(overview.runtime)" :key="field.key">
              <dt>{{ field.label }}</dt>
              <dd :class="{ secret: field.secret }">{{ field.value }}</dd>
            </template>
          </dl>
        </div>
      </div>

      <!-- 模型 -->
      <div class="panel">
        <div class="panel-head"><h3 class="panel-title">模型</h3></div>
        <div class="panel-body">
          <dl class="kv">
            <template v-for="field in toFields(overview.model)" :key="field.key">
              <dt>{{ field.label }}</dt>
              <dd :class="{ secret: field.secret }">{{ field.value }}</dd>
            </template>
          </dl>
        </div>
      </div>

      <!-- 检索 -->
      <div class="panel">
        <div class="panel-head"><h3 class="panel-title">检索</h3></div>
        <div class="panel-body">
          <dl class="kv">
            <template v-for="field in toFields(overview.rag)" :key="field.key">
              <dt>{{ field.label }}</dt>
              <dd :class="{ secret: field.secret }">{{ field.value }}</dd>
            </template>
          </dl>
        </div>
      </div>

      <!-- 工具面 -->
      <div class="panel">
        <div class="panel-head">
          <h3 class="panel-title">工具面分组</h3>
          <span class="muted">{{ overview.tools.口径 }}</span>
        </div>
        <div class="panel-body">
          <div class="ops-groups">
            <span
              v-for="group in overview.tools.groups"
              :key="group.group"
              class="ops-group"
              :class="{ on: group.defaultActive }"
            >
              {{ group.label }}
              <span class="mono muted">{{ group.group }}</span>
            </span>
          </div>
        </div>
      </div>

      <!-- 摄取档位（★ schema 由后端下发） -->
      <div class="panel ops-wide">
        <div class="panel-head">
          <h3 class="panel-title">摄取档位与切块预算</h3>
          <span class="muted">{{ schema?.口径 }}</span>
        </div>
        <div class="panel-body">
          <template v-if="schema">
            <p class="ops-label">{{ schema.parseProfileLabel }}</p>
            <el-radio-group v-model="pickedProfile">
              <el-radio v-for="option in schema.options" :key="option.value" :value="option.value">
                {{ option.label }}
                <span class="muted ops-hint">{{ option.hint }}</span>
              </el-radio>
            </el-radio-group>
            <div class="ops-budget">
              <div v-for="field in schema.budgetFields" :key="field.key" class="ops-budget-item">
                <span class="ops-label">{{ field.label }}</span>
                <el-input-number :model-value="field.defaultValue" :min="field.min" :max="field.max" />
              </div>
            </div>
            <el-alert
              type="info"
              :closable="false"
              title="★ 档位与预算由后端下发（前端不硬编码）；本轮只读展示，选择尚未接进上传链路。"
              class="ops-note"
            />
          </template>
        </div>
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

.ops-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(320px, 1fr));
  gap: 16px;
  align-items: start;
}

.ops-wide {
  grid-column: 1 / -1;
}

.kv {
  display: grid;
  grid-template-columns: minmax(120px, 38%) 1fr;
  gap: 6px 12px;
  margin: 0;
  font-size: 12.5px;
}

.kv dt {
  color: var(--ops-faint);
}

.kv dd {
  margin: 0;
  color: var(--ops-ink);
  font-family: var(--ops-mono);
  word-break: break-all;
}

.kv dd.secret {
  color: var(--ops-brand-ink);
  font-weight: 600;
}

.ops-groups {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.ops-group {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border: 1px solid var(--ops-line);
  border-radius: 999px;
  font-size: 12px;
  color: var(--ops-slate);
}

.ops-group.on {
  border-color: var(--ops-brand);
  background: var(--ops-brand-soft);
  color: var(--ops-brand-ink);
}

.ops-label {
  display: block;
  margin: 0 0 6px;
  font-size: 12px;
  color: var(--ops-slate);
}

.ops-hint {
  margin-left: 6px;
  font-size: 11.5px;
}

.ops-budget {
  display: flex;
  flex-wrap: wrap;
  gap: 20px;
  margin-top: 14px;
}

.ops-budget-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.ops-note {
  margin-top: 14px;
}
</style>
