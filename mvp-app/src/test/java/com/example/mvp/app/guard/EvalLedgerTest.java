package com.example.mvp.app.guard;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.core.support.RepoPaths;

/**
 * ★ 站 91：<b>结论台账的守卫</b>。
 *
 * <h3>它防的是什么</h3>
 * <p>台账最容易腐化的方式不是「结论写错」，而是
 * <b>「结论还在，但它指向的证据文件没了 / 新的站没进台账」</b>
 * ⇒ 读的人点开证据发现是空的，或者漏掉了某站的修正。</p>
 *
 * <p>⇒ 守卫做两件事：
 * <ol>
 *   <li>台账里提到的<b>每个证据文件都必须真实存在</b>；</li>
 *   <li><b>每一站的文档都必须被台账提到</b>（漏站 = 台账过期）。</li>
 * </ol></p>
 */
class EvalLedgerTest {

    private static final Path NOTES = RepoPaths.at("docs", "notes");
    private static final Path LEDGER = NOTES.resolve("eval-ledger.md");

    /** 台账里证据是用「反引号」包起来的（这里用转义写，免得被 shell 当成命令替换）。 */
    private static final String QUOTE = "\u0060";

    private static String ledger() throws Exception {
        return Files.readString(LEDGER, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("★ 站91-01：★ 台账里提到的每个证据文件都必须真实存在")
    void referencedEvidenceExists() throws Exception {
        String text = ledger();
        Pattern pattern = Pattern.compile(QUOTE + "([^" + QUOTE + "]+)" + QUOTE);
        Matcher matcher = pattern.matcher(text);
        List<String> missing = new ArrayList<>();
        Set<String> checked = new LinkedHashSet<>();
        while (matcher.find()) {
            String ref = matcher.group(1).trim();
            if (!ref.contains("/") || !ref.contains(".")) {
                continue;
            }
            if (!ref.endsWith(".md") && !ref.endsWith(".json")) {
                continue;
            }
            // 通配写法（report-run{2..9}.json）⇒ 展开成前缀检查
            int brace = ref.indexOf('{');
            int star = ref.indexOf('*');
            int cut = brace >= 0 ? brace : star;
            if (cut >= 0) {
                String prefix = ref.substring(0, cut);
                Path dir = NOTES.resolve(Path.of(prefix).getParent() == null
                        ? "" : Path.of(prefix).getParent().toString());
                String name = Path.of(prefix).getFileName().toString();
                checked.add(ref);
                if (dir != null && Files.isDirectory(dir)) {
                    try (var stream = Files.list(dir)) {
                        boolean any = stream.anyMatch(p -> p.getFileName().toString().startsWith(name));
                        if (!any) {
                            missing.add(ref + "（通配无匹配）");
                        }
                    }
                } else {
                    missing.add(ref + "（目录不存在）");
                }
                continue;
            }
            checked.add(ref);
            // ★ 台账里的证据路径相对【台账所在目录】（docs/notes/）
            if (!Files.exists(NOTES.resolve(ref))) {
                missing.add(ref);
            }
        }
        assertTrue(missing.isEmpty(),
                "★ 台账指向了不存在的证据文件（台账腐化的头号方式）：\n  "
                        + String.join("\n  ", missing)
                        + "\n⇒ 要么补回文件，要么改台账。");
        assertTrue(checked.size() >= 10,
                "★ 台账至少该引用 10 个证据文件（现在 " + checked.size() + " 个）⇒ 台账是不是太薄了");
    }

    @Test
    @DisplayName("★ 站91-02：★ 最近的站都必须被台账提到（漏站 = 台账过期）")
    void everyRecentStationDocIsMentioned() throws Exception {
        String text = ledger();
        List<String> missing = new ArrayList<>();
        List<Integer> numbers = new ArrayList<>();
        try (var stream = Files.list(NOTES)) {
            for (Path path : stream.filter(p -> p.getFileName().toString().matches("station\\d+.*\\.md"))
                    .toList()) {
                numbers.add(stationNumberOf(path.getFileName().toString()));
            }
        }
        // ★ 台账覆盖「最近 15 站」：更早的站属于实现过程，不产出【结论】
        int newest = numbers.stream().mapToInt(Integer::intValue).max().orElse(0);
        int oldestCovered = newest - 14;
        try (var stream = Files.list(NOTES)) {
            for (Path path : stream.filter(p -> p.getFileName().toString().matches("station\\d+.*\\.md"))
                    .toList()) {
                String name = path.getFileName().toString();
                int number = stationNumberOf(name);
                if (number < oldestCovered) {
                    continue;
                }
                if (!text.contains(name)) {
                    missing.add(name);
                }
            }
        }
        assertTrue(missing.isEmpty(),
                "★ 这些站的文档没进台账（要么补进台账，要么说明它不产出结论）：\n  "
                        + String.join("\n  ", missing));
    }

    /** 从文件名里取站号（station87-xxx.md → 87）。 */
    private static int stationNumberOf(String fileName) {
        java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("^station(\\d+)").matcher(fileName);
        if (!matcher.find()) {
            return 0;
        }
        return Integer.parseInt(matcher.group(1));
    }

    @Test
    @DisplayName("★ 站91-03：★ 台账的表格里必须【真的】有被撤回 / 被修正的结论")
    void ledgerKeepsRetractions() throws Exception {
        String text = ledger();
        int retracted = 0;
        int revised = 0;
        int current = 0;
        for (String line : text.split("\n")) {
            // ★ 只看表格行（以 | 开头）⇒ 不把「方法论小节里的说明文字」算成结论
            if (!line.trim().startsWith("|")) {
                continue;
            }
            if (line.contains("已撤回")) {
                retracted++;
            }
            if (line.contains("已修正")) {
                revised++;
            }
            if (line.contains("现行")) {
                current++;
            }
        }
        assertTrue(retracted >= 1,
                "★ 台账的结论表里必须有【被撤回】的结论（否则就成了「我们一直都对」的自传）");
        assertTrue(revised >= 1, "★ 台账的结论表里必须有【被修正】的结论");
        assertTrue(current >= 1, "★ 台账的结论表里必须有【现行】的结论");
    }

    /** ★ 站 92：机器可读的断言清单。 */
    private static final Path CLAIMS = NOTES.resolve("eval-ledger.claims.json");

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> claims() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Map<String, Object> root = mapper.readValue(
                Files.readString(CLAIMS, StandardCharsets.UTF_8), Map.class);
        return (List<Map<String, Object>>) root.get("claims");
    }

    @Test
    @DisplayName("★ 站91-04：★ 断言清单里的每个 id 都必须出现在台账正文（人读与机读要接上）")
    void everyClaimIsMentionedInLedger() throws Exception {
        String text = ledger();
        List<String> missing = new ArrayList<>();
        for (Map<String, Object> claim : claims()) {
            String id = (String) claim.get("id");
            if (!text.contains(id)) {
                missing.add(id);
            }
        }
        assertTrue(missing.isEmpty(),
                "★ 这些断言没在台账正文里出现（⇒ 读台账的人看不到它可核对）：\n  "
                        + String.join("\n  ", missing));
    }

    @Test
    @DisplayName("★ 站91-05：★ 断言清单里的证据文件都必须存在")
    void everyClaimEvidenceExists() throws Exception {
        List<String> missing = new ArrayList<>();
        for (Map<String, Object> claim : claims()) {
            String evidence = (String) claim.get("证据");
            if (evidence == null || !Files.exists(NOTES.resolve(evidence))) {
                missing.add(String.valueOf(claim.get("id")) + " → " + evidence);
            }
        }
        assertTrue(missing.isEmpty(),
                "★ 断言指向的证据文件不存在：\n  " + String.join("\n  ", missing));
    }

    /** 找 python（Windows 上是 python，CI 的 Ubuntu 上是 python3）。 */
    private static String pythonCommand() {
        for (String candidate : new String[]{"python", "python3"}) {
            try {
                Process probe = new ProcessBuilder(candidate, "--version")
                        .redirectErrorStream(true).start();
                probe.getInputStream().readAllBytes();
                if (probe.waitFor() == 0) {
                    return candidate;
                }
            } catch (Exception ignored) {
                // 试下一个
            }
        }
        return null;
    }

    @Test
    @DisplayName("★ 站91-06：★ 台账的每个数字都能被自动重算（跑校验脚本）")
    void ledgerNumbersAreRecomputable() throws Exception {
        // ★ 校验逻辑只有一份（在 scripts/eval_ledger_check.py 里）⇒ 这里直接跑它，不另写一份
        String python = pythonCommand();
        org.junit.jupiter.api.Assumptions.assumeTrue(python != null,
                "★ 本机没有 python ⇒ 跳过（CI 上有 python3 ⇒ 那里必跑）");
        ProcessBuilder builder = new ProcessBuilder(
                python, "scripts/eval_ledger_check.py");
        builder.directory(RepoPaths.repoRoot().toFile());
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor();
        assertTrue(exit == 0,
                "★ 台账数字校验没过（台账过期了？）：\n" + output);
        assertTrue(output.contains("全部一致"), "★ 校验脚本的输出不对：\n" + output);
    }
}
