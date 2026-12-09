package com.example.mvp.knowledge.chunk.model;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 30：<b>块装配器</b> —— 草稿 → 成品块的唯一通道。
 *
 * <h3>★ 参照 ragent 的 {@code core/chunk/model/ChunkAssembler}</h3>
 * <p><b>展示文本原样落地，章节上下文只补进向量文本</b>：
 * {@code content} 是文档原貌（标题按原文位置已在正文里，再拼一份合成前缀等于篡改原文），
 * 而 {@code embeddingText} 才是检索时用的那一串 —— 章节路径正是靠它补齐的。</p>
 */
public final class ChunkAssembler {

    /** 章节路径与正文之间的分隔。 */
    private static final String CONTEXT_SEPARATOR = "\n";

    /** 章节路径各级之间的分隔。 */
    private static final String OUTLINE_SEPARATOR = " / ";

    private ChunkAssembler() {
    }

    /** 批量装配：序号按列表顺序从 0 起分配。 */
    public static List<Chunk> assembleAll(List<ChunkDraft> drafts) {
        if (drafts == null || drafts.isEmpty()) {
            return List.of();
        }
        List<Chunk> chunks = new ArrayList<>(drafts.size());
        for (int i = 0; i < drafts.size(); i++) {
            chunks.add(assemble(i, drafts.get(i)));
        }
        return chunks;
    }

    /** 单块装配：块 id 用「文档 id + 序号」的稳定形式（不引入随机 id ⇒ 重切后 id 不变）。 */
    public static Chunk assemble(int index, ChunkDraft draft) {
        return assemble(chunkId(draft, index), index, draft);
    }

    /** 用既有块 id 装配（人工编辑单块后重新入库时用）。 */
    public static Chunk assemble(String chunkId, int index, ChunkDraft draft) {
        ChunkMetadata metadata = draft.metadata();
        return new Chunk(chunkId, index, draft.content(),
                composeEmbeddingText(metadata, draft.effectiveBody(), draft.content()), metadata);
    }

    /** 块 id：优先用元数据里的 doc_id，否则退化成序号。 */
    private static String chunkId(ChunkDraft draft, int index) {
        String docId = draft.metadata().provenance() == null ? null
                : draft.metadata().provenance().sourceFile();
        return docId == null || docId.isBlank() ? "c" + index : docId + "#c" + index;
    }

    /**
     * 向量文本：<b>章节路径中正文尚未覆盖的那一段</b> + 正文。
     *
     * <p>同一节被切成多块时，只有首块的正文自带标题 ⇒ 路径前缀是续块唯一的章节词面来源；
     * 首块把自带的那几级再拼一遍只是把章节名连写两次，白占向量里的位置。</p>
     */
    private static String composeEmbeddingText(ChunkMetadata metadata, String body, String content) {
        StringBuilder sb = new StringBuilder();
        appendIfPresent(sb, missingOutlinePrefix(metadata, content));
        appendIfPresent(sb, body);
        return sb.toString();
    }

    /**
     * 取正文尚未覆盖的那截章节路径：路径自根向下，块自带的标题必然是它的一个后缀 ⇒ 截到首个命中即可。
     *
     * <p>★ 按<b>级</b>判断而不是「含标题就不拼」：
     * 从 {@code ### 1.3} 起头的块自带末级标题却不带章级，整条省掉会把章级上下文一并丢掉。</p>
     */
    private static String missingOutlinePrefix(ChunkMetadata metadata, String content) {
        List<String> path = metadata.outlinePath();
        int keep = 0;
        while (keep < path.size() && (content == null || !content.contains(path.get(keep)))) {
            keep++;
        }
        return keep == 0 ? null : String.join(OUTLINE_SEPARATOR, path.subList(0, keep));
    }

    private static void appendIfPresent(StringBuilder sb, String part) {
        if (part == null || part.isBlank()) {
            return;
        }
        if (!sb.isEmpty()) {
            sb.append(CONTEXT_SEPARATOR);
        }
        sb.append(part.strip());
    }
}
