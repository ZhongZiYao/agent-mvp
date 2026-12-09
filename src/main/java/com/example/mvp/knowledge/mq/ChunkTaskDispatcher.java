package com.example.mvp.knowledge.mq;

/**
 * ★ 站 28：<b>切块任务的派发端口</b>。
 *
 * <h3>为什么要一个端口（而不是直接写 RocketMQ）</h3>
 * <ul>
 *   <li><b>生产</b>：走 RocketMQ（照 ragent 的做法：真 MQ + 消费者 ⇒ 有重试、有死信）；</li>
 *   <li><b>同步</b>：当场在当前线程做（dev / 单测 / RocketMQ 挂了的兜底）——
 *       「上传后等 3 秒就查得到」这个体验不能只依赖 MQ 活着。</li>
 * </ul>
 */
public interface ChunkTaskDispatcher {

    /** 派发方式：异步（消息）/ 同步（当前线程）。 */
    enum Mode {
        ASYNC,
        SYNC
    }

    /**
     * 派发一次切块任务。
     *
     * @param docId 文档 id
     * @param mode  异步还是同步
     * @return true = 已受理（同步模式下已完成）
     */
    boolean dispatch(String docId, Mode mode);
}
