package com.example.mvp.core.support;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * ★ 模块化重构：<b>仓库根与模块目录的定位器</b>。
 *
 * <h3>为什么需要它</h3>
 * <p>拆成多模块后，<b>Surefire 的工作目录变成了模块目录</b>
 * （单模块时是仓库根）⇒ 凡是按相对路径读仓库文件的用例
 * （{@code docs/notes/**}、{@code postgres/migrations/**}、{@code scripts/**}）
 * 一律 {@code NoSuchFileException}。
 * ⇒ 办法不是把路径改成 {@code ../..}（那更脆），而是<b>从当前目录向上找仓库根</b>。</p>
 *
 * <h3>★ 为什么放在 core 的 test-jar 里</h3>
 * <p>它被多个模块的用例共用 ⇒ 放 core（最低模块）并出 test-jar，
 * 其它模块用 {@code <type>test-jar</type><scope>test</scope>} 依赖它
 * ⇒ 一份实现、处处可用，又不会把测试工具混进生产 jar。</p>
 */
public final class RepoPaths {

    /** 模块目录名（与父 POM 的 &lt;modules&gt; 一致）。 */
    private static final List<String> MODULES = List.of(
            "mvp-core", "mvp-identity", "mvp-knowledge", "mvp-business",
            "mvp-agent", "mvp-admin", "mvp-app");

    private RepoPaths() {
    }

    /**
     * 仓库根：从当前工作目录向上找，直到同时看到 {@code mvp-app/} 与 {@code docs/}。
     */
    public static Path repoRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (dir != null) {
            if (Files.isDirectory(dir.resolve("mvp-app")) && Files.isDirectory(dir.resolve("docs"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("找不到仓库根（从 " + System.getProperty("user.dir")
                + " 向上没同时看到 mvp-app/ 与 docs/）");
    }


    /** 仓库根下的相对路径（可变参数版，直接拼路径）。 */
    public static Path at(String... parts) {
        Path path = repoRoot();
        for (String part : parts) {
            path = path.resolve(part);
        }
        return path;
    }

    /** 某个模块的目录。 */
    public static Path module(String module) {
        return at(module);
    }

    /** 全部模块的目录。 */
    public static List<Path> moduleDirs() {
        List<Path> dirs = new ArrayList<>();
        for (String module : MODULES) {
            Path candidate = at(module);
            if (Files.isDirectory(candidate)) {
                dirs.add(candidate);
            }
        }
        return dirs;
    }

    /** 全部模块的源码根（{@code <module>/src/main/java} 或 {@code src/test/java}）。 */
    public static List<Path> moduleSourceRoots(String kind) {
        List<Path> roots = new ArrayList<>();
        for (String module : MODULES) {
            Path candidate = at(module, "src", kind);
            if (Files.isDirectory(candidate)) {
                roots.add(candidate);
            }
        }
        return roots;
    }
}
