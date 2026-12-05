import type { ChatReply, ChatRequest } from '@/types/api'
import { describeFailure } from './http'

/**
 * 聊天接入 —— <b>只有同步一条路</b>。
 *
 * <p>改造前这里有三条（同步 / SSE / WS）。本 demo 只留同步：
 * Agent 的心智模型（装配 → 工具 → 治理 → 出站）在同步路径上一点不缺，
 * 而流式通道带来的是接入层复杂度（帧协议、心跳、重连、受理回执）。
 */

/** 同步问一句。 */
export async function chatSync(request: ChatRequest): Promise<ChatReply> {
  const response = await fetch('/api/chat', {
    method: 'POST',
    // ⚠️ 必须显式写 charset=utf-8：中文 body 不带 charset 时，
    //    某些服务端会按 ISO-8859-1 解码，中文变成乱码。
    headers: { 'Content-Type': 'application/json; charset=utf-8' },
    body: JSON.stringify(request),
  })
  if (!response.ok) {
    throw new Error(`同步聊天失败：${await describeFailure(response)}`)
  }
  return (await response.json()) as ChatReply
}
