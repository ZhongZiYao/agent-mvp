package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.ChatMessageDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 聊天消息 Mapper。
 *
 * <p>游标翻页用 {@code LambdaQueryWrapper} 的 {@code lt(ChatMessageDO::getId, beforeId)}
 * —— <b>不要用 {@code last("LIMIT ...")}</b>（SQL 拼接有注入面，且破坏可移植性），
 * MyBatis-Plus 的 {@code Page} 或 wrapper 的 {@code last} 都应谨慎。</p>
 */
@Mapper
public interface ChatMessageMapper extends BaseMapper<ChatMessageDO> {
}
