package com.example.mvp.common;

/**
 * 业务错误码 —— <b>按域分段，便于定位</b>。
 *
 * <p><b>分段约定</b>（与 ragent 的习惯一致）：</p>
 * <pre>
 *   0          成功
 *   100xx      通用 / 接入层
 *   200xx      会话与消息
 *   300xx      订单与退款
 *   400xx      知识库与检索
 *   500xx      Agent 运行时
 * </pre>
 *
 * <p><b>为什么错误码要集中在一个地方</b>：错误码散落在各处的字符串字面量里，
 * 迟早会出现两个接口返回同一个码但语义不同，或者前端把某个码写死在 if 里。
 * <b>集中定义 + 前端按段判断</b>，是这类问题的唯一解法。</p>
 */
public interface ErrorCode {

    /** 成功。 */
    int SUCCESS = 0;

    // ── 100xx：通用 / 接入层 ─────────────────────────────────────────

    /** 请求参数非法。 */
    int INVALID_PARAM = 10001;

    /** 未登录 / 会话归属校验失败 / 令牌过期。 */
    int UNAUTHORIZED = 10002;

    /** 请求被幂等拦截（重复提交）。 */
    int DUPLICATE_REQUEST = 10003;

    /**
     * ★ 站 28：权限不足（已登录，但角色不够）。
     *
     * <p>★ 刻意<b>不复用 10002/10003</b>：10002 是「未登录」、10003 已被
     * {@code DUPLICATE_REQUEST} 占用 ⇒ 403 得有自己的码，
     * 否则前端分不清「重新登录」与「你不是管理员」。</p>
     */
    int FORBIDDEN = 10005;

    /** 内部错误（兜底）。 */
    int INTERNAL_ERROR = 10004;

    // ── 110xx：账户与鉴权（站 9）─────────────────────────────────────

    /** 用户名已被占用。 */
    int USERNAME_TAKEN = 11001;

    /** 账户被禁用。 */
    int ACCOUNT_DISABLED = 11002;

    /** 并发会话数已达上限。 */
    int CONCURRENCY_LIMIT = 11003;

    /** 会话锁等待超时（同一会话的并发请求排队超时）。 */
    int SESSION_LOCK_TIMEOUT = 11004;

    // ── 200xx：会话与消息 ─────────────────────────────────────────────

    /** 会话不存在。 */
    int SESSION_NOT_FOUND = 20001;

    /** 会话已关闭。 */
    int SESSION_CLOSED = 20002;

    // ── 300xx：订单与退款 ─────────────────────────────────────────────

    /** 订单不存在。 */
    int ORDER_NOT_FOUND = 30001;

    /** 退款单不存在。 */
    int REFUND_NOT_FOUND = 30002;

    /** 订单状态不允许当前操作。 */
    int ORDER_STATUS_INVALID = 30003;

    // ── 400xx：知识库与检索 ───────────────────────────────────────────

    /** 知识库为空。 */
    int KNOWLEDGE_EMPTY = 40001;

    /** 检索未命中。 */
    int RETRIEVE_MISS = 40002;

    // ── 500xx：Agent 运行时 ───────────────────────────────────────────

    /** Agent 装配失败。 */
    int AGENT_ASSEMBLY_FAILED = 50001;

    /** Agent 调用失败。 */
    int AGENT_CALL_FAILED = 50002;

    /** 入站被治理拦截。 */
    int INPUT_REJECTED = 50003;
}
