package com.example.mvp.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * ★ 站 14：知识库片段 PO —— 对应 {@code cs_knowledge} 表。
 *
 * <p>站 14 的「政策直查」工具（{@code search_policy}）查的就是它：
 * 退款到账时间、退货时限、运费险规则、换货条件这类<b>模型不可能自己知道</b>的业务规则。
 * 走的是关键词/分类匹配，<b>不是向量检索</b>（RAG 路线另议）。</p>
 *
 * <p><b>⚠️ 刻意不映射 {@code embedding} 列</b>：那一列是 {@code JSONB}，
 * 而 MyBatis 以 VARCHAR 传参时 PG 会报 42804 类型不匹配（schema 注释里记着这个坑）。
 * 本工具只读标题/正文/分类，不碰向量 ⇒ <b>不声明这个字段，就不会出现在 SQL 里</b>。</p>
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

    /** 标题。 */
    private String title;

    /** 正文（切块后的片段）。 */
    private String content;

    /** 来源文件。 */
    private String source;

    /** 分类（如 退款/退货/物流/换货）。 */
    private String category;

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

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getCategory() {
        return category;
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
