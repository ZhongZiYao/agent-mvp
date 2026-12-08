<script setup lang="ts">
/**
 * 站 17：Markdown 渲染 —— <b>结构化渲染，不用 v-html</b>。
 *
 * <h3>为什么不用 v-html</h3>
 * <p>模型输出的正文是<b>不可信输入</b>（它会照抄用户的话，也会照抄工具返回的文本）。
 * 用 {@code v-html} 渲染 Markdown 等于给模型开了脚本注入的口子。
 * 本组件把 Markdown 解析成<b>结构化块</b>再交给 Vue 模板渲染 ⇒
 * 文本永远是文本节点，<b>没有注入面</b>。</p>
 *
 * <h3>什么时候用 Markdown、什么时候用纯文本</h3>
 * <p><b>两阶段渲染</b>（社区标准做法）：
 * 流式期间用纯文本（打字机逐字出现，格式符号先不管），
 * <b>结束后</b>再整体渲染成 Markdown。
 * 理由：流式中间态的 Markdown 必然是「半成品」
 * （{@code **} 没闭合、表格只出一半），渲染出来会一直跳。</p>
 */
import { computed } from 'vue'
import { parseMarkdown } from '@/utils/markdown'

const props = defineProps<{
  text: string
}>()

const blocks = computed(() => parseMarkdown(props.text ?? ''))
</script>

<template>
  <div class="md">
    <template v-for="(block, bi) in blocks" :key="bi">
      <!-- 段落 -->
      <p v-if="block.type === 'paragraph'" class="md-p">
        <template v-for="(run, ri) in block.runs" :key="ri">
          <code v-if="run.code" class="md-code">{{ run.text }}</code>
          <strong v-else-if="run.bold">{{ run.text }}</strong>
          <em v-else-if="run.italic">{{ run.text }}</em>
          <span v-else>{{ run.text }}</span>
        </template>
      </p>

      <!-- 标题 -->
      <h3 v-else-if="block.type === 'heading'" class="md-h">
        <template v-for="(run, ri) in block.runs" :key="ri">
          <code v-if="run.code" class="md-code">{{ run.text }}</code>
          <strong v-else-if="run.bold">{{ run.text }}</strong>
          <em v-else-if="run.italic">{{ run.text }}</em>
          <span v-else>{{ run.text }}</span>
        </template>
      </h3>

      <!-- 无序列表 -->
      <ul v-else-if="block.type === 'bullet'" class="md-list">
        <li v-for="(item, ii) in block.items" :key="ii">
          <template v-for="(run, ri) in item" :key="ri">
            <code v-if="run.code" class="md-code">{{ run.text }}</code>
            <strong v-else-if="run.bold">{{ run.text }}</strong>
            <em v-else-if="run.italic">{{ run.text }}</em>
            <span v-else>{{ run.text }}</span>
          </template>
        </li>
      </ul>

      <!-- 有序列表 -->
      <ol v-else-if="block.type === 'ordered'" class="md-list">
        <li v-for="(item, ii) in block.items" :key="ii">
          <template v-for="(run, ri) in item" :key="ri">
            <code v-if="run.code" class="md-code">{{ run.text }}</code>
            <strong v-else-if="run.bold">{{ run.text }}</strong>
            <em v-else-if="run.italic">{{ run.text }}</em>
            <span v-else>{{ run.text }}</span>
          </template>
        </li>
      </ol>

      <!-- 围栏代码块 -->
      <pre v-else-if="block.type === 'code'" class="md-pre"><code>{{ block.text }}</code></pre>

      <!-- GFM 表格 -->
      <div v-else-if="block.type === 'table'" class="md-table-wrap">
        <table class="md-table">
          <thead>
            <tr>
              <th v-for="(cell, ci) in block.head" :key="ci">
                <template v-for="(run, ri) in cell" :key="ri">
                  <code v-if="run.code" class="md-code">{{ run.text }}</code>
                  <strong v-else-if="run.bold">{{ run.text }}</strong>
                  <em v-else-if="run.italic">{{ run.text }}</em>
                  <span v-else>{{ run.text }}</span>
                </template>
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(row, ri) in block.rows" :key="ri">
              <td v-for="(cell, ci) in row" :key="ci">
                <template v-for="(run, rj) in cell" :key="rj">
                  <code v-if="run.code" class="md-code">{{ run.text }}</code>
                  <strong v-else-if="run.bold">{{ run.text }}</strong>
                  <em v-else-if="run.italic">{{ run.text }}</em>
                  <span v-else>{{ run.text }}</span>
                </template>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>
  </div>
</template>

<style scoped>
.md {
  font-size: 15px;
  line-height: 1.7;
  color: var(--c-text);
}

.md-p {
  margin: 0 0 10px;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.md-p:last-child {
  margin-bottom: 0;
}

.md-h {
  margin: 14px 0 8px;
  font-size: 15px;
  font-weight: 600;
  color: var(--c-text);
}

.md-list {
  margin: 0 0 10px;
  padding-left: 20px;
}

.md-list li {
  margin: 3px 0;
  overflow-wrap: anywhere;
}

.md-list li::marker {
  color: var(--c-text-faint);
}

/* 行内代码 */
.md-code {
  font-family: var(--c-mono, ui-monospace, monospace);
  font-size: 0.92em;
  padding: 1px 5px;
  border-radius: 5px;
  background: var(--c-surface-3);
}

/* 表格：横向可滚动（手机窄屏时不要把最后一列挤出屏幕） */
.md-table-wrap {
  overflow-x: auto;
  margin: 8px 0 12px;
}

.md-table {
  border-collapse: collapse;
  width: 100%;
  font-size: 14px;
}

.md-table th,
.md-table td {
  border-bottom: 1px solid var(--c-border, rgba(127, 127, 127, 0.18));
  padding: 8px 10px;
  text-align: left;
  white-space: nowrap;
}

.md-table th {
  font-weight: 600;
  color: var(--c-text-dim);
}

.md-pre {
  margin: 8px 0 12px;
  padding: 12px 14px;
  border-radius: var(--radius-lg, 10px);
  background: var(--c-surface-3);
  overflow-x: auto;
  font-family: var(--c-mono, ui-monospace, monospace);
  font-size: 13px;
  line-height: 1.6;
}
</style>
