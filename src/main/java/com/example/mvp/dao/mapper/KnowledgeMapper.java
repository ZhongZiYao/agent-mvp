package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.KnowledgePO;
import org.apache.ibatis.annotations.Mapper;

/**
 * ★ 站 14：知识库 Mapper（政策直查用，关键词/分类匹配，不是向量检索）。
 *
 * <p>{@code cs_knowledge} 在 {@code UserScopeLineHandler} 的白名单里 ——
 * 售后政策对所有用户一致、也没有 user_id 列，不该被用户范围过滤。</p>
 */
@Mapper
public interface KnowledgeMapper extends BaseMapper<KnowledgePO> {
}
