package com.example.mvp.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * ★ 站 32 阶段二：长期记忆游标 PO —— 对应 {@code cs_long_term_memory_cursor} 表。
 *
 * <p><b>★ 这张表在 DAO 层用户过滤的白名单里</b>（主键就是 user_id，没有 user_id 列）。</p>
 *
 * @param userId       主键（= 用户 id，列名就是 {@code user_id}）
 * @param lastMessageId 最后一个已学消息的 id（<b>没有则为空</b>）
 */
@TableName("cs_long_term_memory_cursor")
public class LongTermMemoryCursorDO {

    /**
     * ★ 主键列名是 {@code user_id}（不是 {@code id}）。
     *
     * <p>⚠️【实测踩过的坑】第一版这里写成 {@code private String id;} ⇒
     * MyBatis-Plus 按字段名映射列名 ⇒ 生成的 SQL 是
     * {@code SELECT id, ... FROM cs_long_term_memory_cursor} ⇒
     * {@code ERROR: column "id" does not exist}。
     * <b>而单测全绿</b>（内存实现根本不碰 DO）⇒ 只有真机才暴露。</p>
     */
    @TableId(value = "user_id", type = IdType.INPUT)
    private String userId;

    private String lastMessageId;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getLastMessageId() {
        return lastMessageId;
    }

    public void setLastMessageId(String lastMessageId) {
        this.lastMessageId = lastMessageId;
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
