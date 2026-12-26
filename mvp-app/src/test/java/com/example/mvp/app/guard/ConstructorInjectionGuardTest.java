package com.example.mvp.app.guard;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;

import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 11：<b>构造器注入门禁</b> —— 有两个构造器就必须显式标 {@code @Autowired}。
 *
 * <p>这条门禁是用一次<b>启动失败</b>换来的：给 {@code OrderService} 加了一个
 * 「包级测试构造」之后，它就有了两个构造器 —— Spring 不会自动选
 * （4.3 之后只有「恰好一个构造器」才自动注入），直接报
 * {@code Failed to instantiate [OrderService]: No default constructor found}。
 * 单元测试全绿、编译也过，<b>只有真机启动才炸</b> —— 这类「测试看不见的装配问题」
 * 正是本项目反复踩的形状。</p>
 *
 * <p>所以把它钉成门禁：扫本项目编译产物里的 Spring 组件，
 * 「多个构造器且没有 {@code @Autowired}」即失败。</p>
 */
class ConstructorInjectionGuardTest {

    @Test
    @DisplayName("★ Spring 组件：多构造器必须显式 @Autowired（否则启动期「No default constructor found」）")
    void multipleConstructorsMustBeAnnotated() throws ClassNotFoundException {
        // ★ 拆成多模块后不能扫 target/classes 了（每个模块各有一份，且跨模块的组件不在本模块产物里）
        //   ⇒ 改成【扫 classpath】：本用例住在 mvp-app（依赖全部模块）⇒ classpath 上就是全量组件。
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        scanner.addIncludeFilter(new AnnotationTypeFilter(Service.class));

        Set<String> scanned = new LinkedHashSet<>();
        for (BeanDefinition definition : scanner.findCandidateComponents("com.example.mvp")) {
            scanned.add(definition.getBeanClassName());
        }
        assertTrue(!scanned.isEmpty(), "classpath 上一个 Spring 组件都没扫到 —— 这条门禁会变成假绿");

        List<String> violations = new ArrayList<>();
        for (String className : scanned) {
            Class<?> type = Class.forName(className);
            if (!type.isAnnotationPresent(Component.class)
                    && !type.isAnnotationPresent(Service.class)) {
                continue;   // 只管 Spring 组件
            }
            Constructor<?>[] constructors = type.getDeclaredConstructors();
            if (constructors.length <= 1) {
                continue;   // 恰好一个 ⇒ Spring 自动注入
            }
            long annotated = java.util.Arrays.stream(constructors)
                    .filter(c -> c.isAnnotationPresent(Autowired.class))
                    .count();
            if (annotated != 1) {
                violations.add(type.getName() + "（构造器 " + constructors.length
                        + " 个，@Autowired " + annotated + " 个）");
            }
        }

        assertTrue(violations.isEmpty(),
                "以下组件有多个构造器但没有恰好一个 @Autowired —— 启动会失败：\n  " + String.join("\n  ", violations));
    }
}
