package com.example.mvp.app.guard;

import com.example.mvp.core.support.RepoPaths;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 架构守卫④：<b>配置类必须住在使用它的模块里</b>，不许再有横切全领域的 {@code config} 包。
 *
 * <p>★ 单模块时代 {@code config} 包被 agent / identity / knowledge / admin 同时依赖，
 * 而它自己又反向依赖 service / agent / memory ⇒ 真正的「谁都在用、谁都离不开」的泥球。
 * 拆模块后配置按使用方下沉 ⇒ 这里守住不再长回来。</p>
 */
class ConfigOwnershipTest {

    private static final Pattern PACKAGE = Pattern.compile("^package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);

    @Test
    @DisplayName("★ 配置包必须在模块之下（不许根级 config 包）")
    void configPackagesBelongToAModule() throws IOException {
        List<String> offenders = new ArrayList<>();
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
                        String[] parts = m.group(1).split("\\.");
                        // com . example . mvp . <模块> . <领域> …
                        //   ⇒ 允许 <模块>.config（模块自有的配置包），
                        //     但不许根级 config（那是横切全领域的泥球），也不许更深的一层
                        for (int i = 3; i < parts.length; i++) {
                            if ("config".equals(parts[i]) && i != 4) {
                                offenders.add(m.group(1) + " @ "
                                        + RepoPaths.repoRoot().relativize(file));
                            }
                        }
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "★ 配置包长到了不该在的层（配置应按使用方下沉到模块里）：\n  " + String.join("\n  ", offenders));
    }
}
