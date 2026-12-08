package com.example.mvp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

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
    void multipleConstructorsMustBeAnnotated() throws IOException, ClassNotFoundException {
        Path root = Paths.get("target", "classes", "com", "example", "mvp");
        assertTrue(Files.isDirectory(root), "编译产物目录不存在：" + root.toAbsolutePath()
                + "（先 mvn compile / test 再跑本用例）");

        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".class")).toList()) {
                String name = file.toString()
                        .replace(root.toString(), "")
                        .replace('\\', '.').replace('/', '.')
                        .replaceAll("^\\.", "")
                        .replaceAll("\\.class$", "");
                if (name.contains("$")) {
                    continue;   // 内部类/记录类的伴生类不算组件
                }
                Class<?> type = Class.forName("com.example.mvp." + name);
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
        }

        assertTrue(violations.isEmpty(),
                "以下组件有多个构造器但没有恰好一个 @Autowired —— 启动会失败：\n  " + String.join("\n  ", violations));
    }
}
