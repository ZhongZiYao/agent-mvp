package com.example.mvp.agent.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.agent.entity.AgentDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * ★ 站 112（批次 B）：智能体的数据访问。
 *
 * <h3>★ 为什么不用 {@code BaseMapper} 的 insert/update/delete</h3>
 * <p>① <b>表名</b>：MyBatis-Plus 按类名推表名（{@code AgentDO} → {@code agent_d_o}）
 * ⇒ 除非实体上写 {@code @TableName("cs_agent")}，否则建表名对不上；</p>
 * <p>② <b>租户拦截器</b>：{@code BaseMapper#insert} 会自动补 {@code user_id} 列、
 * {@code updateById/deleteById} 会自动加 {@code AND user_id = ?}
 * ⇒ 而 {@code cs_agent} 是<b>全局配置表</b>，根本没有 {@code user_id} 这一列
 * ⇒ 【实测】报 {@code relation "agent_d_o" does not exist} / 列不存在。</p>
 * <p>⇒ 所以这里<b>全部用手写 SQL + @InterceptorIgnore</b>，行为完全可控。</p>
 */
@Mapper
public interface AgentMapper extends BaseMapper<AgentDO> {

    /** 全部智能体（★ 激活的排前面，其余按创建时间）。 */
    @Select("select * from cs_agent order by active desc, create_time asc")
    @InterceptorIgnore(tenantLine = "true")
    List<AgentDO> listAll();

    /** 按 id 取一个。 */
    @Select("select * from cs_agent where id = #{id}")
    @InterceptorIgnore(tenantLine = "true")
    AgentDO findById(@Param("id") String id);

    /** 当前激活的智能体（★ 没有就返回 null ⇒ 运行时用默认前缀）。 */
    @Select("select * from cs_agent where active = 1 order by update_time desc limit 1")
    @InterceptorIgnore(tenantLine = "true")
    AgentDO findActive();

    /** 按槽位前缀查（★ 前缀唯一 ⇒ 最多一行）。 */
    @Select("select * from cs_agent where prompt_prefix = #{prefix} limit 1")
    @InterceptorIgnore(tenantLine = "true")
    AgentDO findByPrefix(@Param("prefix") String prefix);

    /** 新增一行。 */
    @Insert("insert into cs_agent (id, name, description, prompt_prefix, active, created_by, "
            + "create_time, update_time) values (#{row.id}, #{row.name}, #{row.description}, "
            + "#{row.promptPrefix}, #{row.active}, #{row.createdBy}, now(), now())")
    @InterceptorIgnore(tenantLine = "true")
    int insertAgent(@Param("row") AgentDO row);

    /** 改名称与描述（★ 前缀不可改）。 */
    @Update("update cs_agent set name = #{row.name}, description = #{row.description}, "
            + "update_time = now() where id = #{row.id}")
    @InterceptorIgnore(tenantLine = "true")
    int updateAgent(@Param("row") AgentDO row);

    /** 删一行。 */
    @Delete("delete from cs_agent where id = #{id}")
    @InterceptorIgnore(tenantLine = "true")
    int deleteAgent(@Param("id") String id);

    /** ★ 激活新的之前，先把别的都置 0（同一时刻至多一个激活）。 */
    @Update("update cs_agent set active = 0, update_time = now() where active = 1 and id <> #{id}")
    @InterceptorIgnore(tenantLine = "true")
    int deactivateOthers(@Param("id") String id);

    /** 激活某一个。 */
    @Update("update cs_agent set active = 1, update_time = now() where id = #{id}")
    @InterceptorIgnore(tenantLine = "true")
    int activate(@Param("id") String id);
}
