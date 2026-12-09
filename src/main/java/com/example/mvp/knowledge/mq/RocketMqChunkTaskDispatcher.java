package com.example.mvp.knowledge.mq;

import com.example.mvp.knowledge.KnowledgeProperties;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ★ 站 28：<b>RocketMQ 派发</b>（照 ragent 的做法：真 MQ + 消费者）。
 *
 * <h3>为什么异步是默认</h3>
 * <p>切块要做【解析 → 嵌入】（本地 embedding 一条要几百毫秒）⇒ 放在请求线程里
 * 会让上传接口变成一个「慢接口」，而且 embedding 服务一抖就把上传也拖挂。
 * ⇒ 上传只落库 + 发消息，<b>立刻返回</b>；真正的切块在消费者里做。</p>
 *
 * <p>★ 发消息失败<b>不抛</b>：文档行留在 {@code PENDING}，
 * 管理员可以用「重新切块」重发 ⇒ <b>消息丢了也能补</b>（消息只是「提醒」，
 * 真相在库里）。</p>
 */
public class RocketMqChunkTaskDispatcher implements ChunkTaskDispatcher {

    private static final Logger log = LoggerFactory.getLogger(RocketMqChunkTaskDispatcher.class);

    private final RocketMQTemplate rocketMQTemplate;
    private final KnowledgeProperties properties;

    public RocketMqChunkTaskDispatcher(RocketMQTemplate rocketMQTemplate, KnowledgeProperties properties) {
        this.rocketMQTemplate = rocketMQTemplate;
        this.properties = properties;
    }

    @Override
    public boolean dispatch(String docId, Mode mode) {
        if (mode == Mode.SYNC) {
            return true;   // 同步模式不走 MQ（由调用方当场做）
        }
        try {
            rocketMQTemplate.syncSend(properties.resolvedChunkTopic(), docId);
            log.info("[knowledge] 已投递切块任务：docId={} topic={}", docId, properties.resolvedChunkTopic());
            return true;
        } catch (Exception e) {
            // ★ 不抛：文档行留在 PENDING，管理员可以「重新切块」补上
            log.warn("[knowledge] 切块任务投递失败（{}）：docId={} —— 文档留在 PENDING，可手动重发",
                    e.getMessage(), docId);
            return false;
        }
    }
}
