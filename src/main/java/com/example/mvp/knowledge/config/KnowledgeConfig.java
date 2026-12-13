package com.example.mvp.knowledge.config;

import com.example.mvp.knowledge.KnowledgeProperties;
import com.example.mvp.knowledge.mq.ChunkTaskDispatcher;
import com.example.mvp.knowledge.mq.RocketMqChunkTaskDispatcher;
import com.example.mvp.knowledge.parser.MarkdownDocumentParser;
import com.example.mvp.knowledge.parser.MimeDetector;
import com.example.mvp.knowledge.parser.StructuredDocumentParser;
import com.example.mvp.knowledge.parser.TikaMimeDetector;
import com.example.mvp.knowledge.parser.TikaTextDocumentParser;
import com.example.mvp.knowledge.parser.mineru.MinerUClient;
import com.example.mvp.knowledge.parser.mineru.MinerUDocumentParser;
import com.example.mvp.knowledge.parser.mineru.MinerUPollingExecutor;
import com.example.mvp.knowledge.parser.mineru.MinerUProperties;
import com.example.mvp.knowledge.parser.mineru.MinerUResultUnpacker;
import com.example.mvp.knowledge.parser.mineru.tasks.MinerUTasksClient;
import com.example.mvp.knowledge.parser.mineru.tasks.MinerUTasksDocumentParser;
import com.example.mvp.knowledge.parser.registry.ParserRegistry;
import com.example.mvp.knowledge.storage.FileStorage;
import com.example.mvp.knowledge.storage.MinioFileStorage;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * ★ 站 28：<b>知识管理面的装配</b>。
 *
 * <h3>★ 站 30：解析层从「一个 Tika 解析器」变成「按 MIME 路由的解析器注册表」</h3>
 * <pre>
 *   上传字节 → MimeDetector（探测 MIME）
 *            → ParserRegistry.require(mime)  ← 认领它的那个解析器
 *            → 结构化 Block 列表（标题/段落/列表/表格/图/代码）
 *            → 分块内核（按类型切 → 按标题分节打包 → 装配）
 * </pre>
 *
 * <p>★ <b>PDF / Word / PPT 走 MinerU</b>（照 ragent 原样）：
 * Tika 只抽纯文本，会把 PDF 按<b>视觉行</b>碎成一片
 * （实测 3 页政策 PDF → 18 条碎片，句子被拦腰截断）；
 * MinerU 把版面还原成 Markdown ⇒ 才有标题/段落/表格这些结构可切。
 * <b>没配 API Key 时 PDF 上传会明确失败，不会退回 Tika</b>（退回就是被否定的做法）。</p>
 *
 * <h3>★ 为什么整块挂在 {@code mvp.knowledge.enabled} 下（默认关）</h3>
 * <p>这个面需要<b>两个外部依赖</b>：MinIO（存文件）+ RocketMQ（异步切块）。
 * 本项目一贯的纪律是「<b>少一个外部依赖也能跑</b>」⇒ 默认关，
 * 开了才要求这两个服务在位。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "mvp.knowledge.enabled", havingValue = "true")
@EnableConfigurationProperties(MinerUProperties.class)
public class KnowledgeConfig {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeConfig.class);

    /** 文件存储（MinIO）。 */
    @Bean
    public FileStorage fileStorage(KnowledgeProperties properties) {
        return new MinioFileStorage(properties);
    }

    /** MIME 探测（上传时用它判断「这是什么文件」）。 */
    @Bean
    public MimeDetector mimeDetector() {
        return new TikaMimeDetector();
    }

    // ── 解析器（★ 都不带 Spring 注解，在这里显式注册：避免双份注册导致注入歧义）──

    /** Markdown / txt：commonmark AST → 结构化 Block。 */
    @Bean
    public StructuredDocumentParser markdownDocumentParser() {
        return new MarkdownDocumentParser();
    }

    /** 文本长尾（HTML / JSON / XML / RTF）：Tika → 按空行分段 → ParagraphBlock。 */
    @Bean
    public StructuredDocumentParser tikaTextDocumentParser() {
        return new TikaTextDocumentParser();
    }

    // ── MinerU（版面解析）：SaaS 与自建是【两套接口】，只能启用其中一套 ──
    //   ★ 两条实现认领同一批 MIME ⇒ 解析器注册表会因「键冲突」拒绝同时存在，
    //     所以这里按 mvp.mineru.self-hosted 二选一。

    /** 自建 MinerU（官方 4.1.0 的 {@code /v1/tasks}）：清单提交 → PUT → 轮询 → 每文件 result_url。 */
    @Bean
    @ConditionalOnProperty(name = "mvp.mineru.self-hosted", havingValue = "true")
    public StructuredDocumentParser minerUTasksDocumentParser(MinerUProperties properties) {
        log.info("[knowledge] 版面解析走【自建 MinerU】（Tasks API）addr={}",
                properties.getSelfHostedApiUrl());
        return new MinerUTasksDocumentParser(new MinerUTasksClient(properties),
                new MinerUResultUnpacker(), properties);
    }

    /** SaaS MinerU 的客户端（只有走 SaaS 时才需要）。 */
    @Bean
    @ConditionalOnProperty(name = "mvp.mineru.self-hosted", havingValue = "false", matchIfMissing = true)
    public MinerUClient minerUClient(MinerUProperties properties) {
        return new MinerUClient(properties);
    }

    @Bean
    @ConditionalOnProperty(name = "mvp.mineru.self-hosted", havingValue = "false", matchIfMissing = true)
    public MinerUPollingExecutor minerUPollingExecutor(MinerUClient client, MinerUProperties properties) {
        return new MinerUPollingExecutor(client, properties);
    }

    @Bean
    @ConditionalOnProperty(name = "mvp.mineru.self-hosted", havingValue = "false", matchIfMissing = true)
    public StructuredDocumentParser minerUDocumentParser(MinerUClient client,
                                                         MinerUPollingExecutor polling,
                                                         MinerUProperties properties) {
        if (properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            if (properties.isAgentApiEnabled()) {
                log.info("[knowledge] 未配置 MinerU API Key —— PDF/Word/PPT 改走【Agent 轻量 API】"
                        + "（免登录、≤10MB/≤20页；★ 仍然是 Markdown，不是退回 Tika 那种碎行解析）");
            } else {
                log.warn("[knowledge] 未配置 MinerU API Key 且已关闭 Agent 轻量 API —— "
                        + "PDF/Word/PPT 上传会失败并提示配置 MVP_MINERU_API_KEY");
            }
        }
        return new MinerUDocumentParser(client, polling, new MinerUResultUnpacker(), properties);
    }

    /**
     * 解析器注册表：{@code (MIME × 档位) → 解析器}。
     *
     * <p>★ 它的 {@code @PostConstruct selfCheck()} 会在启动时校验
     * 「对外声明支持的扩展名都被某个解析器精确认领」⇒ 漏认领一个扩展名，<b>启动即失败</b>
     * （而不是运行期静默落到通配兜底、产出垃圾文本）。</p>
     */
    @Bean
    public ParserRegistry parserRegistry(List<StructuredDocumentParser> parsers) {
        return new ParserRegistry(parsers);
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
        // ★ 站 34：把「异步真的在跑」这件事在启动日志里喊出来 ——
        //   之前只有「没配」的那一句有日志 ⇒ 配好了反而看不出异步是否生效
        //   （判据：这条日志出现 + RocketMQ 消费组 mvp-knowledge-chunker 有在线消费者）。
        log.info("[knowledge] RocketMQ 已接入 —— 切块走【异步】消息通道（topic={} group={}）",
                properties.resolvedChunkTopic(), properties.resolvedConsumerGroup());
        return new RocketMqChunkTaskDispatcher(template, properties);
    }
}
