import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'

/**
 * ★ 站 33 之后的加固：<b>两个前端的默认代理目标必须一致</b>。
 *
 * <h3>为什么要有这条</h3>
 * <p>【实测踩到】知识库管理台（{@code mvp-admin}，5181）的登录一直失败，
 * 表现是「提交登录后没反应、又回到登录页」。根因不是登录逻辑，而是
 * <b>代理端口悄悄分叉了</b>：</p>
 * <ul>
 *   <li>{@code mvp-web} 的默认代理目标是 <b>8088</b>（站 32 与各验证脚本一起迁的）；</li>
 *   <li>{@code mvp-admin} 还留着 <b>8093</b>（站 24~30 期间的本地 dev 实例端口，
 *       那个实例早停了）⇒ 所有 {@code /api/*} 请求 <b>502 Bad Gateway</b>。</li>
 * </ul>
 * <p>⇒ 这类漂移<b>没有任何测试会报警</b>：前端测试不打真实后端，
 * 后端测试也不知道前端代理指向谁 ⇒ 只能靠一条「两个配置不许分叉」的断言守住。</p>
 *
 * <p>⚠️ 本测试读的是<b>配置文本</b>而不是 import 配置对象 ——
 * 因为 {@code vite.config.ts} 导出的是函数（依赖 mode），
 * 跨 package import 会把两个工程的依赖树搅在一起（更脆）。</p>
 */
describe('代理端口口径', () => {
  // ⚠️ 用 process.cwd()（vitest 的工作目录 = 包根 = mvp-admin）而不是 import.meta.url
  //   —— happy-dom 环境下 import.meta.url 不是 file: URL，fileURLToPath 会抛。
  const adminSrc = readFileSync(join(process.cwd(), 'vite.config.ts'), 'utf8')
  const webSrc = readFileSync(join(process.cwd(), '..', 'mvp-web', 'vite.config.ts'), 'utf8')

  /** 取 "VITE_API_TARGET || 'http://localhost:PORT'" 里的 PORT。 */
  function defaultPort(src: string): string | undefined {
    return src.match(/VITE_API_TARGET\s*\|\|\s*'http:\/\/localhost:(\d+)'/)?.[1]
  }

  it('mvp-admin 与 mvp-web 的默认代理端口一致', () => {
    const admin = defaultPort(adminSrc)
    const web = defaultPort(webSrc)
    expect(admin, 'mvp-admin 的默认代理端口没解析出来 —— 配置写法变了？').toBeDefined()
    expect(web, 'mvp-web 的默认代理端口没解析出来 —— 配置写法变了？').toBeDefined()
    expect(admin).toBe(web)
  })

  it('默认端口是 8088（用户实际在用的实例；8093 的实例已停用）', () => {
    expect(defaultPort(adminSrc)).toBe('8088')
  })

  it('★ 配置里不再残留已停用的 8093（它是「幽灵端口」的来源）', () => {
    const proxyLines = adminSrc
      .split('\n')
      .filter((line) => line.includes('VITE_API_TARGET') && !line.trimStart().startsWith('*'))
    for (const line of proxyLines) {
      expect(line, '代理默认目标里不该再出现 8093：' + line).not.toContain('8093')
    }
  })
})
