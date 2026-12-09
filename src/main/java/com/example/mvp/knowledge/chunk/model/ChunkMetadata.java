package com.example.mvp.knowledge.chunk.model;

import com.example.mvp.knowledge.block.Provenance;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 30：<b>块的结构化元数据</b>。
 *
 * <p>★ 参照 ragent 的 {@code core/chunk/model/ChunkMetadata}：
 * {@link #toMap()} 是元数据的唯一序列化点（向量表的 payload、块表的列都由它出），
 * 新增字段只改这一处。</p>
 *
 * @param outlinePath 章节层级路径（块所属的标题链，如 ["售后政策", "退款到账时间"]）
 * @param provenance  原始来源（文件、sheet）
 * @param extras      开放扩展位（块级加工产出与调用方注入的文档级元数据）
 */
public record ChunkMetadata(List<String> outlinePath, Provenance provenance, Map<String, Object> extras) {

    /** 序列化的键名（snake_case，与向量表 payload 一致）。 */
    public static final String KEY_OUTLINE_PATH = "outline_path";
    public static final String KEY_SOURCE_FILE = "source_file";
    public static final String KEY_SHEET_NAME = "sheet_name";

    public ChunkMetadata {
        outlinePath = outlinePath == null ? List.of() : List.copyOf(outlinePath);
        extras = extras == null || extras.isEmpty() ? Map.of() : Map.copyOf(extras);
    }

    /** 空元数据：测试与确实没有任何结构信息的场景。 */
    public static ChunkMetadata empty() {
        return new ChunkMetadata(List.of(), null, Map.of());
    }

    /** 带章节路径的元数据（最常用的一种）。 */
    public static ChunkMetadata of(List<String> outlinePath, Provenance provenance) {
        return new ChunkMetadata(outlinePath, provenance, Map.of());
    }

    /** 合并扩展位并返回新对象。 */
    public ChunkMetadata withExtras(Map<String, Object> additional) {
        if (additional == null || additional.isEmpty()) {
            return this;
        }
        Map<String, Object> merged = new LinkedHashMap<>(extras);
        merged.putAll(additional);
        return new ChunkMetadata(outlinePath, provenance, merged);
    }

    /**
     * 序列化为向量表 payload 用的扁平 Map：空值一律不写入。
     *
     * <p>★ 扩展位先写、结构化键后写：结构化事实是权威，加工产物不得覆盖它。</p>
     */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.putAll(extras);
        if (!outlinePath.isEmpty()) {
            map.put(KEY_OUTLINE_PATH, new ArrayList<>(outlinePath));
        }
        if (provenance != null) {
            putIfPresent(map, KEY_SOURCE_FILE, provenance.sourceFile());
            putIfPresent(map, KEY_SHEET_NAME, provenance.sheetName());
        }
        return map;
    }

    private static void putIfPresent(Map<String, Object> map, String key, String value) {
        if (value != null && !value.isBlank()) {
            map.put(key, value);
        }
    }
}
