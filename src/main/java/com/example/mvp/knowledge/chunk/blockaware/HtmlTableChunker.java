package com.example.mvp.knowledge.chunk.blockaware;

import com.example.mvp.knowledge.block.HtmlTableBlock;
import com.example.mvp.knowledge.chunk.model.ChunkDraft;
import com.example.mvp.knowledge.chunk.model.ChunkMetadata;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ★ 站 30：<b>HTML 表格块分块器</b> —— 按 {@code <tr>} 切。
 *
 * <p>★ 参照 ragent 的 {@code core/chunk/blockaware/HtmlTableChunker}：
 * MinerU 抽出来的表格是原始 HTML ⇒ 必须单独处理
 * （落成段落会被按字符硬切、断面停在标签中间）。</p>
 *
 * <p>★ 展示文本保留 HTML 原貌（前端能原样渲染），<b>检索正文</b>另做一份纯文本
 * （「列名: 值」逐行）—— 向量不该被标签噪声带偏。</p>
 */
public class HtmlTableChunker implements BlockChunker<HtmlTableBlock> {

    /** 表格行。 */
    private static final Pattern ROW = Pattern.compile("<tr[^>]*>(.*?)</tr>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    /** 单元格。 */
    private static final Pattern CELL = Pattern.compile("<t[dh][^>]*>(.*?)</t[dh]>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    /** 标签。 */
    private static final Pattern TAG = Pattern.compile("<[^>]+>");

    @Override
    public Class<HtmlTableBlock> blockType() {
        return HtmlTableBlock.class;
    }

    @Override
    public List<ChunkDraft> chunk(HtmlTableBlock block, ChunkContext ctx) {
        if (block == null || block.html() == null || block.html().isBlank()) {
            return List.of();
        }
        int rowsPerChunk = Math.max(1, ctx.budget().rowsPerChunk());
        ChunkMetadata metadata = ChunkMetadata.of(ctx.outlinePath(), block.provenance());

        List<String> rows = new ArrayList<>();
        Matcher matcher = ROW.matcher(block.html());
        while (matcher.find()) {
            rows.add(matcher.group(1));
        }
        if (rows.isEmpty()) {
            // 没有可识别的行 ⇒ 整块按纯文本处理（别丢内容）
            return List.of(ChunkDraft.of(block.html(), stripTags(block.html()), metadata));
        }

        List<String> header = new ArrayList<>();
        List<String> dataRows = new ArrayList<>();
        for (String row : rows) {
            List<String> cells = cellsOf(row);
            if (header.isEmpty() && !cells.isEmpty()) {
                header = cells;
                continue;
            }
            dataRows.add(row);
        }

        List<ChunkDraft> result = new ArrayList<>();
        List<String> current = new ArrayList<>();
        for (String row : dataRows) {
            current.add(row);
            if (current.size() >= rowsPerChunk) {
                result.add(draft(block, header, current, metadata));
                current = new ArrayList<>();
            }
        }
        if (!current.isEmpty()) {
            result.add(draft(block, header, current, metadata));
        }
        return result;
    }

    /** 一块表格：展示文本是 HTML 片段，检索正文是「列名: 值」逐行文本。 */
    private ChunkDraft draft(HtmlTableBlock block, List<String> header, List<String> rows,
                             ChunkMetadata metadata) {
        StringBuilder html = new StringBuilder("<table>");
        if (!header.isEmpty()) {
            html.append("<thead><tr>");
            for (String cell : header) {
                html.append("<th>").append(cell).append("</th>");
            }
            html.append("</tr></thead>");
        }
        html.append("<tbody>");
        for (String row : rows) {
            html.append("<tr>").append(row).append("</tr>");
        }
        html.append("</tbody></table>");

        StringBuilder body = new StringBuilder();
        for (String row : rows) {
            List<String> cells = cellsOf(row);
            for (int i = 0; i < cells.size(); i++) {
                if (i > 0) {
                    body.append(" | ");
                }
                String name = i < header.size() ? header.get(i) : "";
                body.append(name.isBlank() ? cells.get(i) : name + ": " + cells.get(i));
            }
            body.append('\n');
        }
        return ChunkDraft.of(html.toString(), body.toString().strip(), metadata);
    }

    /** 取一行的单元格文本。 */
    private List<String> cellsOf(String row) {
        List<String> cells = new ArrayList<>();
        Matcher matcher = CELL.matcher(row);
        while (matcher.find()) {
            cells.add(stripTags(matcher.group(1)).trim());
        }
        return cells;
    }

    /** 去标签（保留文本）。 */
    private static String stripTags(String html) {
        return TAG.matcher(html).replaceAll("").replace("&nbsp;", " ").trim();
    }
}
