import { del, get, post, put } from './http'
import type { UserPage } from '@/types/api'

/**
 * ★ 站 98：<b>账号与角色的管理 API</b>。
 *
 * <p>★ 全部走 {@link ./http} 的统一出入口（401 / 403 只有一处处理逻辑）。
 * <b>403 不会被吞成空列表</b> —— 抛出来，由界面显示「没有管理权限」。</p>
 */

/** 分页列账号（★ 返回里没有密码哈希）。 */
export function fetchUsers(
  limit = 20,
  offset = 0,
  keyword?: string,
): Promise<UserPage> {
  const query = new URLSearchParams({ limit: String(limit), offset: String(offset) })
  if (keyword) query.set('keyword', keyword)
  return get<UserPage>(`/api/admin/users?${query.toString()}`)
}

/** 建号（★ 角色由管理员显式指定）。 */
export function createUser(payload: {
  username: string
  password: string
  nickname?: string
  role?: string
}): Promise<{ userId: string; username: string; role: string }> {
  return post('/api/admin/users', payload)
}

/** 改角色 / 昵称。 */
export function updateUser(
  userId: string,
  payload: { role?: string; nickname?: string },
): Promise<{ userId: string; ok: boolean }> {
  return put(`/api/admin/users/${encodeURIComponent(userId)}`, payload)
}

/** 删账号（★ 后端不许删自己、不许删最后一个管理员）。 */
export function deleteUser(userId: string): Promise<{ userId: string; ok: boolean }> {
  return del(`/api/admin/users/${encodeURIComponent(userId)}`)
}

/** 改密码（★ 要验原密码 ⇒ 改完该用户所有旧令牌失效）。 */
export function changePassword(payload: {
  userId: string
  oldPassword: string
  newPassword: string
}): Promise<{ ok: boolean }> {
  return put('/api/admin/users/password', payload)
}
