package com.example.mvp.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.agent.entity.HandoffDO;
import org.apache.ibatis.annotations.Mapper;

/** 转人工工单（站 50）。 */
@Mapper
public interface HandoffMapper extends BaseMapper<HandoffDO> {
}
