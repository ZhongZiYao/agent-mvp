package com.example.mvp.agent.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.agent.entity.IntentRuleDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * ★ 站 106：意图规则的数据访问（★ 全局配置 ⇒ 绕过用户范围过滤）。
 */
@Mapper
public interface IntentRuleMapper extends BaseMapper<IntentRuleDO> {

    /** 全部规则（★ 按意图名排序 ⇒ 页面顺序稳定）。 */
    @Select("select * from cs_intent_rule order by intent")
    @InterceptorIgnore(tenantLine = "true")
    List<IntentRuleDO> listAll();

    /** 覆盖写入（upsert）。 */
    @Update("insert into cs_intent_rule (intent, keywords, category, enabled, updated_by, update_time) "
            + "values (#{row.intent}, #{row.keywords}, #{row.category}, #{row.enabled}, #{row.updatedBy}, now()) "
            + "on conflict (intent) do update set keywords = excluded.keywords, "
            + "category = excluded.category, enabled = excluded.enabled, "
            + "updated_by = excluded.updated_by, update_time = now()")
    @InterceptorIgnore(tenantLine = "true")
    int upsert(@Param("row") IntentRuleDO row);
}
