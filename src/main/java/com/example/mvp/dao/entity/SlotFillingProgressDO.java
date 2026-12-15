package com.example.mvp.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 槽位收集进度（站 50）。
 *
 * <p>它是「多轮任务态」的落点：模型靠对话历史记住已问过什么，
 * 而历史会被裁剪 ⇒ 收集进度必须自己落库。
 * 与 customer_work 的 SlotFillingProgress 同构。</p>
 */
@TableName("cs_slot_filling_progress")
public class SlotFillingProgressDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** progress_key = sessionId:formName。 */
    private String progressKey;

    /** 会话号。 */
    private String sessionId;

    /** 用户标识（数据范围：所有读写都按它过滤）。 */
    private String userId;

    /** 表单名（refund / return / exchange ...）。 */
    private String formName;

    /** 已收集槽位（JSON 对象）。 */
    private String collected;

    /** 上一轮正在追问的槽位名。 */
    private String asking;

    /** 创建时间。 */
    private LocalDateTime createTime;

    /** 更新时间。 */
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getProgressKey() {
        return progressKey;
    }

    public void setProgressKey(String progressKey) {
        this.progressKey = progressKey;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getFormName() {
        return formName;
    }

    public void setFormName(String formName) {
        this.formName = formName;
    }

    public String getCollected() {
        return collected;
    }

    public void setCollected(String collected) {
        this.collected = collected;
    }

    public String getAsking() {
        return asking;
    }

    public void setAsking(String asking) {
        this.asking = asking;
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
