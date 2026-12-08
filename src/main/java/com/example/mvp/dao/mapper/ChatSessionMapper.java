package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.ChatSessionDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 会话 Mapper —— MyBatis-Plus 的 {@link BaseMapper} 已给全常用 CRUD。
 *
 * <p><b>⚠️ 注入前提</b>：{@code @MapperScan("com.example.mvp.dao.mapper")} 要扫到本包
 * （见 {@code MvpApplication}）。</p>
 */
@Mapper
public interface ChatSessionMapper extends BaseMapper<ChatSessionDO> {
}
