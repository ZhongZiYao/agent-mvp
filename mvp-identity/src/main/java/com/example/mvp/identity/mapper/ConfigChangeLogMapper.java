package com.example.mvp.identity.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.identity.audit.ConfigChangeLogDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * ★ 站 97：<b>配置变更审计</b>的数据访问。
 *
 * <h3>★ 为什么这个类必须在 {@code com.example.mvp.dao.mapper} 包里</h3>
 * <p>★ 本项目的 {@code @MapperScan("com.example.mvp.dao.mapper")} <b>只扫这一个包</b>
 * ⇒ Mapper 放在别处 ⇒ <b>Bean 根本不会被注册</b>
 * ⇒ 现象是「启动直接失败：required a bean of type 'XxxMapper' that could not be found」
 * ⇒ ★ 第一次写这个站时就踩了（把 Mapper 放在 {@code audit} 包里）。</p>
 *
 * <h3>★ 为什么 INSERT 与 SELECT 都要 {@code @InterceptorIgnore}</h3>
 * <p><b>INSERT</b>：本表<b>显式写</b> {@code user_id}（操作人就是审计的事实本身），
 * 而 tenant line 会自动再补一列 ⇒ PG 报「column "user_id" does not exist / 被指定多次」
 * （★ 站 28 踩过的同款）。</p>
 * <p><b>SELECT</b>：管理台要看到<b>全量</b>变更（谁改了什么）⇒ 绕过用户范围过滤，
 * 由控制器上的 {@code @RequireAdmin} 挡住 ⇒ <b>只有管理员能看全部</b>。</p>
 */
@Mapper
public interface ConfigChangeLogMapper extends BaseMapper<ConfigChangeLogDO> {

    /**
     * 显式 INSERT（理由见类注释）。
     *
     * <p>★ 站 100：三个快照列是 {@code JSONB} ⇒ 写入必须<b>显式 cast</b>
     * （{@code cast(? as jsonb)}）；否则 PG 报
     * 「column is of type jsonb but expression is of type character varying」。</p>
     */
    @Insert("insert into cs_config_change_log (user_id, biz_type, operation, target_type, "
            + "target_id, summary, detail, trace_id, before_snapshot, after_snapshot, change_diff, create_time) "
            + "values (#{userId}, #{bizType}, #{operation}, #{targetType}, "
            + "#{targetId}, #{summary}, #{detail}, #{traceId}, "
            + "cast(#{beforeSnapshot} as jsonb), cast(#{afterSnapshot} as jsonb), "
            + "cast(#{changeDiff} as jsonb), now())")
    @InterceptorIgnore(tenantLine = "true")
    int insertChange(ConfigChangeLogDO row);

    /** 分页查询（可按类别 / 操作人过滤）。 */
    @Select("<script>"
            + "select id, user_id, biz_type, operation, target_type, target_id, summary, detail, "
            + "trace_id, cast(before_snapshot as text) as before_snapshot, "
            + "cast(after_snapshot as text) as after_snapshot, "
            + "cast(change_diff as text) as change_diff, create_time "
            + "from cs_config_change_log "
            + "where 1 = 1 "
            + "<if test='bizType != null and bizType != \"\"'>and biz_type = #{bizType}</if>"
            + "<if test='userId != null and userId != \"\"'>and user_id = #{userId}</if>"
            + "order by create_time desc, id desc "
            + "limit #{limit} offset #{offset}"
            + "</script>")
    @InterceptorIgnore(tenantLine = "true")
    List<ConfigChangeLogDO> page(@Param("limit") int limit,
                                 @Param("offset") int offset,
                                 @Param("bizType") String bizType,
                                 @Param("userId") String userId);

    /** 总条数（与 {@link #page} 同口径）。 */
    @Select("<script>"
            + "select count(*) from cs_config_change_log "
            + "where 1 = 1 "
            + "<if test='bizType != null and bizType != \"\"'>and biz_type = #{bizType}</if>"
            + "<if test='userId != null and userId != \"\"'>and user_id = #{userId}</if>"
            + "</script>")
    @InterceptorIgnore(tenantLine = "true")
    long count(@Param("bizType") String bizType, @Param("userId") String userId);
}
