package com.example.mvp.knowledge.chunk.model;

import java.util.List;

/**
 * ★ 站 30：<b>切分产出的草稿</b>（还没装配成块）。
 *
 * <p>★ 参照 ragent 的 {@code core/chunk/model/ChunkDraft}：
 * 草稿与成品块分开，是为了「打包（合并）」与「装配（拼章节前缀、分配 id）」能分两层做 ——
 * 打包只能在拼前缀之前发生。</p>
 *
 * @param content  展示文本（原文照抄，标题按原文位置已在正文里）
 * @param body     检索正文（可与展示文本不同：图片块用描述、表格块用「列名: 值」渲染；null ⇒ 回落 content）
 * @param metadata 块元数据（章节路径、来源）
 * @param piece    是否是「一个大块被切开的一片」
 * @param heading  是否是标题（标题块/以标题起头的草稿）
 */
public record ChunkDraft(String content, String body, ChunkMetadata metadata, boolean piece, boolean heading) {

    public ChunkDraft {
        metadata = metadata == null ? ChunkMetadata.empty() : metadata;
    }

    /** 普通草稿（展示文本 = 检索正文）。 */
    public static ChunkDraft of(String content, ChunkMetadata metadata) {
        return new ChunkDraft(content, null, metadata, false, false);
    }

    /** 展示文本与检索正文不同。 */
    public static ChunkDraft of(String content, String body, ChunkMetadata metadata) {
        return new ChunkDraft(content, body, metadata, false, false);
    }

    /** 标题草稿（打包时用它切节）。 */
    public static ChunkDraft heading(String content, ChunkMetadata metadata) {
        return new ChunkDraft(content, null, metadata, false, true);
    }

    /** 一个大块被切开的一片。 */
    public static List<ChunkDraft> pieces(List<ChunkDraft> parts) {
        return parts.stream().map(d -> new ChunkDraft(d.content(), d.body(), d.metadata(), true, d.heading())).toList();
    }

    /** 检索正文：有显式正文就用它，否则回落展示文本。 */
    public String effectiveBody() {
        return body != null && !body.isBlank() ? body : content;
    }

    /** 是否带显式检索正文。 */
    public boolean hasExplicitBody() {
        return body != null && !body.isBlank();
    }
}
