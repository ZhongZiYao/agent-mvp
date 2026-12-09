package com.example.mvp.knowledge.chunk.blockaware;

import com.example.mvp.knowledge.chunk.model.ChunkBudget;

import java.util.List;

/**
 * ★ 站 30：<b>分块上下文</b> —— 块所属的章节路径 + 预算。
 *
 * @param outlinePath 章节路径（块所属的标题链）
 * @param budget      分块预算
 */
public record ChunkContext(List<String> outlinePath, ChunkBudget budget) {

    public ChunkContext {
        outlinePath = outlinePath == null ? List.of() : List.copyOf(outlinePath);
    }

    /** 上下文里没有章节路径时的便捷构造。 */
    public static ChunkContext of(ChunkBudget budget) {
        return new ChunkContext(List.of(), budget);
    }

    /** 带章节路径的便捷构造。 */
    public static ChunkContext of(List<String> outlinePath, ChunkBudget budget) {
        return new ChunkContext(outlinePath, budget);
    }
}
