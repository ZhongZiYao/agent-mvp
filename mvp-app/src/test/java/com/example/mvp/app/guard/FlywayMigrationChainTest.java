package com.example.mvp.app.guard;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import com.example.mvp.core.support.RepoPaths;

/**
 * ★ 站 63：<b>Flyway 迁移链的门禁</b>。
 *
 * <p>站 63 把 schema 交给 Flyway ⇒ 「文件放对地方了吗 / 版本号撞车了吗 / baseline 对得上吗」
 * 变成<b>只有启动时才知道</b>的问题 ⇒ 这里提前钉死。</p>
 *
 * <p>★ 三条实测踩出来的坑（都有对应的断言）：</p>
 * <ol>
 *   <li><b>归档目录里的文件不能回到链里</b>：V2~V6 的效果已被 V1 基线吸收，
 *       重跑不是空操作就是直接报错（实测：V3 的 RENAME 报
 *       {@code column "collection_name" does not exist}）；</li>
 *   <li><b>版本号不能重号</b>：重号会让 Flyway 拒绝启动；</li>
 *   <li><b>baseline-version 必须指向链里真实存在的版本</b>：否则 Flyway 报
 *       「Baseline version X is not found in the migrations」。</li>
 * </ol>
 */
class FlywayMigrationChainTest {

    /** Flyway 的命名规则：V&lt;版本&gt;__&lt;描述&gt;.sql。 */
    private static final Pattern MIGRATION = Pattern.compile("^V(\\d+)__(.+)\\.sql$");

    /** 归档目录（效果已被 V1 基线吸收的那些）。 */
    private static final Path ARCHIVE_DIR = RepoPaths.at("postgres", "migrations", "_folded_into_v1");

    /**
     * 链里的文件名。
     *
     * <p>★ 读的是<b>源码目录</b>（{@code src/main/resources/db/migration}），不是 classpath ——
     * {@code mvn compile} <b>不会删旧资源</b> ⇒ 归档过的迁移会残留在
     * {@code target/classes} 里 ⇒ 从 classpath 读会把【已经归档的文件】算进链里
     * （实测踩到：归档 V3 之后，编译产物里它还在）。</p>
     */
    private List<String> chainFileNames() throws IOException {
        Path dir = RepoPaths.at("mvp-app", "src", "main", "resources", "db", "migration");
        assertThat(Files.isDirectory(dir)).as("迁移目录不存在：%s", dir.toAbsolutePath()).isTrue();
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(p -> p.getFileName().toString())
                    .filter(n -> n.startsWith("V") && n.endsWith(".sql"))
                    .sorted()
                    .collect(Collectors.toList());
        }
    }

    private Integer versionOf(String fileName) {
        Matcher matcher = MIGRATION.matcher(fileName);
        assertThat(matcher.matches())
                .as("迁移文件名必须符合 V<版本>__<描述>.sql：%s", fileName)
                .isTrue();
        return Integer.valueOf(matcher.group(1));
    }

    @Test
    @DisplayName("★ 链里的文件名全部符合 Flyway 命名，且版本号不重号")
    void chainFileNamesAreValidAndUnique() throws IOException {
        List<String> names = chainFileNames();
        assertThat(names).isNotEmpty();

        List<Integer> versions = names.stream().map(this::versionOf).collect(Collectors.toList());
        assertThat(versions).as("★ 版本号不能重号（重号 ⇒ Flyway 拒绝启动）").doesNotHaveDuplicates();

        // 链里必须包含基线（V1）与至少一条增量
        assertThat(versions).contains(1);
        assertThat(versions.stream().max(Integer::compareTo).orElse(0)).isGreaterThan(1);
    }

    @Test
    @DisplayName("★ 归档目录里的文件不在链里（重跑会撞车）")
    void archivedFilesAreNotInChain() throws IOException {
        List<String> chain = chainFileNames();
        Resource[] archived = new PathMatchingResourcePatternResolver()
                .getResources(ARCHIVE_DIR.toUri() + "V*.sql");
        assertThat(archived).as("归档目录应当还有文件（留档）").isNotEmpty();
        for (Resource resource : archived) {
            assertThat(chain).as("★ 归档文件 %s 回到了链里 ⇒ 它会被【再执行一遍】",
                    resource.getFilename()).doesNotContain(resource.getFilename());
        }
    }

    @Test
    @DisplayName("★ baseline-version 指向链里真实存在的版本")
    void baselineVersionExistsInChain() throws IOException {
        String yml = new String(new PathMatchingResourcePatternResolver()
                .getResource("classpath:application.yml").getInputStream().readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("baseline-version:\\s*(\\d+)").matcher(yml);
        assertThat(matcher.find()).as("application.yml 里应当有 spring.flyway.baseline-version").isTrue();
        int baseline = Integer.parseInt(matcher.group(1));

        List<Integer> versions = chainFileNames().stream().map(this::versionOf).collect(Collectors.toList());
        assertThat(versions).as("★ baseline-version=%d 在链里没有对应文件 ⇒ Flyway 会报「Baseline version not found」",
                baseline).contains(baseline);
    }

    @Test
    @DisplayName("★ Flyway 的启用开关与数据库开关同源（不装数据库也能跑）")
    void flywayFollowsDatasourceSwitch() throws IOException {
        String yml = new String(new PathMatchingResourcePatternResolver()
                .getResource("classpath:application.yml").getInputStream().readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
        assertThat(yml).contains("enabled: ${MVP_FLYWAY_ENABLED:${MVP_DATASOURCE_ENABLED:false}}");
        assertThat(yml).contains("locations: classpath:db/migration");
        assertThat(yml).contains("baseline-on-migrate: true");
    }
}
