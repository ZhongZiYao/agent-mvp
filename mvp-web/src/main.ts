import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import './style.css'

/**
 * 站 4：前端入口。
 *
 * <p><b>站 9 起引入了 Element Plus</b>（按需引入）。
 * 这里<b>不</b>全局注册组件 —— 那是 {@code unplugin-vue-components} 的活，
 * 它会在编译期按用到的组件自动 import。
 * 本文件只挂 Pinia 与根组件。</p>
 *
 * <p><b>为什么之前刻意不引 UI 库、现在又引了</b>：
 * 站 4 的界面只有「气泡 + 输入框 + 侧栏」三类东西，引库是负收益；
 * 站 9 加了登录页（表单校验）、会话列表、错误提示 —— 这些都是 Element Plus 的强项，
 * <b>手写的成本已经高于依赖成本</b>。</p>
 */
createApp(App).use(createPinia()).mount('#app')
