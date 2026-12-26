package com.example.mvp.knowledge.mapper;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.knowledge.entity.KnowledgeGapDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * ★ 站 70：{@code cs_knowledge_gap} 的数据访问。
 *
 * <p>★ 管理端要跨用户看 ⇒ 必须 {@code @InterceptorIgnore(tenantLine = "true")}
 * （与 {@code RefundMapper} / {@code ChatSatisfactionMapper} 同一套口径：
 * 用户范围过滤会让管理端只看到自己的数据 —— 站 68 实测踩过）。</p>
 */
@Mapper
public interface KnowledgeGapMapper extends BaseMapper<KnowledgeGapDO> {

    /** 按状态列缺口（管理端）。 */
    @Select("SELECT * FROM cs_knowledge_gap WHERE status = #{status} ORDER BY create_time DESC LIMIT #{limit}")
    @InterceptorIgnore(tenantLine = "true")
    List<KnowledgeGapDO> listByStatus(@Param("status") String status, @Param("limit") int limit);

    /**
     * ★ 按 id 查一行（管理端）。
     *
     * <p>⚠️ <b>不能直接用 BaseMapper#selectById</b>：用户范围过滤会自动补 {@code user_id = 当前用户}
     * ⇒ 管理端按 id 查【别人的】缺口会查不到 ⇒ 后面「派生候选」就报「找不到该知识缺口」。
     * （★ 这是同一个坑的第三次出现：站 68 管理端列表、站 70 按 id 查。）</p>
     */
    @Select("SELECT * FROM cs_knowledge_gap WHERE id = #{id}")
    @InterceptorIgnore(tenantLine = "true")
    KnowledgeGapDO gapById(@Param("id") Long id);

    /** 同一条未解决的缺口（判重用）。 */
    @Select("SELECT * FROM cs_knowledge_gap WHERE question = #{question} AND status = 'OPEN' "
            + "ORDER BY id DESC LIMIT 1")
    @InterceptorIgnore(tenantLine = "true")
    KnowledgeGapDO findOpenByQuestion(@Param("question") String question);
}
