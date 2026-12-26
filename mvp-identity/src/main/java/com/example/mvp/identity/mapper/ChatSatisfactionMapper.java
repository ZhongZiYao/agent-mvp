package com.example.mvp.identity.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.identity.entity.ChatSatisfactionDO;
import org.apache.ibatis.annotations.Mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
/**
 * ★ 站 68：cs_chat_satisfaction 的数据访问。
 *
 * <p>⚠️ 管理端要跨用户看 ⇒ 这里<b>不做</b>用户过滤（过滤由接口层的管理员角色判定兜住）。</p>
 */
@Mapper
public interface ChatSatisfactionMapper extends BaseMapper<ChatSatisfactionDO> {

    /** 按用户列最近的评分（用户侧「我的评价」—— ★ 带用户过滤，不绕过）。 */
    @Select("SELECT * FROM cs_chat_satisfaction WHERE user_id = #{userId} "
            + "ORDER BY create_time DESC LIMIT #{limit}")
    List<ChatSatisfactionDO> listByUser(@Param("userId") String userId, @Param("limit") int limit);

    /**
     * 管理端：按时间倒序列出全部评分。
     *
     * <p>★ <b>必须 {@code @InterceptorIgnore(tenantLine = "true")}</b>：
     * 用户范围拦截器会自动补 {@code user_id = 当前用户} ⇒ 管理端就<b>只能看到自己的</b>反馈
     * （实测：加与管理端就查不到任何东西）。跨用户的口径只能由<b>管理员角色</b>兜住
     * （与 {@code RefundMapper#listPendingForApproval} 同一套）。</p>
     */
    @Select("SELECT * FROM cs_chat_satisfaction ORDER BY create_time DESC LIMIT #{limit}")
    @InterceptorIgnore(tenantLine = "true")
    List<ChatSatisfactionDO> listAll(@Param("limit") int limit);
}
