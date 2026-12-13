package com.example.mvp.knowledge.storage;

import com.example.mvp.knowledge.KnowledgeProperties;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.util.UUID;

/**
 * ★ 站 28：<b>MinIO 实现</b>（与客户项目同款客户端）。
 *
 * <h3>URL 形态</h3>
 * <p>{@code minio://<bucket>/<key>} —— <b>不是</b> http URL：
 * 存库的是「可反查的引用」，不是「外网可访问的地址」；
 * 取文件时按这个引用还原（端点 + bucket + key）。
 * ⇒ 换端点（内网 → 外网）不影响已入库的引用。</p>
 *
 * <h3>bucket 不存在就建</h3>
 * <p>少一步人工准备；并发建 bucket 时 MinIO 会报「已存在」⇒ 吞掉那个错即可。</p>
 */
public class MinioFileStorage implements FileStorage {

    private static final Logger log = LoggerFactory.getLogger(MinioFileStorage.class);

    private final MinioClient client;
    private final String bucket;

    public MinioFileStorage(KnowledgeProperties properties) {
        this.client = MinioClient.builder()
                .endpoint(properties.resolvedMinioEndpoint())
                .credentials(properties.resolvedMinioAccessKey(), properties.resolvedMinioSecretKey())
                .build();
        this.bucket = properties.resolvedMinioBucket();
    }

    @Override
    public boolean available() {
        try {
            ensureBucket();
            return true;
        } catch (Exception e) {
            log.warn("[knowledge] MinIO 不可用（{}）—— 上传功能将报「未接入对象存储」", e.getMessage());
            return false;
        }
    }

    @Override
    public String put(String key, InputStream content, String contentType) {
        try {
            ensureBucket();
            // ⚠️ 长度未知（InputStream 没有 size）⇒ 用 -1 让 MinIO 分块上传
            client.putObject(PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(key)
                    .stream(content, -1, 10 * 1024 * 1024)
                    .contentType(contentType == null || contentType.isBlank()
                            ? "application/octet-stream" : contentType)
                    .build());
            return url(key);
        } catch (Exception e) {
            throw new IllegalStateException("对象存储写入失败：" + e.getMessage(), e);
        }
    }

    @Override
    public InputStream get(String url) {
        String[] parts = parse(url);
        try {
            return client.getObject(GetObjectArgs.builder()
                    .bucket(parts[0])
                    .object(parts[1])
                    .build());
        } catch (Exception e) {
            throw new IllegalStateException("对象存储读取失败：" + e.getMessage(), e);
        }
    }

    @Override
    public void delete(String url) {
        if (url == null || url.isBlank()) {
            return;
        }
        String[] parts = parse(url);
        try {
            client.removeObject(RemoveObjectArgs.builder()
                    .bucket(parts[0])
                    .object(parts[1])
                    .build());
        } catch (Exception e) {
            // ★ 站 35：**不再吞异常** —— 吞掉的话管理台会显示「已移除」而对象还留在桶里，
            //   管理员既看不见也清不掉（管理台只列 DB 里的文档）⇒ 对象存储只增不减。
            //   抛出去 ⇒ 调用方把「文档已删、原文件没删」如实告知管理员。
            //   ⚠️ 「对象不存在」不算错（MinIO/S3 的 removeObject 对不存在的对象不报错）⇒ 幂等仍成立。
            throw new IllegalStateException("对象存储删除失败：" + e.getMessage(), e);
        }
    }

    /** 生成一个新的对象名（带 docId 前缀，便于按文档清理）。 */
    public static String newObjectKey(String docId, String originalFilename) {
        String safeName = originalFilename == null || originalFilename.isBlank()
                ? "upload.bin"
                : originalFilename.replaceAll("[^A-Za-z0-9._\\-]", "_");
        return docId + "/" + UUID.randomUUID().toString().substring(0, 8) + "-" + safeName;
    }

    private String url(String key) {
        return "minio://" + bucket + "/" + key;
    }

    /** {@code minio://bucket/key} → [bucket, key]；格式不对时抛（说明是脏数据）。 */
    private String[] parse(String url) {
        if (url == null || !url.startsWith("minio://")) {
            throw new IllegalArgumentException("不是本存储的 URL：" + url);
        }
        String rest = url.substring("minio://".length());
        int slash = rest.indexOf('/');
        if (slash <= 0 || slash == rest.length() - 1) {
            throw new IllegalArgumentException("URL 格式不对：" + url);
        }
        return new String[]{rest.substring(0, slash), rest.substring(slash + 1)};
    }

    private void ensureBucket() throws Exception {
        boolean exists = client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
        if (!exists) {
            try {
                client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                log.info("[knowledge] 已创建 MinIO bucket：{}", bucket);
            } catch (Exception e) {
                // 并发创建时另一个实例已经建好 ⇒ 不算错
                if (!client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
                    throw e;
                }
            }
        }
    }
}
