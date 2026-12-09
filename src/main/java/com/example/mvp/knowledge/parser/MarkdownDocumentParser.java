package com.example.mvp.knowledge.parser;

import com.example.mvp.knowledge.block.Block;
import com.example.mvp.knowledge.block.CodeBlock;
import com.example.mvp.knowledge.block.HeadingBlock;
import com.example.mvp.knowledge.block.HtmlTableBlock;
import com.example.mvp.knowledge.block.ImageBlock;
import com.example.mvp.knowledge.block.ListBlock;
import com.example.mvp.knowledge.block.ParagraphBlock;
import com.example.mvp.knowledge.block.Provenance;
import com.example.mvp.knowledge.block.TableBlock;
import com.example.mvp.knowledge.parser.registry.ParseProfile;
import org.commonmark.ext.gfm.tables.TableBody;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableHead;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.BulletList;
import org.commonmark.node.Code;
import org.commonmark.node.Document;
import org.commonmark.node.Emphasis;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ★ 站 30：<b>Markdown 结构化解析器</b>（commonmark AST ⇒ 块）。
 *
 * <h3>★ 为什么是 commonmark 而不是 Tika</h3>
 * <p>Tika 只吐纯文本 ⇒ 「哪一段是标题、哪一段是表格、哪一段是列表」全丢了，
 * 剩下的按空行分段就是站 29 被否掉的做法。commonmark 给的是<b>带结构的 AST</b>，
 * 「一块是什么」由文档结构决定，不由空行猜。</p>
 *
 * <p>★ 参照 ragent 的
 * {@code rag/src/main/java/com/nageoffer/ai/ragent/core/parser/MarkdownDocumentParser.java}
 * —— 块类型映射、只处理顶层块、GFM 表格、内嵌 HTML 的处理方式全部照搬。</p>
 *
 * <h3>★ 与 ragent 的差异</h3>
 * <ul>
 *   <li>图片块：ragent 用 {@code AssetRef}（资产桶 URL）；本项目的
 *       {@link ImageBlock} 直接存 url + mime + caption + description，
 *       且<b>本项目不做图生文</b> ⇒ description 恒为 null；</li>
 *   <li>visitor 抽成了 {@link #parseMarkdownBlocks(String, Provenance)} 公开静态方法，
 *       供 MinerU 解包器复用（MinerU 的结果就是一份 markdown）——
 *       两处各写一份 visitor 必然漂移（一边支持 GFM 表格一边不支持）。</li>
 * </ul>
 */
public class MarkdownDocumentParser implements StructuredDocumentParser {

    /**
     * commonmark 解析器：<b>线程安全、可共享</b>（官方文档如此）⇒ 静态单例即可。
     *
     * <p>GFM 表格靠 {@code TablesExtension} 才有；不装这个扩展，
     * {@code | a | b |} 会被当成普通段落，表格结构就没了。</p>
     */
    private static final Parser PARSER = Parser.builder()
            .extensions(List.of(TablesExtension.create()))
            .build();

    @Override
    public String parserType() {
        return "markdown";
    }

    /**
     * ★ MIME 有三个来源，认领清单要同时覆盖：
     * <ul>
     *   <li>{@code text/x-web-markdown} —— <b>Tika 探测 {@code .md} 的实际产出</b>（不是 text/markdown！）；</li>
     *   <li>{@code text/markdown}（RFC 7763）与 {@code text/x-markdown} —— 外部 Content-Type 给的，
     *       Tika 从不产出，看着像重复项但删不得；</li>
     *   <li>{@code text/plain} —— 刻意认领：txt 的缩进段落与列表交给本解析器至少能拿到结构，
     *       总比按空行分段强。</li>
     * </ul>
     */
    @Override
    public Map<ParseProfile, Set<String>> supportedMimeTypes() {
        return Map.of(ParseProfile.FAST, Set.of(
                "text/x-web-markdown",
                "text/markdown",
                "text/x-markdown",
                "text/plain"
        ));
    }

    @Override
    public ParsedDocument parseStructured(byte[] content, String mimeType, Map<String, Object> options) {
        String mime = mimeType == null ? "" : mimeType;
        if (content == null || content.length == 0) {
            return ParsedDocument.of(List.of(), Map.of(
                    "parser", parserType(),
                    "mimeType", mime,
                    "blocks", 0));
        }
        String markdown = new String(content, StandardCharsets.UTF_8);
        Provenance provenance = Provenance.ofFile(extractSourceFile(options));
        List<Block> blocks = parseMarkdownBlocks(markdown, provenance);
        return ParsedDocument.of(blocks, Map.of(
                "parser", parserType(),
                "mimeType", mime,
                "blocks", blocks.size()));
    }

    /**
     * markdown 文本 ⇒ 块列表。
     *
     * <p>★ 公开成静态方法，是为了让 MinerU 的结果解包器<b>复用同一套 visitor</b>：
     * MinerU 交回来的 zip 里就是一份 markdown，两处各写一份解析逻辑必然漂移
     * （一边支持 GFM 表格、另一边不支持 ⇒ 同一份文档两条链路切出的块不一样）。</p>
     *
     * @param markdown  markdown 文本
     * @param provenance 来源标识（文件名等）
     * @return 块列表（保持文档顺序）
     */
    public static List<Block> parseMarkdownBlocks(String markdown, Provenance provenance) {
        if (markdown == null || markdown.isBlank()) {
            return List.of();
        }
        Document document = (Document) PARSER.parse(markdown);
        BlockExtractingVisitor visitor = new BlockExtractingVisitor(provenance);
        document.accept(visitor);
        return visitor.getBlocks();
    }

    /** 从 options 里取来源文件名（写进 Provenance.sourceFile）。 */
    private static String extractSourceFile(Map<String, Object> options) {
        if (options == null) {
            return "";
        }
        Object value = options.get("sourceFile");
        return value == null ? "" : value.toString();
    }

    // ===================== AST Visitor =====================

    /**
     * AST 访问器：commonmark 节点 ⇒ 块。
     *
     * <p>★ 只处理<b>顶层</b>块，不递归进嵌套：列表项里的段落归 {@link ListBlock}，
     * 列表项里的代码块也归它 —— 切分时按「列表项」切才是对的，
     * 把项里的代码单独拎出来会丢掉「这段代码属于哪一条」这层上下文。</p>
     */
    private static final class BlockExtractingVisitor extends AbstractVisitor {

        private final Provenance provenance;
        private final List<Block> blocks = new ArrayList<>();

        BlockExtractingVisitor(Provenance provenance) {
            this.provenance = provenance;
        }

        List<Block> getBlocks() {
            return blocks;
        }

        @Override
        public void visit(Heading heading) {
            blocks.add(new HeadingBlock(
                    provenance,
                    heading.getLevel(),
                    extractInlineText(heading)));
        }

        @Override
        public void visit(Paragraph paragraph) {
            // 顶层段落才处理；列表项内的段落归 ListBlock
            if (paragraph.getParent() instanceof ListItem) {
                return;
            }
            // 独占一行的图片按图片块产出 —— 压成段落就只剩一句 alt 文字，图片本身丢了
            Image standaloneImage = asStandaloneImage(paragraph);
            if (standaloneImage != null) {
                blocks.add(toImageBlock(standaloneImage, provenance));
                return;
            }
            String text = extractInlineText(paragraph);
            if (!text.isEmpty()) {
                blocks.add(new ParagraphBlock(provenance, text));
            }
        }

        /**
         * 内嵌 HTML：{@code HtmlBlock} 是叶子节点、内容只在 literal 里，
         * 不接管就会被基类的 visitChildren 静默丢掉。
         *
         * <p>★ 表格另立块类型（{@link HtmlTableBlock}）：落成段落会被按字符硬切、断面停在标签中间。</p>
         */
        @Override
        public void visit(HtmlBlock htmlBlock) {
            String html = htmlBlock.getLiteral() == null ? "" : htmlBlock.getLiteral().strip();
            if (html.isEmpty()) {
                return;
            }
            blocks.add(html.regionMatches(true, 0, "<table", 0, 6)
                    ? new HtmlTableBlock(provenance, html)
                    : new ParagraphBlock(provenance, html));
        }

        @Override
        public void visit(FencedCodeBlock codeBlock) {
            blocks.add(new CodeBlock(
                    provenance,
                    codeBlock.getInfo(),
                    stripTrailingNewline(codeBlock.getLiteral())));
        }

        @Override
        public void visit(IndentedCodeBlock codeBlock) {
            blocks.add(new CodeBlock(
                    provenance,
                    null,
                    stripTrailingNewline(codeBlock.getLiteral())));
        }

        @Override
        public void visit(BulletList bulletList) {
            blocks.add(buildListBlock(bulletList, false));
        }

        @Override
        public void visit(OrderedList orderedList) {
            blocks.add(buildListBlock(orderedList, true));
        }

        @Override
        public void visit(org.commonmark.node.CustomBlock customBlock) {
            // GFM 的 TableBlock 是 CustomBlock 的子类
            if (customBlock instanceof org.commonmark.ext.gfm.tables.TableBlock tableBlock) {
                handleTable(tableBlock);
                return;
            }
            super.visit(customBlock);
        }

        /** 列表 ⇒ 一个 ListBlock（有序 / 无序）。 */
        private ListBlock buildListBlock(Node listNode, boolean ordered) {
            List<String> items = new ArrayList<>();
            Node child = listNode.getFirstChild();
            while (child != null) {
                if (child instanceof ListItem) {
                    items.add(extractInlineText(child).trim());
                }
                child = child.getNext();
            }
            return new ListBlock(provenance, ordered, items);
        }

        /** GFM 表格 ⇒ 结构化表格块（表头 + 数据行）。 */
        private void handleTable(org.commonmark.ext.gfm.tables.TableBlock tableBlock) {
            List<String> headers = new ArrayList<>();
            List<List<String>> rows = new ArrayList<>();

            Node child = tableBlock.getFirstChild();
            while (child != null) {
                if (child instanceof TableHead head) {
                    Node row = head.getFirstChild();
                    if (row instanceof TableRow tableRow) {
                        headers.addAll(extractCellTexts(tableRow));
                    }
                } else if (child instanceof TableBody body) {
                    Node row = body.getFirstChild();
                    while (row != null) {
                        if (row instanceof TableRow tableRow) {
                            rows.add(extractCellTexts(tableRow));
                        }
                        row = row.getNext();
                    }
                }
                child = child.getNext();
            }

            blocks.add(new TableBlock(provenance, headers, rows));
        }

        private List<String> extractCellTexts(TableRow row) {
            List<String> cells = new ArrayList<>();
            Node cell = row.getFirstChild();
            while (cell != null) {
                if (cell instanceof TableCell tableCell) {
                    cells.add(extractInlineText(tableCell).trim());
                }
                cell = cell.getNext();
            }
            return cells;
        }
    }

    // ===================== inline 文本拼接 =====================

    /**
     * 拼接节点内所有 inline 文本（Text / Code / Link / Emphasis 等）。
     *
     * <p>Link 保留 {@code [text](url)} 形式：知识库里要能看见原始链接，
     * 丢了它「点此申请」这类正文就断了。</p>
     */
    private static String extractInlineText(Node parent) {
        StringBuilder sb = new StringBuilder();
        Node child = parent.getFirstChild();
        while (child != null) {
            appendInline(sb, child);
            child = child.getNext();
        }
        return sb.toString();
    }

    private static void appendInline(StringBuilder sb, Node node) {
        if (node instanceof Text text) {
            sb.append(text.getLiteral());
        } else if (node instanceof Code code) {
            sb.append('`').append(code.getLiteral()).append('`');
        } else if (node instanceof Link link) {
            sb.append('[').append(extractInlineText(link)).append("](").append(link.getDestination()).append(')');
        } else if (node instanceof Image image) {
            // 必须带上 URL：只剩 alt 文本的话，md 里的图既不可引用也不可预览
            sb.append("![").append(extractInlineText(image)).append("](")
                    .append(image.getDestination() == null ? "" : image.getDestination()).append(')');
        } else if (node instanceof Emphasis || node instanceof StrongEmphasis) {
            // 保留 inline 文本，丢掉 markdown 强调标记
            sb.append(extractInlineText(node));
        } else if (node instanceof SoftLineBreak || node instanceof HardLineBreak) {
            sb.append('\n');
        } else if (node.getFirstChild() != null) {
            Node child = node.getFirstChild();
            while (child != null) {
                appendInline(sb, child);
                child = child.getNext();
            }
        }
    }

    /** 段落是否只包含一张图片（周围允许空白文本）。 */
    private static Image asStandaloneImage(Paragraph paragraph) {
        Image found = null;
        Node child = paragraph.getFirstChild();
        while (child != null) {
            if (child instanceof Image image) {
                if (found != null) {
                    return null;
                }
                found = image;
            } else if (!(child instanceof SoftLineBreak || child instanceof HardLineBreak)
                    && !(child instanceof Text text && text.getLiteral().isBlank())) {
                return null;
            }
            child = child.getNext();
        }
        return found;
    }

    /**
     * 图片节点 ⇒ 图片块。
     *
     * <p>★ 与 ragent 的差异：ragent 会把图片<b>上传到资产桶</b>再换成公开 URL；
     * 本项目<b>没有资产桶改写</b> ⇒ url 就是作者写的原样地址（外链或相对路径）。
     * description 恒为 null —— 本项目<b>不做图生文</b>，图注（alt）当 caption 用。</p>
     */
    private static ImageBlock toImageBlock(Image image, Provenance provenance) {
        String url = image.getDestination() == null ? "" : image.getDestination();
        String altText = extractInlineText(image).trim();
        String caption = !altText.isEmpty() ? altText : (image.getTitle() == null ? "" : image.getTitle());
        return new ImageBlock(provenance, url, guessImageMime(url), caption, null);
    }

    /**
     * 按地址后缀猜图片 MIME。
     *
     * <p>图片地址不经过字节探测，只能按扩展名给一个合理值；猜不出来就给 null，
     * 不编一个 {@code image/png} 糊弄过去。</p>
     */
    private static String guessImageMime(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".gif")) {
            return "image/gif";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        if (lower.endsWith(".svg")) {
            return "image/svg+xml";
        }
        return null;
    }

    private static String stripTrailingNewline(String value) {
        if (value == null) {
            return "";
        }
        return value.endsWith("\n") ? value.substring(0, value.length() - 1) : value;
    }
}
