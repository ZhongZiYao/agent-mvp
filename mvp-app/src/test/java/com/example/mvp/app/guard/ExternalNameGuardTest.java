package com.example.mvp.app.guard;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.core.support.RepoPaths;

/**
 * ★ 站 99：<b>「外部项目名」不得再出现在源码与构建脚本里</b>的守卫。
 *
 * <h3>它防的是什么</h3>
 * <p>commit message 已经全部中性化过了，但代码注释、README、构建脚本里还留着
 * 别的仓库的名字 ⇒ 评审者看到的第一反应是「这是照抄来的」。</p>
 *
 * <h3>★ 为什么扫描范围要挑</h3>
 * <ul>
 *   <li><b>要扫</b>：跟着源码走、评审者会直接看到的地方
 *       （Java 源码与测试、前端源码、{@code application.yml}、{@code pom.xml}、
 *       {@code README.md}、{@code docker-compose.yml}、CI 脚本、{@code scripts/}）；</li>
 *   <li><b>不扫</b>：{@code docs/}（研究记录：三方对比的材料，删掉名字就失去了
 *       可核对的对象）与 {@code interview/}（对外材料，另行决定）；</li>
 *   <li><b>不扫</b>：{@code src/main/resources/db/migration/} ——
 *       ★ 这些迁移<b>已经被应用</b>，改注释会改 checksum
 *       ⇒ {@code validate-on-migrate: true} 会让应用直接起不来
 *       ⇒ <b>已发布的迁移文件是不可变物</b>。</li>
 * </ul>
 *
 * <h3>★ 为什么名字要拼接写</h3>
 * <p>否则<b>这个守卫文件自己</b>就会被自己的规则命中（它也要被扫描）。</p>
 */
class ExternalNameGuardTest {

    /** ★ 拼接写：避免本文件自己命中自己的规则。 */
    private static final String[] FORBIDDEN = {
            "r" + "agent",
            "customer" + "_" + "work",
            "customer" + "-work",
            "customer" + "-channel",
            "customer" + "-admin-web",
    };

    /**
     * 要扫描的位置（★ 全部相对【仓库根】）。
     *
     * <p>★ 拆成多模块后，Java 源码不再在 {@code src/} 下 ⇒ 扫【每个模块的 src】。
     * 用 {@link RepoPaths} 定位仓库根，而不是相对工作目录 ——
     * 多模块下工作目录是模块目录，相对路径会扫空（变假绿）。</p>
     */
    private static List<Path> scanTargets() {
        List<Path> targets = new ArrayList<>();
        for (Path module : RepoPaths.moduleDirs()) {
            targets.add(module.resolve("src"));
        }
        targets.addAll(List.of(
                RepoPaths.at("mvp-app", "src", "main", "resources", "application.yml"),
                RepoPaths.at("pom.xml"),
                RepoPaths.at("README.md"),
                RepoPaths.at("docker-compose.yml"),
                RepoPaths.at(".github", "workflows"),
                RepoPaths.at("mvp-admin", "src"),
                RepoPaths.at("mvp-web", "src"),
                RepoPaths.at("scripts"),
                RepoPaths.at("postgres", "migrations")));
        return targets;
    }

    /** 不扫的目录（相对上面扫描目标的子路径）。 */
    private static final List<String> EXCLUDED = List.of(
            "db/migration",
            "node_modules",
            "target",
            "__pycache__");

    @Test
    @DisplayName("★ 站99-01：★ 源码与构建脚本里不得出现外部项目名")
    void noExternalProjectNamesInSource() throws Exception {
        List<String> hits = new ArrayList<>();
        for (Path target : scanTargets()) {
            if (!Files.exists(target)) {
                continue;
            }
            if (Files.isRegularFile(target)) {
                scan(target, hits);
                continue;
            }
            try (var stream = Files.walk(target)) {
                for (Path path : stream.filter(Files::isRegularFile).toList()) {
                    String rel = target.relativize(path).toString().replace('\\', '/');
                    if (EXCLUDED.stream().anyMatch(rel::contains)) {
                        continue;
                    }
                    scan(path, hits);
                }
            }
        }
        assertTrue(hits.isEmpty(),
                "★ 这些地方又出现了外部项目名（研究记录 docs/ 与已应用的迁移不在扫描范围内）：\n  "
                        + String.join("\n  ", hits));
    }

    /** 扫一个文件，命中就记一行。 */
    private static void scan(Path path, List<String> hits) {
        String text;
        try {
            text = Files.readString(path, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return;
        }
        for (String name : FORBIDDEN) {
            if (text.contains(name)) {
                hits.add(path + " → 含有 " + name);
            }
        }
    }
}
