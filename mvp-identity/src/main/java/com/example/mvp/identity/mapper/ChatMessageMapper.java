package com.example.mvp.identity.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.identity.entity.ChatMessageDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 聊天消息 Mapper。
 *
 * <p>游标翻页用 {@code LambdaQueryWrapper} 的 {@code lt(ChatMessageDO::getId, beforeId)}
 * —— <b>不要用 {@code last("LIMIT ...")}</b>（SQL 拼接有注入面，且破坏可移植性），
 * MyBatis-Plus 的 {@code Page} 或 wrapper 的 {@code last} 都应谨慎。</p>
 */
@Mapper
public interface ChatMessageMapper extends BaseMapper<ChatMessageDO> {

    /**
     * ★ 站 101：<b>管理员按会话读消息</b>（跨用户，正序）。
     *
     * <p>★ 同上：<b>绕过用户范围过滤</b>，靠 {@code @RequireAdmin} 守住。</p>
     */
    @Select("select message_id, session_id, user_id, role, content, finish_reason, "
            + "prompt_tokens, completion_tokens, create_time "
            + "from cs_message where session_id = #{sessionId} "
            + "order by create_time asc, id asc limit #{limit} offset #{offset}")
    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> adminPageBySession(@Param("sessionId") String sessionId,
                                                 @Param("limit") int limit,
                                                 @Param("offset") int offset);

    /** 某个会话的消息总条数。 */
    @Select("select count(*) from cs_message where session_id = #{sessionId}")
    @InterceptorIgnore(tenantLine = "true")
    long countBySession(@Param("sessionId") String sessionId);
}
