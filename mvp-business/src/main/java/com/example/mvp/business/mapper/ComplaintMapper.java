package com.example.mvp.business.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.business.entity.ComplaintDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 投诉工单 Mapper —— 对应 {@code cs_complaint}。
 */
@Mapper
public interface ComplaintMapper extends BaseMapper<ComplaintDO> {
}
