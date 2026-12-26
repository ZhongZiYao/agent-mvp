package com.example.mvp.core.support;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * ★ 模块化重构：<b>仓库根与模块目录的定位器</b>。
 *
 * <h3>为什么需要它</h3>
 * <p>拆成多模块后，<b>Surefire 的工作目录变成了模块目录</b>
 * （单模块时是仓库根）⇒ 凡是按相对路径读仓库文件的用例
 * （{@code postgres/migrations/**}、{@code scripts/**}、{@code pom.xml}）
 * 一律 {@code NoSuchFileException}。
 * ⇒ 办法不是把路径改成 {@code ../..}（那更脆），而是<b>从当前目录向上找仓库根</b>。</p>
 *
 * <h3>★ 为什么放在 core 的 test-jar 里</h3>
 * <p>它被多个模块的用例共用 ⇒ 放 core（最低模块）并出 test-jar，
 * 其它模块用 {@code <type>test-jar</type><scope>test</scope>} 依赖它
 * ⇒ 一份实现、处处可用，又不会把测试工具混进生产 jar。</p>
 */
public final class RepoPaths {

    /**
     * 模块目录名（与父 POM 的 &lt;modules&gt; 一致）。
     *
     * <p>★ 注意 {@code mvp-admin-api}：<b>目录名与 Java 包前缀不再同名</b> ——
     * 因为 {@code mvp-admin} 这个目录已经被【前端管理台工程】占了
     * （两个都是「管理台」，一个是 Vue 工程、一个是后端 Maven 模块）
     * ⇒ 后端模块改名 {@code mvp-admin-api}，Java 包仍是 {@code com.example.mvp.admin.*}。</p>
     */
    private static final List<String> MODULES = List.of(
            "mvp-core", "mvp-identity", "mvp-knowledge", "mvp-business",
            "mvp-agent", "mvp-admin-api", "mvp-app");

    /** 模块目录名 → Java 包前缀（根包下的第一段）。 */
    private static final Map<String, String> PACKAGE_PREFIX = Map.of(
            "mvp-core", "core",
            "mvp-identity", "identity",
            "mvp-knowledge", "knowledge",
            "mvp-business", "business",
            "mvp-agent", "agent",
            "mvp-admin-api", "admin",
            "mvp-app", "app");

    private RepoPaths() {
    }

    /**
     * 仓库根：从当前工作目录向上找，直到同时看到 {@code pom.xml} 与 {@code mvp-app/}。
     *
     * <p>★ <b>锚点必须是「入库的东西」</b>：早先这里靠 {@code docs/} 当锚，而
     * {@code docs/} 是私有的研究文档、不随仓库分发 ⇒ <b>干净检出（CI / 新克隆）上
     * 根本找不到仓库根，12 个用它的用例会集体抛异常</b>。
     * 换成 {@code pom.xml} + {@code mvp-app/}：两者都在版本库里，锚点才跟得上分发。</p>
     */
    public static Path repoRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (dir != null) {
            if (Files.isRegularFile(dir.resolve("pom.xml")) && Files.isDirectory(dir.resolve("mvp-app"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("找不到仓库根（从 " + System.getProperty("user.dir")
                + " 向上没同时看到 pom.xml 与 mvp-app/）");
    }


    /** 仓库根下的相对路径（可变参数版，直接拼路径）。 */
    public static Path at(String... parts) {
        Path path = repoRoot();
        for (String part : parts) {
            path = path.resolve(part);
        }
        return path;
    }

    /** 模块目录名 → Java 包前缀。 */
    public static String packagePrefix(String moduleDir) {
        String prefix = PACKAGE_PREFIX.get(moduleDir);
        if (prefix == null) {
            throw new IllegalStateException("未知模块目录：" + moduleDir);
        }
        return prefix;
    }

    /** 模块包前缀 → 模块目录名。 */
    public static String moduleDirOf(String packagePrefix) {
        for (Map.Entry<String, String> entry : PACKAGE_PREFIX.entrySet()) {
            if (entry.getValue().equals(packagePrefix)) {
                return entry.getKey();
            }
        }
        throw new IllegalStateException("未知包前缀：" + packagePrefix);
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
