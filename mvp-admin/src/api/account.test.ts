import { beforeEach, describe, expect, it, vi } from 'vitest'
import { login } from './account'
import { getToken, clearAuth } from './auth'

/**
 * ★ 站 98：<b>非管理员不能登入管理台</b>。
 *
 * <p>★ 钉两件事：</p>
 * <ol>
 *   <li>非 ADMIN 的账号 <b>登录被拒</b>（不是「登录成功但什么都看不到」）；</li>
 *   <li>被拒时 <b>本地不落 token</b> —— token 落到 localStorage
 *       就等于「人已经进来了，只是把门藏起来」。</li>
 * </ol>
 */

/** 让 fetch 返回一个登录成功响应。 */
function stubLoginReply(role: string): void {
  const body = {
    code: 0,
    message: 'ok',
    data: {
      userId: 'u-1',
      username: 'alice',
      nickname: 'Alice',
      token: 'token-abc',
      expireSeconds: 3600,
      role,
    },
  }
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => new Response(JSON.stringify(body), { status: 200 })),
  )
}

describe('管理台登录', () => {
  beforeEach(() => {
    clearAuth()
    vi.unstubAllGlobals()
  })

  it('管理员登录成功并留下令牌', async () => {
    stubLoginReply('ADMIN')

    const user = await login('alice', 'pw123456')

    expect(user.role).toBe('ADMIN')
    expect(getToken()).toBe('token-abc')
  })

  it('★ 非管理员登录被拒绝', async () => {
    stubLoginReply('USER')

    await expect(login('bob', 'pw123456')).rejects.toThrow(/管理台权限/)
  })

  it('★ 被拒时本地不落令牌（否则等于已经进来了）', async () => {
    stubLoginReply('USER')

    await expect(login('bob', 'pw123456')).rejects.toThrow()

    expect(getToken()).toBeNull()
  })
})
