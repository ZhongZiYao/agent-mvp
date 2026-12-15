package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.CouponDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 优惠券（券模板）Mapper —— 对应 {@code cs_coupon}。
 *
 * <p><b>⚠️ 注入前提</b>：{@code @MapperScan("com.example.mvp.dao.mapper")}。</p>
 */
@Mapper
public interface CouponMapper extends BaseMapper<CouponDO> {
}
