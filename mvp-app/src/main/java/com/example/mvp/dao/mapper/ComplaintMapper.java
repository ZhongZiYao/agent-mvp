package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.ComplaintDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 投诉工单 Mapper —— 对应 {@code cs_complaint}。
 */
@Mapper
public interface ComplaintMapper extends BaseMapper<ComplaintDO> {
}
