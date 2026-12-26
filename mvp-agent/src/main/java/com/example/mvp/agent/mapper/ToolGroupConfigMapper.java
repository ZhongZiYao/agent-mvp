package com.example.mvp.agent.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.agent.skill.ToolGroupConfigDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * ★ 站 113（批次 C）：技能（工具组）配置的数据访问。
 *
 * <p>★ 与 {@code AgentMapper} 同款：表里<b>没有 user_id</b> ⇒
 * 写操作必须手写 SQL + {@code @InterceptorIgnore}，
 * 否则租户拦截器会给 INSERT 补 user_id 列 / 给 UPDATE 加 user_id 条件。</p>
 */
@Mapper
public interface ToolGroupConfigMapper extends BaseMapper<ToolGroupConfigDO> {

    /** 全部配置（★ 按组名排序 ⇒ 页面顺序稳定）。 */
    @Select("select group_name, label, enabled, default_active, "
            + "cast(bound_intents as text) as bound_intents, cast(tools as text) as tools, "
            + "updated_by, update_time from cs_tool_group_config order by group_name")
    @InterceptorIgnore(tenantLine = "true")
    List<ToolGroupConfigDO> listAll();

    /** 按组名取一行。 */
    @Select("select group_name, label, enabled, default_active, "
            + "cast(bound_intents as text) as bound_intents, cast(tools as text) as tools, "
            + "updated_by, update_time from cs_tool_group_config where group_name = #{group}")
    @InterceptorIgnore(tenantLine = "true")
    ToolGroupConfigDO findByGroup(@Param("group") String group);

    /** 改配置（★ 启停 / 默认激活 / 绑定意图 / 工具清单）。 */
    @Update("update cs_tool_group_config set label = #{row.label}, enabled = #{row.enabled}, "
            + "default_active = #{row.defaultActive}, bound_intents = cast(#{row.boundIntents} as jsonb), "
            + "tools = cast(#{row.tools} as jsonb), updated_by = #{row.updatedBy}, update_time = now() "
            + "where group_name = #{row.groupName}")
    @InterceptorIgnore(tenantLine = "true")
    int updateConfig(@Param("row") ToolGroupConfigDO row);

    /** 新增一行（★ 迁移没种到的组也能补上）。 */
    @org.apache.ibatis.annotations.Insert("insert into cs_tool_group_config "
            + "(group_name, label, enabled, default_active, bound_intents, tools, updated_by, update_time) "
            + "values (#{row.groupName}, #{row.label}, #{row.enabled}, #{row.defaultActive}, "
            + "cast(#{row.boundIntents} as jsonb), cast(#{row.tools} as jsonb), #{row.updatedBy}, now()) "
            + "on conflict (group_name) do update set label = excluded.label, enabled = excluded.enabled, "
            + "default_active = excluded.default_active, bound_intents = excluded.bound_intents, "
            + "tools = excluded.tools, updated_by = excluded.updated_by, update_time = now()")
    @InterceptorIgnore(tenantLine = "true")
    int upsertConfig(@Param("row") ToolGroupConfigDO row);
}
