package com.example.mvp.business.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.business.entity.UrgeRequestDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 催发货请求 Mapper（对应 {@code cs_urge_request}）。
 *
 * <p>本表目前只有「登记」与「按用户/订单查」两类操作，
 * {@code BaseMapper} 已覆盖；不需要另写 XML。</p>
 *
 * <p><b>⚠️ 注入前提</b>：同 {@link MemberMapper} —— 本包要被 {@code @MapperScan} 扫到。</p>
 */
@Mapper
public interface UrgeRequestMapper extends BaseMapper<UrgeRequestDO> {
}
