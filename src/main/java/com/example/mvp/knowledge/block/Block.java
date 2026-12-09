package com.example.mvp.knowledge.block;

/**
 * ★ 站 30：<b>结构化块</b> —— 文档解析后的最小语义单位。
 *
 * <h3>★ 这套东西存在的理由</h3>
 * <p>站 28/29 的做法是「纯文本 → 按空行分段 → 叫它规则行」，
 * 而<b>空行不是语义边界</b>（用户原话：「没有语义的划分不可能知道哪些是真正的规则」）。
 * ragent 的做法是：解析器把文档拆成<b>带类型的块</b>（标题/段落/列表/表格/图/代码），
 * 「一块是什么」由文档结构决定，不由空行决定。</p>
 *
 * <p>做成接口而不是抽象类：七种块各自是 record（有 equals/hashCode，测试与去重都省事），
 * 而分块器的分发靠 {@code block.getClass()} 精确匹配 —— 接口同样能区分具体实现。</p>
 */
public interface Block {

    /** 块类型。 */
    BlockType type();

    /** 来源标识。 */
    Provenance provenance();

    /** 块的纯文本形态（展示与兜底渲染用；表格渲染成「列名: 值」）。 */
    String text();
}
