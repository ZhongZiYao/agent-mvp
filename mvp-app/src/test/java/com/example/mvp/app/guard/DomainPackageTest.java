package com.example.mvp.app.guard;

import com.example.mvp.core.support.RepoPaths;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 架构守卫③：<b>不许回潮成「技术分层」的横切包</b>。
 *
 * <p>★ 规则：包路径里不许出现 {@code controller} / {@code service} / {@code dao} 这一层。
 * 单模块时代就是这样组织的（{@code com.example.mvp.controller} 一把梭），
 * 而那正是「代码该放哪没有答案」的根源。</p>
 * <p>⇒ 领域包簇（如 {@code business.order} / {@code knowledge.retrieval}）才是目标形态。</p>
 */
class DomainPackageTest {

    private static final Set<String> FORBIDDEN = Set.of("controller", "service", "dao");
    /** 包前缀清单（与模块目录的映射见 RepoPaths）。 */
    private static final List<String> MODULES = List.of(
            "core", "identity", "knowledge", "business", "agent", "admin", "app");

    private static final Pattern PACKAGE = Pattern.compile("^package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);

    @Test
    @DisplayName("★ 包路径里不许有 controller / service / dao 这一层")
    void noHorizontalLayerPackages() throws IOException {
        Set<String> offenders = new LinkedHashSet<>();
        for (Path module : RepoPaths.moduleDirs()) {
            for (String kind : List.of("main", "test")) {
                Path src = module.resolve("src").resolve(kind).resolve("java");
                if (!Files.isDirectory(src)) {
                    continue;
                }
                try (var stream = Files.walk(src)) {
                    for (Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                        Matcher m = PACKAGE.matcher(Files.readString(file, StandardCharsets.UTF_8));
                        if (!m.find()) {
                            continue;
                        }
                        String pkg = m.group(1);
                        String[] parts = pkg.split("\\.");
                        // 包结构：com . example . mvp . <模块> . <领域> …
                        //   ⇒ 模块名在第 4 段（index 3）
                        if (parts.length < 4 || !MODULES.contains(parts[3])) {
                            offenders.add(pkg + "（第 4 段不是模块名）");
                            continue;
                        }
                        for (int i = 3; i < parts.length; i++) {
                            if (FORBIDDEN.contains(parts[i])) {
                                offenders.add(pkg + "（出现技术分层包 " + parts[i] + "）");
                            }
                        }
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "★ 出现了横切的技术分层包（技术分层回潮 = 臃肿的根因）：\n  " + String.join("\n  ", offenders));
    }
}
