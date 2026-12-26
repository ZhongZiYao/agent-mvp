package com.example.mvp.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.knowledge.entity.KnowledgePO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * ★ 站 14：知识库 Mapper（政策直查用，关键词/分类匹配，不是向量检索）。
 *
 * <p>{@code cs_knowledge} 在 {@code UserScopeLineHandler} 的白名单里 ——
 * 售后政策对所有用户一致、也没有 user_id 列，不该被用户范围过滤。</p>
 */
@Mapper
public interface KnowledgeMapper extends BaseMapper<KnowledgePO> {

    /**
     * ★ 站 100：某个文档里<b>最大的块序号</b>（新增人工块时接在后面）。
     *
     * @return 没有块时返回 -1
     */
    @Select("select coalesce(max(chunk_index), -1) from cs_knowledge where doc_id = #{docId}")
    int selectMaxChunkIndex(@Param("docId") String docId);

    /**
     * ★ 站 100：某个文档里<b>启用的块</b>（重新索引时只把这批写进向量表）。
     *
     * <p>★ 为什么单独一条：<b>停用的块不能进召回</b>
     * ⇒ 向量表里不能有它的分块（向量表没有 enabled 列）
     * ⇒ 「只写启用的块 + 清掉没写的」这一套正好由
     * {@code KnowledgeIngestService#ingestDoc} 的 prune 语义保证。</p>
     */
    @Select("select * from cs_knowledge where doc_id = #{docId} and enabled = 1 order by chunk_index")
    java.util.List<KnowledgePO> selectEnabledBlocks(@Param("docId") String docId);

    /**
     * ★ 站 102：<b>按文档批量改块的启停</b>（文档级启停用）。
     *
     * <p>★ 文档级启停的落地方式就在这里：把该文档的块整体置为启用/停用
     * ⇒ 关键词路（过滤 enabled=1）立刻生效。</p>
     */
    @Update("update cs_knowledge set enabled = #{enabled}, update_time = now() where doc_id = #{docId}")
    int setEnabledForDoc(@Param("docId") String docId, @Param("enabled") int enabled);

    /**
     * ★ 站 102：<b>按块 id 批量改启停</b>。
     *
     * @return 受影响行数
     */
    @Update("<script>"
            + "update cs_knowledge set enabled = #{enabled}, update_time = now() "
            + "where id in "
            + "<foreach collection='chunkIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int setEnabledForChunks(@Param("chunkIds") java.util.List<Long> chunkIds,
                            @Param("enabled") int enabled);
}
