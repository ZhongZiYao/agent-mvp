package com.example.mvp.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.agent.entity.SlotFillingProgressDO;
import org.apache.ibatis.annotations.Mapper;

/** 槽位收集进度（站 50）。 */
@Mapper
public interface SlotFillingProgressMapper extends BaseMapper<SlotFillingProgressDO> {
}
