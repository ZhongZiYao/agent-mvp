package com.example.mvp.core.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.core.entity.ToolCallTraceDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 工具调用级留痕（站 72）。
 *
 * <p>同样用自定义 {@code @Select} 按会话查（理由见 {@link TurnTraceMapper}）。</p>
 */
@Mapper
public interface ToolCallTraceMapper extends BaseMapper<ToolCallTraceDO> {

    /** 显式 INSERT（理由见 {@code TurnTraceMapper#insertTrace}）。 */
    @Insert("insert into cs_tool_call_trace (turn_id, session_id, user_id, tool_name, "
            + "args_digest, status, cost_ms, error, create_time) "
            + "values (#{turnId}, #{sessionId}, #{userId}, #{toolName}, "
            + "#{argsDigest}, #{status}, #{costMs}, #{error}, now())")
    @InterceptorIgnore(tenantLine = "true")
    int insertCall(ToolCallTraceDO row);

    /** 按会话号取该会话的工具调用留痕（按时间正序）。 */
    @Select("select * from cs_tool_call_trace where session_id = #{sessionId} order by create_time asc, id asc")
    List<ToolCallTraceDO> findBySession(String sessionId);
}
