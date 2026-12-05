/**
 * HTTP 小工具。
 *
 * <p><b>为什么不用 axios</b>：本前端只有一个 HTTP 调用（同步聊天），
 * 加一个 HTTP 客户端库的收益低于它的依赖成本。
 */

/** 统一的失败信息：把状态码与响应体一起带上，便于排错。 */
export async function describeFailure(response: Response): Promise<string> {
  let body = ''
  try {
    body = await response.text()
  } catch {
    body = '<响应体读取失败>'
  }
  return `HTTP ${response.status} ${response.statusText}${body ? ` — ${body}` : ''}`
}
