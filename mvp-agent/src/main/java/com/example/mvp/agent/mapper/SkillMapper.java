package com.example.mvp.agent.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.agent.entity.SkillDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * ★ 站 114（批次 C）：技能（Skill）的数据访问。
 *
 * <p>★ 与其它配置表同款：表里<b>没有 user_id</b> ⇒ 写操作必须手写 SQL + {@code @InterceptorIgnore}。</p>
 */
@Mapper
public interface SkillMapper extends BaseMapper<SkillDO> {

    /** 全部技能（★ 启用优先、再按排序）。 */
    @Select("select skill_code, name, description, content, cast(tool_ids as text) as tool_ids, "
            + "sort_order, enabled, updated_by, update_time from cs_skill "
            + "order by enabled desc, sort_order asc, skill_code asc")
    @InterceptorIgnore(tenantLine = "true")
    List<SkillDO> listAll();

    /** 启用的技能（★ 运行期只读这个：清单每轮给模型）。 */
    @Select("select skill_code, name, description, content, cast(tool_ids as text) as tool_ids, "
            + "sort_order, enabled, updated_by, update_time from cs_skill "
            + "where enabled = 1 order by sort_order asc, skill_code asc")
    @InterceptorIgnore(tenantLine = "true")
    List<SkillDO> listEnabled();

    /** 按标识取一个。 */
    @Select("select skill_code, name, description, content, cast(tool_ids as text) as tool_ids, "
            + "sort_order, enabled, updated_by, update_time from cs_skill where skill_code = #{code}")
    @InterceptorIgnore(tenantLine = "true")
    SkillDO findByCode(@Param("code") String code);

    /** 新增一行。 */
    @Insert("insert into cs_skill (skill_code, name, description, content, tool_ids, sort_order, "
            + "enabled, updated_by, update_time) values (#{row.skillCode}, #{row.name}, "
            + "#{row.description}, #{row.content}, cast(#{row.toolIds} as jsonb), #{row.sortOrder}, "
            + "#{row.enabled}, #{row.updatedBy}, now())")
    @InterceptorIgnore(tenantLine = "true")
    int insertSkill(@Param("row") SkillDO row);

    /** 改一行（★ 标识不可改 ⇒ 不在更新列里）。 */
    @Update("update cs_skill set name = #{row.name}, description = #{row.description}, "
            + "content = #{row.content}, tool_ids = cast(#{row.toolIds} as jsonb), "
            + "sort_order = #{row.sortOrder}, enabled = #{row.enabled}, updated_by = #{row.updatedBy}, "
            + "update_time = now() where skill_code = #{row.skillCode}")
    @InterceptorIgnore(tenantLine = "true")
    int updateSkill(@Param("row") SkillDO row);

    /** 删一行。 */
    @Delete("delete from cs_skill where skill_code = #{code}")
    @InterceptorIgnore(tenantLine = "true")
    int deleteSkill(@Param("code") String code);
}
