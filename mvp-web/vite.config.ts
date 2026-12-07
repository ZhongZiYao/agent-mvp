import { fileURLToPath, URL } from 'node:url'
import fs from 'node:fs'
import { defineConfig, loadEnv, type Plugin } from 'vite'
import vue from '@vitejs/plugin-vue'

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
    plugins: [vue(), devOnlyToolPage()],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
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
