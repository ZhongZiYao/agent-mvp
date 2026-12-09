package com.example.mvp.knowledge.block;

/**
 * ★ 站 30：解析产物的<b>来源标识</b>（文件、sheet）。
 *
 * <p>参照 ragent 的 {@code core/parser/model/Provenance}：
 * 块的一切结构信息最终都要能回溯到"这份内容来自哪个文件/哪张表"，
 * 否则答复里的「来源」只能是猜的。</p>
 *
 * @param sourceFile 来源文件名（上传时的原始文件名）
 * @param sheetName  Excel 的 sheet 名（其它格式为 null）
 */
public record Provenance(String sourceFile, String sheetName) {

    /** 来自某个文件。 */
    public static Provenance ofFile(String sourceFile) {
        return new Provenance(sourceFile, null);
    }

    /** 没有任何来源信息（测试与极端场景）。 */
    public static Provenance empty() {
        return new Provenance(null, null);
    }
}
