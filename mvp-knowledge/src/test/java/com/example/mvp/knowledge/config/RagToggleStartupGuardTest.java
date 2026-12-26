package com.example.mvp.knowledge.config;

import com.example.mvp.knowledge.mapper.KnowledgeDocumentMapper;
import com.example.mvp.knowledge.mapper.KnowledgeMapper;
import com.example.mvp.knowledge.chunk.ChunkerProperties;
import com.example.mvp.knowledge.chunk.ChunkingService;
import com.example.mvp.knowledge.parser.registry.ParserRegistry;
import com.example.mvp.knowledge.management.KnowledgeChunkWriter;
import com.example.mvp.knowledge.management.KnowledgeIndexService;
import com.example.mvp.core.storage.FileStorage;
import com.example.mvp.knowledge.retrieval.KnowledgeIngestService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.verify;

/**
 * ★ 站 63：<b>RAG 开关的门禁</b> —— 「关掉向量检索」必须能照常启动。
 *
 * <h3>这是 bug，不是设计</h3>
 * <p>{@code RagConfig} 的注释自己写着：
 * 「没有数据库 / 关掉 RAG 时，应用要<b>照常起来</b> —— 不装向量检索也能跑」。</p>
 * <p>可实测：{@code mvp.rag.enabled=false} 时，
 * {@code KnowledgeIndexService}（条件 = {@code mvp.knowledge.enabled}）
 * 的构造器要 {@code KnowledgeIngestService}（条件 = {@code mvp.rag.enabled}）
 * ⇒ <b>两个开关不是同一个</b> ⇒ 找不到 bean ⇒
 * {@code NoSuchBeanDefinitionException} ⇒ <b>整个应用起不来</b>。</p>
 *
 * <p>修法：那个依赖改成<b>可选</b>（{@code @Nullable}）⇒ 没有它就只写块行、
 * 跳过向量写入 ⇒ <b>降级而不是起不来</b>。</p>
 *
 * <p>★ 为什么用 {@code ApplicationContextRunner} 而不是 {@code @SpringBootTest}：
 * 本项目的纪律是「单测不启 Spring 上下文」（站 22 的门禁也是这么做的）⇒
 * 这里只把<b>出问题的那几个 Bean</b>装起来，不牵动整个应用。</p>
 */
class RagToggleStartupGuardTest {

    /** 知识侧那 7 个依赖的假实现（不连库、不烧 token）。 */
    private ApplicationContextRunner runner(String... ragAndKnowledge) {
        return new ApplicationContextRunner()
                .withUserConfiguration(KnowledgeIndexService.class, PropertiesConfig.class)
                .withPropertyValues(ragAndKnowledge)
                .withBean(KnowledgeDocumentMapper.class, () -> Mockito.mock(KnowledgeDocumentMapper.class))
                .withBean(KnowledgeMapper.class, () -> Mockito.mock(KnowledgeMapper.class))
                .withBean(FileStorage.class, () -> Mockito.mock(FileStorage.class))
                .withBean(ParserRegistry.class, () -> Mockito.mock(ParserRegistry.class))
                .withBean(ChunkingService.class, () -> Mockito.mock(ChunkingService.class))
                .withBean(KnowledgeChunkWriter.class, () -> Mockito.mock(KnowledgeChunkWriter.class));
    }

    @Test
    @DisplayName("★ mvp.rag.enabled=false ⇒ 应用必须能起来（向量路关掉不该拖挂启动）")
    void ragOffStillStarts() {
        runner("mvp.knowledge.enabled=true", "mvp.rag.enabled=false", "mvp.datasource.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(KnowledgeIndexService.class);
            // ★ 没有向量路时，那个可选依赖应当是【缺席】而不是【装配失败】
            assertThat(context).doesNotHaveBean(KnowledgeIngestService.class);
        });
    }

    @Test
    @DisplayName("★ mvp.rag.enabled=true ⇒ 照旧注入向量入库服务（修 bug 不能把向量路改没了）")
    void ragOnStillWiresIngestService() {
        // ★ 注意 mvp.datasource.enabled 也得给 true ——
        //   KnowledgeIngestService 的条件是两个开关【都要 true】；
        //   而【程序化注册的 @Component 也会被条件求值】（ConfigurationClassPostProcessor
        //   会把任何「配置候选」的定义都走一遍条件）⇒ 少一个开关，bean 直接不注册。
        runner("mvp.knowledge.enabled=true", "mvp.rag.enabled=true", "mvp.datasource.enabled=true")
                .withBean(KnowledgeIngestService.class, () -> Mockito.mock(KnowledgeIngestService.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(KnowledgeIndexService.class);
                    assertThat(context).hasSingleBean(KnowledgeIngestService.class);
                });
    }

    @Test
    @DisplayName("★ 没有向量入库服务时，删文档仍能删块行（不 NPE）")
    void deleteDocumentWithoutVectorRoute() {
        KnowledgeChunkWriter writer = Mockito.mock(KnowledgeChunkWriter.class);
        KnowledgeIndexService service = new KnowledgeIndexService(
                null, null, null, null, null, null, null, writer);

        assertThatCode(() -> service.deleteDocument("doc-1")).doesNotThrowAnyException();
        verify(writer).delete("doc-1");
    }

    /** 只为把 {@link ChunkerProperties} 注册成 Bean（正式环境由配置装配）。 */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ChunkerProperties.class)
    static class PropertiesConfig {
    }
}
