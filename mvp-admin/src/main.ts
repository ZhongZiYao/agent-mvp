import { createApp } from 'vue'
import { pinia } from '@/store'
import router from '@/router'
import App from './App.vue'
// ★ 站 110（批次 A）：Element Plus 官方深色变量表 —— 【必须在自己的令牌之前】
//   （实测：放在后面会把 --el-color-primary 覆盖回默认蓝 ⇒ 品牌色变蓝）
import 'element-plus/theme-chalk/dark/css-vars.css'

// ★ 站 100：设计令牌 + Element Plus 主题覆盖（必须在 style.css 之前）
import './styles/theme.css'
import './style.css'

/**
 * ★ 站 31：<b>编程式用到的 Element Plus 组件，样式必须手动引</b>。
 *
 * <p>本项目是<b>按需引入</b>：{@code unplugin-vue-components} 在编译期扫【模板】，
 * 扫到哪个组件就 import 哪个组件 + 它的 CSS。</p>
 *
 * <p>★ 但 {@code ElMessage} / {@code ElMessageBox} 是<b>编程式调用</b>
 * （{@code ElMessage.error(...)} / {@code ElMessageBox.confirm(...)}），
 * <b>模板里根本没有它们</b> ⇒ 插件扫不到 ⇒ <b>它们的 CSS 永远不会被注入</b>
 * ⇒ 实测：点「移除」弹出的确认框<b>没有居中</b>，挤在页面左上角压着侧边栏
 * （ElMessageBox 的定位样式来自它自己的 CSS，没加载就没有）。</p>
 *
 * <p>⇒ 这里显式补上两个样式（路径与 resolver 生成的完全一致）。</p>
 */
import 'element-plus/es/components/message/style/css'
import 'element-plus/es/components/message-box/style/css'

/**
 * ★ 站 110（批次 A）：<b>给 {@code <html>} 加 {@code dark} 类</b>，
 * 让 Element Plus 的深色变量生效（紫色主色在 {@code styles/theme.css} 里覆盖）。
 */
document.documentElement.classList.add('dark')

/**
 * 前端入口。
 *
 * <p><b>不全局注册 Element Plus</b> —— 那是 {@code unplugin-vue-components} 的活，
 * 它会在编译期按用到的组件自动 import（按需引入）。
 * 本文件只挂 Pinia、路由与根组件。</p>
 */
createApp(App).use(pinia).use(router).mount('#app')
