<script setup lang="ts">
/**
 * ★ 站 110（批次 A）：<b>通用占位页</b>。
 *
 * <h3>★ 为什么要有它</h3>
 * <p>批次 A 的交付物是【导航 + 视觉基线 + 页面归位】，
 * 而「智能体管理」「技能管理」这些页面的<b>功能</b>在后续批次才交付
 * （需要后端表与端点，见 {@code docs/notes/admin-console-spec.md}）。</p>
 * <p>★ 两种做法：① 先不挂这些入口 ⇒ 导航与目标 IA 不一致，后面每加一项都要再排一次版；
 * ② 挂一个<b>说清楚状态</b>的占位页 ⇒ 导航一次到位，功能按批次补上。</p>
 * <p>⇒ 选②，但占位页必须写明「这页在哪个批次交付」——
 * 否则用户会以为功能坏了。</p>
 */
defineProps<{
  /** 模块名（页面标题）。 */
  title: string
  /** 这个模块要解决什么问题（一句话）。 */
  purpose: string
  /** 交付批次。 */
  batch: string
}>()
</script>

<template>
  <section class="placeholder">
    <header class="page-head">
      <div>
        <h2 class="page-title">{{ title }}</h2>
        <p class="page-sub">{{ purpose }}</p>
      </div>
    </header>

    <div class="panel">
      <div class="placeholder-body">
        <div class="placeholder-mark" aria-hidden="true"></div>
        <div class="empty-title">这一页还没交付功能</div>
        <div class="empty-hint">
          ★ 批次 A 先把<b>导航与视觉基线</b>定下来（目标后台那套信息架构 + 深色紫），
          这一页的功能在 <b>{{ batch }}</b> 交付。
          <br />
          现在点不进去不是坏了，是还没到那一批。
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.placeholder {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.placeholder-body {
  padding: 44px 24px;
  text-align: center;
}

.placeholder-mark {
  width: 34px;
  height: 4px;
  border-radius: 2px;
  margin: 0 auto 16px;
  background: var(--ops-brand);
  opacity: 0.85;
}
</style>
