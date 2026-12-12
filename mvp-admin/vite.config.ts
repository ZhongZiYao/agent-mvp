import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

/**
 * mvp-admin —— agent-mvp 的【知识库管理后台】。
 *
 * <h3>★ 与 mvp-web 的关系</h3>
 * <p>这是<b>另一个前端应用</b>（不是 mvp-web 的子页面）：
 * mvp-web 面向终端用户聊天，mvp-admin 面向管理员维护 RAG 知识文档。
 * 两者共用同一个后端（agent-mvp），但<b>鉴权口径不同</b>：
 * 知识库的写侧只给 ADMIN（后端 {@code @RequireAdmin}）。</p>
 *
 * <h3>★ 端口口径：默认 8088（站 32 起与 mvp-web 对齐）</h3>
 * <p>⚠️ <b>这里曾经写着 8093</b> —— 那是站 24~30 期间的本地 dev 实例端口
 * （跑本地 qwen3:8b）。后来那个实例停用、实际使用的是 <b>8088</b>
 * （IDEA 启动的实例），站 32 把各验证脚本都迁到了 8088，
 * <b>唯独这里漏了</b> ⇒ 知识库管理页的<b>所有</b> {@code /api/*} 请求
 * 都打到一个没人监听的端口 ⇒ <b>502 Bad Gateway</b>
 * ⇒ 表现为「登录提交后没反应、又回到登录页」。</p>
 * <p>⇒ 现在默认与 mvp-web 一致（8088）；要指到别的实例用
 * {@code VITE_API_TARGET=http://localhost:xxxx npm run dev}。</p>
 *
 * <h3>★ 为什么要 dev proxy</h3>
 * <p>后端没有配置任何 CORS 头 ⇒ 浏览器跨源直连会被同源策略拦掉。
 * 所以开发期一律走 Vite proxy，<b>前端代码里只写相对路径 {@code /api/xxx}</b>。</p>
 *
 * <h3>★ SSE 也走 proxy</h3>
 * <p>{@code GET /api/knowledge/stream} 是 SSE（长连接）。
 * Vite 的 proxy 是流式转发的，<b>不会缓冲</b>，所以浏览器侧能逐帧收到。</p>
 */
export default defineConfig({
  plugins: [
    vue(),
    // ★ Element Plus 按需引入 —— 只打包用到的组件，不引整个库
    //   （全量引入约 300KB+，按需通常 30~60KB）
    AutoImport({
      resolvers: [ElementPlusResolver()],
      // 自动生成的类型声明文件，避免 vue-tsc 报「找不到 ElMessage」
      dts: 'src/types/auto-imports.d.ts',
    }),
    Components({
      resolvers: [ElementPlusResolver()],
      dts: 'src/types/components.d.ts',
    }),
  ],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  build: {
    /**
     * ★ 关闭 CSS 压缩 —— 照 mvp-web 的做法。
     *
     * <p>本机 Node 24 + lightningcss 的 WASM 在压缩 CSS 时报
     * {@code Get TypedArray info failed}（WASM 内存错误，与 CSS 内容无关）。
     * Vite 8 的 {@code build.cssMinify} 默认是 {@code 'lightningcss'}，
     * 而 {@code 'esbuild'} 这条路在本版本走不通（rolldown 版 Vite 不再捆绑 esbuild）。</p>
     *
     * <p>代价：产物里的 CSS 不压缩。对这个 demo 无所谓 ——
     * 「构建能过、能在浏览器里验证」更重要。</p>
     */
    cssMinify: false,
  },
  css: {
    /**
     * ★ 显式指定 CSS 转换器为 postcss。
     *
     * <p>与 mvp-web 同因：走 lightningcss 时它会<b>静默丢弃 {@code :root} 整块</b> ——
     * 页面上表现为「CSS 变量全空、所有用 var() 的地方失效」，
     * <b>而构建不报错、测试也全绿</b>。
     * 默认值会随版本变，显式声明才是契约。</p>
     */
    transformer: 'postcss',
    modules: false,
  },
  test: {
    /**
     * 组件测试需要 DOM。
     *
     * <p>本项目目前只有纯函数测试（SSE 帧解析、退避计算、列表合并），
     * 但保留 happy-dom 环境 —— 将来加组件测试时不用改配置。</p>
     */
    environment: 'happy-dom',
  },
  server: {
    // 5181 = mvp-admin（5174=customer-admin-web、5175=customer-work-app、5176=mvp-web）
    port: 5181,
    host: '0.0.0.0',
    proxy: {
      '/api': {
        target: process.env.VITE_API_TARGET || 'http://localhost:8088',
        changeOrigin: true,
      },
    },
  },
})
