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
 * ★ 架构守卫①：<b>模块依赖必须落在全序上</b>。
 *
 * <p>全序：{@code core < identity < knowledge < business < agent < admin < app}。</p>
 * <p>★ 为什么这条要守：Maven 只能挡住「成环」，挡不住「向上的依赖」——
 * 比如 identity 直接调 agent 的类，编译能过，但边界就漏了。</p>
 */
class ModuleDependencyTest {

    /** 全序（下 → 上）。 */
    private static final List<String> ORDER = List.of(
            "core", "identity", "knowledge", "business", "agent", "admin", "app");

    private static final Pattern IMPORT = Pattern.compile(
            "^import\\s+(?:static\\s+)?com\\.example\\.mvp\\.([\\w.]+)", Pattern.MULTILINE);

    @Test
    @DisplayName("★ 模块依赖只能指向全序里【更低】的模块")
    void crossModuleImportsFollowTheTotalOrder() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path module : RepoPaths.moduleDirs()) {
            String own = RepoPaths.packagePrefix(module.getFileName().toString());
            int ownRank = ORDER.indexOf(own);
            Path src = module.resolve("src").resolve("main").resolve("java");
            if (!Files.isDirectory(src)) {
                continue;
            }
            try (var stream = Files.walk(src)) {
                for (Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    Matcher m = IMPORT.matcher(text);
                    while (m.find()) {
                        String target = m.group(1).split("\\.")[0];
                        int rank = ORDER.indexOf(target);
                        if (rank < 0 || rank == ownRank) {
                            continue;
                        }
                        if (rank > ownRank) {
                            violations.add(own + " → " + target + "（" + m.group(1) + "）"
                                    + " @ " + RepoPaths.repoRoot().relativize(file));
                        }
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "★ 这些依赖越过了模块全序（边界漏了）：\n  " + String.join("\n  ", violations));
    }
}
