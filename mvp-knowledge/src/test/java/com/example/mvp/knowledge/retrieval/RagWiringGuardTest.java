package com.example.mvp.knowledge.retrieval;

import com.example.mvp.core.config.RagProperties;
import com.example.mvp.core.config.RerankProperties;
import com.example.mvp.knowledge.config.RagConfig;
import com.example.mvp.knowledge.management.KnowledgeService;
import com.example.mvp.knowledge.retrieval.HybridPolicySearch;
import com.example.mvp.knowledge.retrieval.PgVectorPolicySearch;
import com.example.mvp.knowledge.retrieval.PolicySearch;
import com.example.mvp.knowledge.retrieval.RerankedPolicySearch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ★ 站 22：<b>RAG 装配门禁</b> —— 「按类型注入的接口不能有多个候选」。
 *
 * <h3>为什么要有这道门禁</h3>
 * <p>【实测，2026-12-09】站 22 加了「向量路」与「混合检索路」两个 Bean，
 * <b>两个都是 {@code PolicySearch} 的实现</b> ⇒ 工具层
 * （{@code MvpAgentFactory#wireStation14Tools} 用 {@code ObjectProvider<PolicySearch>}）
 * 启动时直接报：</p>
 * <pre>
 *   A component required a single bean, but 2 were found:
 *     - policyVectorSearch: defined by ... RagConfig
 *     - policySearch: defined by ... RagConfig
 * </pre>
 *
 * <p>而<b>全部单测是绿的</b> —— 因为本项目<b>没有任何用例启动 Spring 上下文</b>
 * （没有 {@code @SpringBootTest}），装配问题只有真机启动才看得见。
 * 这正是站 11 那道「构造器注入门禁」解决的同一类问题
 * （单元测试看不见、只有启动才炸）⇒ 这里用同样的思路补上门禁：
 * <b>把真实装配层启动一遍</b>，让歧义在测试阶段就红。</p>
 *
 * <p>⚠️ 本用例<b>不连数据库</b>：{@code spring.datasource.url} 指向一个必然拒绝连接的
 * 端口 ⇒ 框架的 {@code PgVectorStore} 建不起来 ⇒ {@code RagConfig} 按设计降级成
 * {@code UnavailableVectorStore}（这本身也是被测行为之一）。</p>
 */
class RagWiringGuardTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(RagConfig.class, PropertiesConfig.class)
            .withPropertyValues(
                    "mvp.rag.enabled=true",
                    "mvp.datasource.enabled=true",
                    // 必然连不上的地址：只为了触发「向量库不可用 ⇒ 降级」这条分支
                    "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/none?connectTimeout=1",
                    "spring.datasource.username=nobody",
                    "spring.datasource.password=nobody")
            .withBean("knowledgeService", KnowledgeService.class,
                    () -> Mockito.mock(KnowledgeService.class));

    @Test
    @DisplayName("★ PolicySearch 按类型注入必须唯一（多候选 ⇒ 启动期 NoUniqueBeanDefinitionException）")
    void policySearchResolvesUniquely() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();

            // ⚠️ 这正是工具层的注入方式（ObjectProvider<PolicySearch>.getIfAvailable()）：
            //   两个候选且没有 @Primary ⇒ 这里就抛 NoUniqueBeanDefinitionException。
            PolicySearch resolved = context.getBeanProvider(PolicySearch.class).getIfAvailable();
            assertThat(resolved).isNotNull();
            // 工具层要的是【完整检索链路】（站 23 起是 融合 → 精排 → 闸门），不是裸向量路
            assertThat(resolved).isInstanceOf(RerankedPolicySearch.class);
        });
    }

    @Test
    @DisplayName("★ 向量路仍可按具体类型取到（混合检索的内部依赖）")
    void vectorRouteStillResolvableByConcreteType() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(PgVectorPolicySearch.class)).isNotNull();
            // 事实记录：PolicySearch 类型下确实有三个候选（向量路 / 混合路 / 精排路），
            // 靠 @Primary 消歧 —— 这正是站 22 踩过的坑，候选只会越来越多
            assertThat(context.getBeanNamesForType(PolicySearch.class)).hasSize(3);
        });
    }

    @Test
    @DisplayName("★ 向量库连不上时降级成 UnavailableVectorStore 而不是启动失败")
    void vectorStoreDegradesInsteadOfFailingStartup() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            // 降级后向量路依然存在（检索时才抛异常），检索层据此区分
            // 「没命中」与「检索不可用」
            assertThat(context.getBeanNamesForType(PgVectorPolicySearch.class)).hasSize(1);
        });
    }

    /** 只为把 {@link RagProperties} / {@link RerankProperties} 注册成 Bean（正式环境由 ModelConfiguration 统一注册）。 */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({RagProperties.class, RerankProperties.class})
    static class PropertiesConfig {
    }
}
