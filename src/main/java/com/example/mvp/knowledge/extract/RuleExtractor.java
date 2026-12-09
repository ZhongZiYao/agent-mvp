package com.example.mvp.knowledge.extract;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ★ 站 28：<b>文档 → 规则行</b>的抽取。
 *
 * <h3>为什么需要这一层（而不是直接把文档切块进向量库）</h3>
 * <p>本站的知识形态是「<b>一条规则一行</b>」（{@code cs_knowledge} 的行），
 * 而上传的是「一份文档」。中间这层抽取决定了两件事：
 * <ol>
 *   <li><b>关键词路也能查到</b> —— 关键词路读的是 {@code cs_knowledge}，
 *       文档不落成规则行就<b>只有向量路能查到</b>（一半的检索能力没了）；</li>
 *   <li><b>来源可追</b> —— 规则行带 {@code source=文件名}，答复里能说
 *       「依据《XX政策.md》」。</li>
 * </ol>
 *
 * <h3>两种切法（自动选）</h3>
 * <ul>
 *   <li><b>Markdown（按标题）</b>：{@code #} / {@code ##} / {@code ###} 标题各起一节，
 *       标题即规则名，节内正文即规则内容 ⇒ 最贴近「一节一条规则」的直觉；</li>
 *   <li><b>纯文本（按空行）</b>：空行分段，一段一条规则，首行截断作标题。</li>
 * </ul>
 *
 * <h3>分类（category）的两种来源</h3>
 * <p>① 规则内的一行 {@code category: 退款}（或 {@code 分类：退款}）—— 该条规则的分类，
 * 这一行会从正文里去掉；② 没有就取上传时指定的默认分类。</p>
 */
public final class RuleExtractor {

    /** Markdown 标题行。 */
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+?)\\s*$");
    /** 分类声明行（中英文都认）。 */
    private static final Pattern CATEGORY_LINE =
            Pattern.compile("^\\s*(?:category|分类)\\s*[:：]\\s*(.+?)\\s*$", Pattern.CASE_INSENSITIVE);
    /** 标题截断长度（纯文本模式用）。 */
    private static final int TITLE_LIMIT = 40;

    private RuleExtractor() {
    }

    /**
     * 一条规则。
     *
     * @param title    规则标题（答复里的「依据哪条」）
     * @param content  规则正文
     * @param category 分类（退款 / 退货 / 物流…）
     */
    public record Rule(String title, String content, String category) {
    }

    /**
     * 抽取规则行。
     *
     * @param text            文档纯文本
     * @param defaultCategory 默认分类（文档里没声明时用）
     * @return 规则行（顺序 = 文档里的顺序）
     */
    public static List<Rule> extract(String text, String defaultCategory) {
        List<Rule> rules = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return rules;
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        if (hasHeading(normalized)) {
            rules.addAll(fromHeadings(normalized, defaultCategory));
        } else {
            rules.addAll(fromParagraphs(normalized, defaultCategory));
        }
        return rules;
    }

    /** 文档里有没有 Markdown 标题行。 */
    private static boolean hasHeading(String text) {
        for (String line : text.split("\n")) {
            if (HEADING.matcher(line).matches()) {
                return true;
            }
        }
        return false;
    }

    /** Markdown 模式：每个标题起一节。 */
    private static List<Rule> fromHeadings(String text, String defaultCategory) {
        List<Rule> rules = new ArrayList<>();
        String title = null;
        List<String> body = new ArrayList<>();
        for (String line : text.split("\n")) {
            Matcher heading = HEADING.matcher(line);
            if (heading.matches()) {
                flush(rules, title, body, defaultCategory);
                title = heading.group(2).trim();
                body = new ArrayList<>();
            } else if (title != null) {
                body.add(line);
            }
            // 标题之前的内容（前言）⇒ 忽略：它不是一条规则
        }
        flush(rules, title, body, defaultCategory);
        return rules;
    }

    /** 纯文本模式：空行分段。 */
    private static List<Rule> fromParagraphs(String text, String defaultCategory) {
        List<Rule> rules = new ArrayList<>();
        List<String> block = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (line.isBlank()) {
                flush(rules, null, block, defaultCategory);
                block = new ArrayList<>();
            } else {
                block.add(line);
            }
        }
        flush(rules, null, block, defaultCategory);
        return rules;
    }

    /** 把一段（标题可空）落成规则行。 */
    private static void flush(List<Rule> rules, String title, List<String> body, String defaultCategory) {
        if (body == null || body.isEmpty()) {
            return;
        }
        Set<String> categoryLines = new LinkedHashSet<>();
        List<String> contentLines = new ArrayList<>();
        for (String line : body) {
            Matcher category = CATEGORY_LINE.matcher(line);
            if (category.matches()) {
                categoryLines.add(category.group(1).trim());
            } else {
                contentLines.add(line);
            }
        }
        String content = String.join("\n", contentLines).trim();
        if (content.isEmpty()) {
            return;   // 只有一行分类声明 ⇒ 没有规则正文
        }
        String category = categoryLines.isEmpty() ? defaultCategory : categoryLines.iterator().next();
        String resolvedTitle = title != null && !title.isBlank()
                ? title
                : titleFrom(content);
        rules.add(new Rule(resolvedTitle, content, category));
    }

    /** 纯文本模式的标题：首行截断。 */
    private static String titleFrom(String content) {
        int newline = content.indexOf('\n');
        String firstLine = newline > 0 ? content.substring(0, newline) : content;
        firstLine = firstLine.trim();
        return firstLine.length() <= TITLE_LIMIT ? firstLine : firstLine.substring(0, TITLE_LIMIT) + "…";
    }
}
