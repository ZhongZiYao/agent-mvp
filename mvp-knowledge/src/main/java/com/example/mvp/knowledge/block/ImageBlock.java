package com.example.mvp.knowledge.block;

/**
 * ★ 站 30：图片块。
 *
 * <p>本项目<b>不做图生文</b>（划线了，不在范围）⇒ 图的向量文本只能回落成
 * 标题/说明文字或链接本身。留这个类型是为了「结构不丢」：
 * 图片块存在，但描述可能是空的。</p>
 *
 * @param url         图片地址（资产桶里的公开 URL）
 * @param mime        图片 MIME
 * @param caption    图注（Markdown 里图片独占一段时的文字）
 * @param description 图生文描述（本项目默认为空）
 */
public record ImageBlock(Provenance provenance, String url, String mime,
                          String caption, String description) implements Block {

    @Override
    public BlockType type() {
        return BlockType.IMAGE;
    }

    /** 优先用描述，其次图注，都没有就只剩链接。 */
    @Override
    public String text() {
        if (description != null && !description.isBlank()) {
            return description;
        }
        if (caption != null && !caption.isBlank()) {
            return caption;
        }
        return url == null ? "" : url;
    }
}
