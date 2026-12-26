package com.example.mvp.agent.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.agent.entity.PromptSlotDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * ★ 站 104：提示词槽位的数据访问。
 *
 * <p>★ SELECT 忽略用户范围过滤：提示词是<b>全局配置</b>，不属于任何用户
 * ⇒ 由管理端的 {@code @RequireAdmin} 守住。</p>
 */
@Mapper
public interface PromptSlotMapper extends BaseMapper<PromptSlotDO> {

    /** 全部槽位（★ 按键名排序 ⇒ 页面顺序稳定）。 */
    @Select("select * from cs_prompt_slot order by slot_key")
    @InterceptorIgnore(tenantLine = "true")
    List<PromptSlotDO> listAll();

    /**
     * ★ 覆盖写入（<b>upsert</b>）。
     *
     * <p>★ 不用 {@code BaseMapper#insertOrUpdate}：它的语义依赖主键注解，
     * 而这里的主键是业务键 {@code slot_key}（不是 {@code @TableId}）⇒ 行为不可靠
     * ⇒ 直接用 {@code ON CONFLICT} 明确表达「有就改、没有就插」。</p>
     */
    @Update("insert into cs_prompt_slot (slot_key, content, updated_by, update_time) "
            + "values (#{row.slotKey}, #{row.content}, #{row.updatedBy}, now()) "
            + "on conflict (slot_key) do update set content = excluded.content, "
            + "updated_by = excluded.updated_by, update_time = now()")
    @InterceptorIgnore(tenantLine = "true")
    int upsert(@Param("row") PromptSlotDO row);

    /** 某个槽位的覆盖值（★ 没有行 ⇒ 用内置值）。 */
    @Select("select * from cs_prompt_slot where slot_key = #{slotKey}")
    @InterceptorIgnore(tenantLine = "true")
    PromptSlotDO findByKey(@Param("slotKey") String slotKey);
}
