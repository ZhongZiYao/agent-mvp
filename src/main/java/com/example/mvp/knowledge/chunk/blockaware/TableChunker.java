package com.example.mvp.knowledge.chunk.blockaware;

import com.example.mvp.knowledge.block.TableBlock;
import com.example.mvp.knowledge.chunk.model.ChunkDraft;
import com.example.mvp.knowledge.chunk.model.ChunkMetadata;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 30：<b>表格块分块器</b> —— 按 key-value 渲染长度累加到预算，每块都带完整表头。
 *
 * <h3>★ 参照 ragent 的 {@code core/chunk/blockaware/TableChunker}</h3>
 * <p>★ {@code rowsPerChunk} 只作<b>硬上限</b>，兼顾宽表不超嵌入上限、窄表不过度碎片化；
 * 展示文本是完整 markdown 表格，向量文本改用「列名: 值」——
 * 因为 markdown 表格靠位置对齐列名与值，<b>嵌入模型读不懂位置</b>。</p>
 *
 * <p>★ 表头不拼进向量文本：KV 正文已逐格自带列名，重复前缀会把同一张表各块的向量朝同一方向拉、
 * 压缩块间距离；表身份由章节路径承载。</p>
 */
public class TableChunker implements BlockChunker<TableBlock> {

    @Override
    public Class<TableBlock> blockType() {
        return TableBlock.class;
    }

    @Override
    public List<ChunkDraft> chunk(TableBlock block, ChunkContext ctx) {
        if (block == null) {
            return List.of();
        }
        List<String> headers = block.headers() == null ? List.of() : block.headers();
        List<List<String>> rows = block.rows() == null ? List.of() : block.rows();
        if (headers.isEmpty() && rows.isEmpty()) {
            return List.of();
        }

        // ★ 预算只量 KV 行本身，刻意不扣装配器追加的章节路径前缀
        int maxRows = Math.max(1, ctx.budget().rowsPerChunk());
        // 整张表撑得住容忍上限就不切；切开后每块虽重带表头，跨块的行间对比仍然做不了
        int budget = rows.size() <= maxRows
                && renderKeyValueRows(headers, rows).length() <= ctx.budget().toleranceChars()
                ? ctx.budget().toleranceChars()
                : Math.max(1, ctx.budget().maxChars());

        List<ChunkDraft> result = new ArrayList<>();
        if (rows.isEmpty()) {
            result.add(buildDraft(block, ctx, headers, List.of()));
            return result;
        }

        // 贪心累加：超硬上限或（非空且加入下一行会超预算）则先落块
        List<List<String>> group = new ArrayList<>();
        int groupCost = 0;
        for (List<String> row : rows) {
            int rowCost = renderKeyValueRow(headers, row).length();
            boolean overCap = group.size() >= maxRows;
            boolean overBudget = !group.isEmpty() && groupCost + rowCost > budget;
            if (overCap || overBudget) {
                result.add(buildDraft(block, ctx, headers, group));
                group = new ArrayList<>();
                groupCost = 0;
            }
            group.add(row);
            groupCost += rowCost;
        }
        result.add(buildDraft(block, ctx, headers, group));
        // ★ 只有【真被切成多片】才标记为「一片」⇒ 打包时不会被并回别的内容（见 ChunkPacker）
        return result.size() > 1 ? ChunkDraft.pieces(result) : result;
    }

    private ChunkDraft buildDraft(TableBlock block, ChunkContext ctx,
                                   List<String> headers, List<List<String>> rows) {
        ChunkMetadata metadata = ChunkMetadata.of(ctx.outlinePath(), block.provenance());
        // 章节路径由装配器统一拼进向量文本，此处只给 key-value 正文，避免重复前缀
        return ChunkDraft.of(renderMarkdownTable(headers, rows),
                renderKeyValueRows(headers, rows), metadata);
    }

    private String renderKeyValueRows(List<String> headers, List<List<String>> rows) {
        StringBuilder sb = new StringBuilder();
        for (List<String> row : rows) {
            String line = renderKeyValueRow(headers, row);
            if (line.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append(line);
        }
        return sb.toString();
    }

    /** 单行渲染成「列名: 值」，"; " 拼接、跳过空值；整行空返回空串。 */
    private String renderKeyValueRow(List<String> headers, List<String> row) {
        StringBuilder line = new StringBuilder();
        for (int c = 0; c < row.size(); c++) {
            String value = row.get(c);
            if (value == null || value.isEmpty()) {
                continue;
            }
            String key = c < headers.size() ? headers.get(c) : "";
            if (!line.isEmpty()) {
                line.append("; ");
            }
            if (!key.isEmpty()) {
                line.append(oneLine(key)).append(": ");
            }
            line.append(oneLine(value));
        }
        return line.toString();
    }

    /** 把 cell 内换行压成空格：key 与 value 之间夹一个断行会影响检索。 */
    private static String oneLine(String text) {
        return text.replaceAll("\\r\\n|\\r|\\n", " ");
    }

    private String renderMarkdownTable(List<String> headers, List<List<String>> rows) {
        StringBuilder sb = new StringBuilder();
        appendRow(sb, headers);
        appendSeparator(sb, headers.size());
        for (List<String> row : rows) {
            appendRow(sb, row);
        }
        if (!sb.isEmpty() && sb.charAt(sb.length() - 1) == '\n') {
            sb.deleteCharAt(sb.length() - 1);
        }
        return sb.toString();
    }

    private void appendRow(StringBuilder sb, List<String> cells) {
        sb.append('|');
        for (String cell : cells) {
            sb.append(' ').append(sanitizeCell(cell)).append(" |");
        }
        sb.append('\n');
    }

    /** 单元格内换行转 {@code <br>}（裸换行会从中间截断表格行），竖线转义。 */
    private String sanitizeCell(String cell) {
        if (cell == null || cell.isEmpty()) {
            return "";
        }
        return cell.replace("|", "\\|").replaceAll("\\r\\n|\\r|\\n", "<br>");
    }

    private void appendSeparator(StringBuilder sb, int colCount) {
        sb.append('|');
        sb.append("---|".repeat(Math.max(0, colCount)));
        sb.append('\n');
    }
}
