package com.example.mvp.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * ★ 站 32 阶段二：长期记忆 PO —— 对应 {@code cs_long_term_memory} 表。
 *
 * <p><b>★ 注意这张表【不在】DAO 层用户过滤的白名单里</b> ——
 * 也就是说 {@code TenantLineInnerInterceptor} 会自动给它补上
 * {@code AND user_id = 当前身份} ⇒ <b>用户隔离在 SQL 层自动生效</b>，
 * 业务代码忘了写 where 也越不了权（与站 11 的理念一致）。</p>
 *
 * <p>而 {@code cs_long_term_memory_cursor} 表<b>在</b>白名单里 ——
 * 它的主键就是 user_id，<b>没有 user_id 列</b>，
 * 被自动补条件就会报「列不存在」（同 {@code cs_knowledge_document} 那个坑）。</p>
 */
@TableName("cs_long_term_memory")
public class LongTermMemoryDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String userId;

    /** 记忆正文（一句事实）。 */
    private String content;

    /**
     * ★ 站 32 阶段三补：分类标签（IDENTITY / PREFERENCE / CONSTRAINT）。
     *
     * <p>为 NULL 时按 {@code LongTermMemoryItem#classify} 的规则兜底
     * ⇒ <b>老数据不用回填也能用</b>（V9 迁移还是回填了，让数据更干净）。</p>
     */
    private String category;

    /** BACKGROUND / FLUSH。 */
    private String sourceType;

    /** 来源消息号（可追溯）。 */
    private String sourceMessageId;

    /** 这条事实在对话里被表达的时间。 */
    private LocalDateTime expressedAt;

    /** 失效时间；NULL = 有效（删除走失效，不物理删）。 */
    private LocalDateTime invalidAt;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public String getSourceType() {
        return sourceType;
    }

    public void setSourceType(String sourceType) {
        this.sourceType = sourceType;
    }

    public String getSourceMessageId() {
        return sourceMessageId;
    }

    public void setSourceMessageId(String sourceMessageId) {
        this.sourceMessageId = sourceMessageId;
    }

    public LocalDateTime getExpressedAt() {
        return expressedAt;
    }

    public void setExpressedAt(LocalDateTime expressedAt) {
        this.expressedAt = expressedAt;
    }

    public LocalDateTime getInvalidAt() {
        return invalidAt;
    }

    public void setInvalidAt(LocalDateTime invalidAt) {
        this.invalidAt = invalidAt;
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
