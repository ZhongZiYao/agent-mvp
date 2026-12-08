<script setup lang="ts">
/**
 * 图标集 —— <b>手写 SVG，不引图标库</b>。
 *
 * <p><b>为什么不用 lucide / heroicons</b>：本项目只需要 6 个图标
 * （发送、清空、菜单、复制、重新生成、状态点），
 * 引入一个图标库会带来几百 KB 的依赖，
 * 而手写这 6 个 path 只需要几十行 —— <b>收益 &lt; 依赖成本</b>
 * （与「不引 UI 库」是同一条纪律）。</p>
 *
 * <p><b>规格</b>：统一 24×24 视口、1.75 描边、round 端点/连接
 * —— 与 Lucide 的默认规格一致，视觉上不会显得突兀。</p>
 */
defineProps<{
  /** 图标名。 */
  name: 'send' | 'trash' | 'menu' | 'copy' | 'refresh' | 'check' | 'stop' | 'info' | 'plus' | 'close'
  /** 尺寸（px）。 */
  size?: number
}>()
</script>

<template>
  <svg
    :width="size ?? 18"
    :height="size ?? 18"
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    stroke-width="1.75"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
    focusable="false"
  >
    <!-- 发送：上箭头（ChatGPT/Claude 用的就是这个形状） -->
    <template v-if="name === 'send'">
      <path d="M12 19V5" />
      <path d="m5 12 7-7 7 7" />
    </template>

    <!-- 清空：垃圾桶 -->
    <template v-else-if="name === 'trash'">
      <path d="M3 6h18" />
      <path d="M8 6V4a1 1 0 0 1 1-1h6a1 1 0 0 1 1 1v2" />
      <path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6" />
      <path d="M10 11v6M14 11v6" />
    </template>

    <!-- 菜单：移动端抽屉 -->
    <template v-else-if="name === 'menu'">
      <path d="M4 6h16M4 12h16M4 18h16" />
    </template>

    <!-- 复制 -->
    <template v-else-if="name === 'copy'">
      <rect x="9" y="9" width="12" height="12" rx="2" />
      <path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1" />
    </template>

    <!-- 重新生成 -->
    <template v-else-if="name === 'refresh'">
      <path d="M3 12a9 9 0 0 1 15-6.7L21 8" />
      <path d="M21 3v5h-5" />
      <path d="M21 12a9 9 0 0 1-15 6.7L3 16" />
      <path d="M3 21v-5h5" />
    </template>

    <!-- 勾 -->
    <template v-else-if="name === 'check'">
      <path d="M20 6 9 17l-5-5" />
    </template>

    <!-- 停止（流式中替换发送按钮） -->
    <template v-else-if="name === 'stop'">
      <rect x="6" y="6" width="12" height="12" rx="2" />
    </template>

    <!-- 信息 -->
    <template v-else-if="name === 'info'">
      <circle cx="12" cy="12" r="10" />
      <path d="M12 16v-4M12 8h.01" />
    </template>

    <!-- ★ 阶段 B：新建对话（加号） -->
    <template v-else-if="name === 'plus'">
      <path d="M12 5v14M5 12h14" />
    </template>

    <!-- ★ 阶段 B9：关闭（收起信息栏） -->
    <template v-else-if="name === 'close'">
      <path d="M18 6 6 18M6 6l12 12" />
    </template>
  </svg>
</template>
