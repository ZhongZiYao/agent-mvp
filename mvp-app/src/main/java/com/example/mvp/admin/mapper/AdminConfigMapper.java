package com.example.mvp.admin.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/**
 * ★ 站 108：<b>示例问题</b>与<b>查询词映射</b>的数据访问（★ 全局配置 ⇒ 绕过用户范围过滤）。
 */
@Mapper
public interface AdminConfigMapper {

    /** 全部示例问题。 */
    @Select("select * from cs_sample_question order by category, question")
    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> listSampleQuestions();

    /** 覆盖写入示例问题（upsert）。 */
    @Update("insert into cs_sample_question (question, category, enabled, updated_by, update_time) "
            + "values (#{row.question}, #{row.category}, #{row.enabled}, #{row.updatedBy}, now()) "
            + "on conflict (question) do update set category = excluded.category, "
            + "enabled = excluded.enabled, updated_by = excluded.updated_by, update_time = now()")
    @InterceptorIgnore(tenantLine = "true")
    int upsertSampleQuestion(@Param("row") Map<String, Object> row);

    /** 删示例问题。 */
    @Update("delete from cs_sample_question where question = #{question}")
    @InterceptorIgnore(tenantLine = "true")
    int deleteSampleQuestion(@Param("question") String question);

    /** 全部查询词映射（★ 按优先级、再按 id 排序 ⇒ 命中顺序稳定）。 */
    @Select("select * from cs_query_term_mapping order by priority, id")
    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> listQueryMappings();

    /** 新增查询词映射。 */
    @Update("insert into cs_query_term_mapping "
            + "(source_term, target_term, match_type, priority, enabled, remark, updated_by, update_time) "
            + "values (#{row.sourceTerm}, #{row.targetTerm}, #{row.matchType}, #{row.priority}, "
            + "#{row.enabled}, #{row.remark}, #{row.updatedBy}, now())")
    @InterceptorIgnore(tenantLine = "true")
    int insertQueryMapping(@Param("row") Map<String, Object> row);

    /** 更新查询词映射（★ 按 id）。 */
    @Update("update cs_query_term_mapping set source_term = #{row.sourceTerm}, "
            + "target_term = #{row.targetTerm}, match_type = #{row.matchType}, "
            + "priority = #{row.priority}, enabled = #{row.enabled}, remark = #{row.remark}, "
            + "updated_by = #{row.updatedBy}, update_time = now() where id = #{row.id}")
    @InterceptorIgnore(tenantLine = "true")
    int updateQueryMapping(@Param("row") Map<String, Object> row);

    /** 删查询词映射。 */
    @Update("delete from cs_query_term_mapping where id = #{id}")
    @InterceptorIgnore(tenantLine = "true")
    int deleteQueryMapping(@Param("id") Long id);
}
