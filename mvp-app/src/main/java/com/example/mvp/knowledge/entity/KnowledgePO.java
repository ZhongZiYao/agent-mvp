package com.example.mvp.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * ★ 站 14 起：知识库片段 PO —— 对应 {@code cs_knowledge} 表。
 *
 * <h3>★ 站 30：这张表的语义从「规则行」变成了「块行」</h3>
 * <p>站 28/29 时它存的是「按空行分段猜出来的规则」；站 30 照参考实现改成
 * <b>文档切出来的块</b>（对齐参考实现的 {@code t_knowledge_chunk}）：
 * 一个上传文档 ⇒ 若干块，每块一行，{@code doc_id + chunk_index} 唯一。</p>
 *
 * <p>站 14 的「政策直查」工具（{@code search_policy}）与站 22 的 2-gram 关键词路
 * 查的还是这张表 —— <b>角色没变</b>（它是关键词路的语料），只是"一行"从"一条规则"
 * 变成了"一个块"。</p>
 *
 * <p><b>⚠️ 刻意不映射 {@code embedding} 列</b>：那一列是 {@code JSONB}，
 * 而 MyBatis 以 VARCHAR 传参时 PG 会报 42804 类型不匹配（schema 注释里记着这个坑）。
 * 本 PO 只读标题/正文/分类，不碰向量 ⇒ <b>不声明这个字段，就不会出现在 SQL 里</b>。</p>
 *
 * <p><b>为什么这张表不进用户范围过滤</b>：售后政策对所有用户一致、也没有 user_id 列，
 * 它在 {@code UserScopeLineHandler} 的白名单里。</p>
 */
@TableName("cs_knowledge")
public class KnowledgePO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 文档 id（检索结果的标识，也是「来源标注」的锚点）。 */
    private String docId;

    /** ★ 站 30：块序号（同一文档内从 0 递增）。 */
    private Integer chunkIndex;

    /** 标题。 */
    private String title;

    /** 正文（块的展示文本）。 */
    private String content;

    /** ★ 站 30：向量文本（章节路径 + 正文）—— 重建向量的唯一来源。 */
    private String embeddingText;

    /** ★ 站 30：章节层级路径（人读格式，如 "售后政策 / 退款规则"）。 */
    private String outlinePath;

    /** ★ 站 30：块内容哈希（幂等/去重用）。 */
    private String contentHash;

    /** 来源文件。 */
    private String source;

    /** 分类（如 退款/退货/物流/换货）。 */
    private String category;

    /**
     * ★ 站 100：<b>块级启停</b>（1 = 启用 / 0 = 停用）。
     *
     * <p>★ 为什么要「停用」而不是只有「删除」：政策写错了但还没改好时，
     * 先停用（<b>立刻不进召回</b>）比删除安全 —— 原文还在、能对照、随时启用回来。</p>
     */
    private Integer enabled;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getDocId() {
        return docId;
    }

    public void setDocId(String docId) {
        this.docId = docId;
    }

    public Integer getChunkIndex() {
        return chunkIndex;
    }

    public void setChunkIndex(Integer chunkIndex) {
        this.chunkIndex = chunkIndex;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getEmbeddingText() {
        return embeddingText;
    }

    public void setEmbeddingText(String embeddingText) {
        this.embeddingText = embeddingText;
    }

    public String getOutlinePath() {
        return outlinePath;
    }

    public void setOutlinePath(String outlinePath) {
        this.outlinePath = outlinePath;
    }

    public String getContentHash() {
        return contentHash;
    }

    public void setContentHash(String contentHash) {
        this.contentHash = contentHash;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getCategory() {
        return category;
    }

    /** 块级启停（空 ⇒ 视为启用，避免历史数据被误判成停用）。 */
    public Integer getEnabled() {
        return enabled == null ? 1 : enabled;
    }

    public void setEnabled(Integer enabled) {
        this.enabled = enabled;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }

    public LocalDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(LocalDateTime updateTime) {
        this.updateTime = updateTime;
    }
}
