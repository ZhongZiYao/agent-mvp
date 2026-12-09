package com.example.mvp.knowledge.block;

import java.util.List;

/**
 * ★ 站 30：表格块（结构化：表头 + 数据行）。
 *
 * <p>表格单立一块、且按行切：站 29 说过「表格的单元格顺序还原对本项目没有价值」，
 * 但<b>把表格拍平成一段再按字符切</b>更糟 —— 断面会停在单元格中间，
 * 检索命中的是「| 订单号 | 金额 |」这种碎片。</p>
 */
public record TableBlock(Provenance provenance, List<String> headers, List<List<String>> rows) implements Block {

    public TableBlock {
        headers = headers == null ? List.of() : List.copyOf(headers);
        rows = rows == null ? List.of() : rows.stream().map(List::copyOf).toList();
    }

    @Override
    public BlockType type() {
        return BlockType.TABLE;
    }

    /** 渲染成「列名: 值」逐行文本（向量与关键词都能读）。 */
    @Override
    public String text() {
        StringBuilder sb = new StringBuilder();
        for (List<String> row : rows) {
            for (int i = 0; i < row.size(); i++) {
                if (i > 0) {
                    sb.append(" | ");
                }
                String header = i < headers.size() ? headers.get(i) : "";
                sb.append(header.isBlank() ? row.get(i) : header + ": " + row.get(i));
            }
            sb.append('\n');
        }
        return sb.toString().strip();
    }
}
