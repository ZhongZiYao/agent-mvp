import { createApp } from 'vue'
import { pinia } from '@/store'
import router from '@/router'
import App from './App.vue'
import './style.css'

/**
 * 前端入口。
 *
 * <p><b>不全局注册 Element Plus</b> —— 那是 {@code unplugin-vue-components} 的活，
 * 它会在编译期按用到的组件自动 import（按需引入）。
 * 本文件只挂 Pinia、路由与根组件。</p>
 */
createApp(App).use(pinia).use(router).mount('#app')
