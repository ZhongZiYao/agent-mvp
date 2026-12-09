package com.example.mvp.knowledge.mq;

import com.example.mvp.knowledge.service.KnowledgeAdminService;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * ★ 站 28：<b>切块任务的消费者</b>（真 MQ + 消费者，照 ragent 的做法）。
 *
 * <h3>为什么是 MQ 而不是「上传接口里同步做」</h3>
 * <p>切块要做【解析 → 嵌入】（本地 embedding 一条几百毫秒）⇒ 放在请求线程里
 * 会把上传变成慢接口，而且 embedding 服务一抖就把上传也拖挂。</p>
 *
 * <h3>★ 失败语义</h3>
 * <p>抛异常 ⇒ RocketMQ <b>重试</b>（默认 16 次，指数退避）⇒
 * 临时故障（embedding 服务重启、MinIO 抖动）会自己恢复；
 * 最终仍失败 ⇒ 进死信队列，文档行上留着 {@code last_error} 供人工排查。</p>
 */
@Component
@ConditionalOnProperty(name = "mvp.knowledge.enabled", havingValue = "true")
// ★ 只有真的配了名字服务器才注册消费者 —— 否则容器启动会一直连不上并刷错误日志
@ConditionalOnProperty(name = "rocketmq.name-server")
@RocketMQMessageListener(
        topic = "${mvp.knowledge.chunk-topic:mvp-knowledge-chunk}",
        consumerGroup = "${mvp.knowledge.consumer-group:mvp-knowledge-chunker}")
public class KnowledgeChunkConsumer implements RocketMQListener<String> {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeChunkConsumer.class);

    private final KnowledgeAdminService adminService;

    public KnowledgeChunkConsumer(KnowledgeAdminService adminService) {
        this.adminService = adminService;
    }

    @Override
    public void onMessage(String docId) {
        log.info("[knowledge] 收到切块任务：docId={}", docId);
        // ★ 文档可能已经被删了（先删文档、后收到旧消息）⇒ 安静跳过。
        //   【实测】不跳过的话，RocketMQ 会按退避重试 16 次，每次都报「文档不存在」——
        //   纯噪声，而且会把真正的失败淹没在重试里。
        if (!adminService.exists(docId)) {
            log.info("[knowledge] 文档已不存在（可能已删除）—— 跳过：docId={}", docId);
            return;
        }
        // ★ 失败要抛出去 ⇒ RocketMQ 会重试（临时故障自愈）；文档行上的 last_error 同步落库
        adminService.runIndex(docId, "mq");
    }
}
