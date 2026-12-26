package com.example.mvp.knowledge.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.knowledge.entity.ChunkLogDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * ★ 站 100：<b>块变更日志</b>的数据访问。
 *
 * <p>★ 为什么在 {@code com.example.mvp.dao.mapper} 包里：本项目的
 * {@code @MapperScan} <b>只扫这一个包</b> ⇒ 放别处 Bean 不会注册
 * ⇒ 现象是「启动直接失败」。</p>
 *
 * <p>★ INSERT 显式写 {@code operator} 并忽略 tenant line：操作人是日志的事实本身
 * ⇒ 不能让租户拦截器再补一列。</p>
 */
@Mapper
public interface ChunkLogMapper extends BaseMapper<ChunkLogDO> {

    /** 显式 INSERT（理由见类注释）。 */
    @Insert("insert into cs_knowledge_chunk_log (doc_id, chunk_id, chunk_index, operation, "
            + "operator, title, before_content, after_content, before_hash, after_hash, summary, create_time) "
            + "values (#{docId}, #{chunkId}, #{chunkIndex}, #{operation}, "
            + "#{operator}, #{title}, #{beforeContent}, #{afterContent}, "
            + "#{beforeHash}, #{afterHash}, #{summary}, now())")
    @InterceptorIgnore(tenantLine = "true")
    int insertLog(ChunkLogDO row);

    /** 某个文档的块变更日志（倒序）。 */
    @Select("select * from cs_knowledge_chunk_log where doc_id = #{docId} "
            + "order by create_time desc, id desc limit #{limit} offset #{offset}")
    @InterceptorIgnore(tenantLine = "true")
    List<ChunkLogDO> pageByDoc(@Param("docId") String docId,
                               @Param("limit") int limit,
                               @Param("offset") int offset);

    /** 某个文档的块变更日志总条数。 */
    @Select("select count(*) from cs_knowledge_chunk_log where doc_id = #{docId}")
    @InterceptorIgnore(tenantLine = "true")
    long countByDoc(@Param("docId") String docId);
}
