package com.example.mvp.app.guard;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReaderFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 架构守卫⑤：<b>{@code @EnableConfigurationProperties} 列的类必须真的带注解</b>。
 *
 * <h3>它防的是什么（本项目真踩过）</h3>
 * <p>把 {@code ChatProperties} 从 {@code ChatConfig} 里提取成独立类时，
 * {@code @ConfigurationProperties(prefix = "mvp.chat-log")} 被漏掉了 ⇒
 * <b>单元测试全绿</b>（没有 Spring 上下文），但<b>真机启动直接炸</b>：</p>
 * <pre>java.lang.IllegalStateException: No ConfigurationProperties annotation found on
 *   'com.example.mvp.identity.config.ChatProperties'.</pre>
 * <p>⇒ 「配置类被移动/提取」这类改动，必须有一条<b>不需要启动上下文</b>的静态守卫。</p>
 */
class ConfigurationPropertiesRegistryTest {

    @Test
    @DisplayName("★ @EnableConfigurationProperties 列出的每个类都必须带 @ConfigurationProperties")
    void enabledPropertiesClassesAreAnnotated() throws IOException {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        MetadataReaderFactory factory = new CachingMetadataReaderFactory(resolver);
        List<String> violations = new ArrayList<>();

        for (Resource resource : resolver.getResources("classpath*:com/example/mvp/*/config/*.class")) {
            String className = factory.getMetadataReader(resource).getClassMetadata().getClassName();
            Class<?> type;
            try {
                type = Class.forName(className);
            } catch (ClassNotFoundException e) {
                continue;
            }
            EnableConfigurationProperties enable = type.getAnnotation(EnableConfigurationProperties.class);
            if (enable == null) {
                continue;
            }
            for (Class<?> properties : enable.value()) {
                if (!properties.isAnnotationPresent(ConfigurationProperties.class)) {
                    violations.add(properties.getName() + " —— 被 " + type.getName()
                            + " 的 @EnableConfigurationProperties 引用，但没有 @ConfigurationProperties 注解"
                            + "（真机启动会炸：No ConfigurationProperties annotation found）");
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "★ 配置类登记与注解对不上：\\n  " + String.join("\\n  ", violations));
    }
}
