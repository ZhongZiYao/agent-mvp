import { fileURLToPath, URL } from 'node:url'
import fs from 'node:fs'
import { defineConfig, loadEnv, type Plugin } from 'vite'
import vue from '@vitejs/plugin-vue'
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

// 前端接入层。
//
// ⚠️ 这里的 proxy 不是「图方便」，而是【必须】：
// 后端没有配置任何 CORS 头（application.yml 里没有 spring.webflux.cors），
// 浏览器跨源直连会被同源策略拦掉。所以开发期一律走 Vite proxy。
//
// 只剩一条通道：
//   /api → HTTP 端点（同步聊天 / 装配快照）
// 改造前的 /ws（WebSocket 协议升级）已经随 WS 接入层一起删掉。
export default defineConfig(({ mode }) => {
  // loadEnv(mode, cwd, '') —— 第三个参数传空串表示「连 VITE_ 前缀之外的也读」，
  // 这样 .env.local 里的任意键都能拿到。
  const env = loadEnv(mode, process.cwd(), '')
  const apiTarget = env.VITE_API_TARGET || 'http://localhost:8088'

  return {
    plugins: [
      vue(),
      devOnlyToolPage(),
      // ★ 站 9：Element Plus 按需引入 —— 只打包用到的组件，不引整个库
      //    （全量引入约 300KB+，按需通常 30~60KB）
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
       * ★ 关闭 CSS 压缩。
       *
       * <p><b>原因（实测，不是猜测）</b>：本机 Node 24 + lightningcss 的 WASM 在压缩 CSS 时报
       * {@code Get TypedArray info failed} —— 这是 WASM 内存错误，<b>与 CSS 内容无关</b>：
       * 用 node 直接调 lightningcss，连空字符串都报同样的错。</p>
       *
       * <p>Vite 8 的 {@code build.cssMinify} 默认是 {@code 'lightningcss'}，
       * 而 {@code 'esbuild'} 这条路在本版本走不通（rolldown 版 Vite 不再捆绑 esbuild，
       * 设成 esbuild 会报 "Cannot find package 'esbuild'"）。</p>
       *
       * <p><b>代价</b>：产物里的 CSS 不压缩（体积大一些）。
       * <b>对这个 demo 无所谓</b> —— 它不是给生产部署的，
       * 而「构建能过、能在浏览器里验证」更重要。
       * 真要上线，把 {@code cssMinify} 换回 {@code 'lightningcss'} 即可（CI 机器上没有这个 WASM 问题）。</p>
       */
      cssMinify: false,
    },
    css: {
      /**
       * ★ 显式指定 CSS 转换器为 postcss。
       *
       * <p><b>这是站 8 定位到的真正根因</b>：本机 lightningcss 的 WASM 不可用
       * （{@code Get TypedArray info failed}，连空 CSS 都失败），
       * 而走 lightningcss 时它会<b>静默丢弃 {@code :root} 整块</b> ——
       * 页面上表现为「CSS 变量全空、所有用 var() 的地方失效」，
       * <b>而构建不报错、测试也全绿</b>。</p>
       *
       * <p>Vite 8 的 {@code css.transformer} 默认值本就是 {@code 'postcss'}，
       * 但这里<b>显式写出来</b>：默认值会随版本变，显式声明才是契约。
       * 顺带把 {@code css.modules} 关掉（本项目没有 CSS Modules，用它没意义）。</p>
       */
      transformer: 'postcss',
      modules: false,
    },
    test: {
      /**
       * 组件测试需要 DOM。
       *
       * <p>之前只有 store 与纯函数测试（不需要 DOM），
       * 站 8 加了 {@code MessageList.test.ts}（要 mount 组件）⇒ 必须声明环境。</p>
       */
      environment: 'happy-dom',
    },
    server: {
      // 5174 = customer-admin-web，5175 = customer-work-app，这里用 5176 避免打架
      port: 5176,
      host: '0.0.0.0',
      proxy: {
        '/api': {
          target: apiTarget,
          changeOrigin: true,
        },
      },
    },
  }
})

/**
 * 只在开发期提供的工具页：窄屏布局核对。
 *
 * <p><b>为什么它不在 {@code public/} 里</b>：{@code public/} 的内容会被原样拷进
 * {@code dist/}（生产构建产物）。这个页面是<b>开发期的核对工具</b>，
 * 不该出现在对外交付的前端产物里。
 *
 * <p><b>为什么还要提供它</b>：站 6 收尾时，我据 CSS 推理加了一条「窄屏隐藏会话号」的断点，
 * <b>实测三档宽度（320/360/390px）全都不溢出</b> —— 那条断点被撤掉了。
 * 这个页面就是把「怎么量的」固化成可复现的工具，
 * 避免下一次又靠推理下结论。<b>详见 {@code docs/interview/station5-6-findings.md}。</b>
 *
 * <p><b>只在 dev server 生效</b>：{@code apply: 'serve'} ⇒ 生产构建里没有它。
 */
function devOnlyToolPage(): Plugin {
  const file = fileURLToPath(new URL('./narrow-check.html', import.meta.url))
  return {
    name: 'mvp-dev-only-tool-page',
    apply: 'serve',
    configureServer(server) {
      server.middlewares.use('/narrow-check.html', (_req, res) => {
        res.setHeader('Content-Type', 'text/html; charset=utf-8')
        res.end(fs.readFileSync(file, 'utf-8'))
      })
    },
  }
}
