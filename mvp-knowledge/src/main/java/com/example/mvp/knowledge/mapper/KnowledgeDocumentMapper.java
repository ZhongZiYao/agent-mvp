package com.example.mvp.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.knowledge.entity.KnowledgeDocumentDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/** ★ 站 28：知识文档（上传侧管理记录）的 Mapper。 */
@Mapper
public interface KnowledgeDocumentMapper extends BaseMapper<KnowledgeDocumentDO> {

    /**
     * ★ 站 102：文档级启停。
     *
     * <p>★ 返回受影响行数：0 ⇒ 文档不存在（调用方要报错，不是静默成功）。</p>
     */
    @Update("update cs_knowledge_document set enabled = #{enabled}, update_time = now() "
            + "where doc_id = #{docId}")
    int updateEnabled(@Param("docId") String docId, @Param("enabled") int enabled);

    /**
     * ★ 站 102：<b>跨文档搜索</b>（顶栏全局搜索用）。
     *
     * <p>★ 按文档名模糊匹配；★ 只返回启用中的文档（停用的不该被搜出来）。</p>
     */
    @Select("<script>"
            + "select doc_id, doc_name, mime_type, status, chunk_count, enabled, update_time "
            + "from cs_knowledge_document where enabled = 1 "
            + "<if test='keyword != null and keyword.length() > 0'>"
            + "and (doc_name ilike '%' || #{keyword} || '%' or doc_id ilike '%' || #{keyword} || '%')"
            + "</if>"
            + "order by update_time desc limit #{limit}"
            + "</script>")
    List<Map<String, Object>> adminSearch(@Param("keyword") String keyword, @Param("limit") int limit);

}
