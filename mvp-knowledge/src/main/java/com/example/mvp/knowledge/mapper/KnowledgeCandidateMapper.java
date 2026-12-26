package com.example.mvp.knowledge.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.knowledge.entity.KnowledgeCandidateDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * ★ 站 70：{@code cs_knowledge_candidate} 的数据访问（管理端跨用户 ⇒ 绕过用户范围过滤）。
 */
@Mapper
public interface KnowledgeCandidateMapper extends BaseMapper<KnowledgeCandidateDO> {

    /** ★ 按 id 查一行（管理端；★ 必须绕过用户范围过滤，同上）。 */
    @Select("SELECT * FROM cs_knowledge_candidate WHERE id = #{id}")
    @InterceptorIgnore(tenantLine = "true")
    KnowledgeCandidateDO candidateById(@Param("id") Long id);

    /** 按状态列候选规则。 */
    @Select("SELECT * FROM cs_knowledge_candidate WHERE status = #{status} "
            + "ORDER BY create_time DESC LIMIT #{limit}")
    @InterceptorIgnore(tenantLine = "true")
    List<KnowledgeCandidateDO> listByStatus(@Param("status") String status, @Param("limit") int limit);
}
