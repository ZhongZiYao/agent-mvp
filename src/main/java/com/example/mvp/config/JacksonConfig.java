package com.example.mvp.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

/**
 * 显式声明 {@link ObjectMapper} Bean。
 *
 * <p><b>踩到的坑，以及它背后那个 Boot 4 的大变化</b>：
 * <pre>
 *   No qualifying bean of type 'com.fasterxml.jackson.databind.ObjectMapper' available
 * </pre>
 *
 * <p>根因不是「WebFlux 不给 ObjectMapper」，而是 —— <b>Spring Boot 4 迁到 Jackson 3 了</b>：
 * <pre>
 *   spring-boot-starter-jackson:4.1.3
 *     └── spring-boot-jackson:4.1.3
 *           └── tools.jackson.core:jackson-databind:3.1.8     ← Jackson 3，坐标前缀变了
 * </pre>
 * Boot 4 把 Jackson 自动配置从 {@code spring-boot-autoconfigure} 拆到了独立的
 * {@code spring-boot-jackson} 模块，且那个 {@code JacksonAutoConfiguration}
 * 产出的是 <b>Jackson 3 的 {@code tools.jackson.databind.ObjectMapper}</b>。
 * 而 {@code com.fasterxml.jackson.core:jackson-databind}（Jackson 2）
 * 在这里只是 {@code agentscope-harness} 传递进来的<b>共存产物</b>，没有任何自动配置会给它建 bean。
 *
 * <p><b>对照 customer_work</b>：那边是 <b>Boot 3.2.5</b>（Jackson 2 时代），
 * {@code JacksonAutoConfiguration} 就在 {@code spring-boot-autoconfigure} 里，
 * 产出的正是 {@code com.fasterxml.jackson.databind.ObjectMapper}，所以那边能直接注入。
 * <b>同一个类名，在 Boot 3 与 Boot 4 下由不同的自动配置提供</b> —— 这是升级时的高发坑。
 *
 * <p><b>demo 这里选 Jackson 2 而不是 Jackson 3</b>：理由是对照性 ——
 * customer_work 全程用 {@code com.fasterxml.jackson.databind.ObjectMapper}，
 * demo 用同一套 API，读者能一行行对得上。
 *
 * <h3>⚠️ 站 6 的一次误判与更正（留作记录）</h3>
 * <p>真机验证时曾出现「传中文一律 400、传英文正常」的现象，
 * 一度怀疑是 <b>Jackson 2 / 3 大版本不匹配</b>，并把本类改成了 Jackson 3 的
 * {@code JsonMapper}。<b>实测证明那是误判</b>：
 * A/B 对照（改前 / 改后 / 改动前的原始版本）三者行为<b>完全一致</b>，
 * 而真正的原因是 <b>Git Bash 的 {@code curl -d} 会把中文按本地编码发送</b>，
 * 不是 UTF-8 字节 —— 改用 {@code --data-binary} 或 Python 的 UTF-8 请求体立刻就通了。</p>
 *
 * <p><b>教训</b>：<b>「只有中文出错」不等于「服务端编码器版本不对」</b>。
 * 客户端实际发出的字节序列要先确认过，再去怀疑服务端。
 * 本类的实现保持原样（Jackson 2）—— <b>它没有 bug，改它反而会偏离 customer_work 的对照口径</b>。</p>
 *
 * @see <a href="https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Release-Notes">Spring Boot 4.0 Release Notes</a>
 */
@Configuration(proxyBeanMethods = false)
public class JacksonConfig {

    @Bean
    public ObjectMapper objectMapper() {
        return Jackson2ObjectMapperBuilder.json().build();
    }
}
