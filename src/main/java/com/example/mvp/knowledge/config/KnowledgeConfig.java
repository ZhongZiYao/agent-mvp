package com.example.mvp.knowledge.config;

import com.example.mvp.knowledge.KnowledgeProperties;
import com.example.mvp.knowledge.mq.ChunkTaskDispatcher;
import com.example.mvp.knowledge.mq.RocketMqChunkTaskDispatcher;
import com.example.mvp.knowledge.parser.DocumentParser;
import com.example.mvp.knowledge.parser.TikaDocumentParser;
import com.example.mvp.knowledge.storage.FileStorage;
import com.example.mvp.knowledge.storage.MinioFileStorage;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ★ 站 28：<b>知识管理面的装配</b>。
 *
 * <h3>★ 为什么整块挂在 {@code mvp.knowledge.enabled} 下（默认关）</h3>
 * <p>这个面需要<b>两个外部依赖</b>：MinIO（存文件）+ RocketMQ（异步切块）。
 * 本项目一贯的纪律是「<b>少一个外部依赖也能跑</b>」⇒ 默认关，
 * 开了才要求这两个服务在位。</p>
 *
 * <p>★ 开了但依赖没起怎么办：上传接口会明确报「未接入对象存储」，
 * 切块任务投递失败会留在 PENDING（可手动重发）⇒ <b>不静默、不假装成功</b>。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "mvp.knowledge.enabled", havingValue = "true")
public class KnowledgeConfig {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeConfig.class);

    /** 文件存储（MinIO）。 */
    @Bean
    public FileStorage fileStorage(KnowledgeProperties properties) {
        return new MinioFileStorage(properties);
    }

    /** 文档解析（Tika 多格式 → 纯文本）。 */
    @Bean
    public DocumentParser documentParser() {
        return new TikaDocumentParser();
    }

    /**
     * 切块任务派发。
     *
     * <p>★ 用 {@code ObjectProvider} 而不是直接注入 {@code RocketMQTemplate}：
     * 没配 {@code rocketmq.name-server} 时那个 Bean 根本不存在 ⇒ 直接注入会让
     * <b>应用起不来</b>；用 Provider 则可以优雅退回「同步切块」。</p>
     */
    @Bean
    public ChunkTaskDispatcher chunkTaskDispatcher(ObjectProvider<RocketMQTemplate> templates,
                                                   KnowledgeProperties properties) {
        RocketMQTemplate template = templates.getIfAvailable();
        if (template == null) {
            log.info("[knowledge] 未配置 RocketMQ —— 切块改为【同步】执行（功能不缺，只是上传慢一点）");
            return (docId, mode) -> false;   // 一律「没投出去」⇒ 管理面自动退回同步
        }
        return new RocketMqChunkTaskDispatcher(template, properties);
    }
}
