package com.example.mvp.observability;

/**
 * ★ 站 72：轮次留痕的落库口（窄接口）。
 *
 * <p>为什么是接口：单测要能在<b>零外部依赖</b>下验证中间件的行为
 * （不连数据库就能断言「这一轮落了几行、记了什么」），
 * 而生产走 MyBatis ⇒ 与项目里 {@code SlotFillingStore} 同一套做法。</p>
 *
 * <p>⚠️ <b>落库失败绝不能影响对话</b>：可观测性是「锦上添花」，
 * 观测数据丢了顶多少一条记录；对话挂了是用户可见的事故。
 * 失败只记日志。</p>
 */
public interface TurnTraceSink {

    /** 落一轮的留痕（一轮一行 + 每次工具调用一行）。 */
    void save(TurnTraceCollector collector);
}
