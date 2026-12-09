package com.example.mvp.knowledge.block;

/**
 * ★ 站 30：结构化块的<b>类型枚举</b>。
 *
 * <p>为什么要显式枚举：分块器按<b>块的类型</b>查表分发（ragent 的做法），
 * 而"块是什么"必须由解析器说了算 —— 不能由"空行"猜。</p>
 */
public enum BlockType {

    /** 标题（带层级 1~6）。 */
    HEADING,
    /** 段落。 */
    PARAGRAPH,
    /** 列表（有序 / 无序）。 */
    LIST,
    /** 表格（结构化：表头 + 数据行）。 */
    TABLE,
    /** HTML 表格（MinerU 抽出来的表格是 HTML）。 */
    HTML_TABLE,
    /** 图片。 */
    IMAGE,
    /** 代码块。 */
    CODE
}
