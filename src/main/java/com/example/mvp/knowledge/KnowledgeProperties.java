package com.example.mvp.knowledge;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * ★ 站 28：<b>知识管理面</b>的装配参数（上传 → 解析 → 异步切块 → 索引）。
 *
 * <p>形状照 ragent 的知识管理面（两阶段：上传快、切块慢），
 * 但实现是自己的（它带 MinIO + RocketMQ + Tika 一整套，我们只要这三样）。</p>
 *
 * @param storageType     存储实现：minio / none（none ⇒ 上传功能不可用）
 * @param minioEndpoint   MinIO 端点
 * @param minioAccessKey  MinIO access key
 * @param minioSecretKey  MinIO secret key
 * @param minioBucket     bucket 名（不存在时自动建）
 * @param maxFileBytes    单文件大小上限（超了直接拒）
 * @param allowedMimeTypes 允许的 MIME（空 = 不限制；★ 解析器不支持的类型仍会被拒）
 * @param chunkTopic      异步切块的消息 topic
 * @param consumerGroup   消费者组
 * @param requestTimeout  单次请求的等待上限（超时 = 降级，不拖垮整轮对话）
 */
@ConfigurationProperties(prefix = "mvp.knowledge")
public record KnowledgeProperties(
        String storageType,
        String minioEndpoint,
        String minioAccessKey,
        String minioSecretKey,
        String minioBucket,
        Long maxFileBytes,
        String allowedMimeTypes,
        String chunkTopic,
        String consumerGroup,
        Duration requestTimeout) {

    private static final String DEFAULT_ENDPOINT = "http://127.0.0.1:9000";
    private static final String DEFAULT_BUCKET = "mvp-knowledge";
    private static final String DEFAULT_TOPIC = "mvp-knowledge-chunk";
    private static final String DEFAULT_GROUP = "mvp-knowledge-chunker";
    private static final long DEFAULT_MAX_BYTES = 10L * 1024 * 1024;

    public boolean storageEnabled() {
        return storageType != null && !storageType.isBlank() && !"none".equalsIgnoreCase(storageType);
    }

    public String resolvedMinioEndpoint() {
        return minioEndpoint == null || minioEndpoint.isBlank() ? DEFAULT_ENDPOINT : minioEndpoint.trim();
    }

    public String resolvedMinioAccessKey() {
        return minioAccessKey == null || minioAccessKey.isBlank() ? "minioadmin" : minioAccessKey.trim();
    }

    public String resolvedMinioSecretKey() {
        return minioSecretKey == null || minioSecretKey.isBlank() ? "minioadmin" : minioSecretKey.trim();
    }

    public String resolvedMinioBucket() {
        return minioBucket == null || minioBucket.isBlank() ? DEFAULT_BUCKET : minioBucket.trim();
    }

    public long resolvedMaxFileBytes() {
        return maxFileBytes == null || maxFileBytes <= 0 ? DEFAULT_MAX_BYTES : maxFileBytes;
    }

    public String resolvedChunkTopic() {
        return chunkTopic == null || chunkTopic.isBlank() ? DEFAULT_TOPIC : chunkTopic.trim();
    }

    public String resolvedConsumerGroup() {
        return consumerGroup == null || consumerGroup.isBlank() ? DEFAULT_GROUP : consumerGroup.trim();
    }

    public Duration resolvedRequestTimeout() {
        return requestTimeout == null || requestTimeout.isNegative()
                ? Duration.ofSeconds(10) : requestTimeout;
    }
}
