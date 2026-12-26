package com.example.mvp.business.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.business.entity.UserCouponDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户持有券 Mapper —— 对应 {@code cs_user_coupon}。
 *
 * <p><b>⚠️ 本表是用户级数据</b>：任何查询都必须带 {@code user_id} 过滤，
 * 这一条由 {@code ProductService} 收口（查询端口签名里就带 userId）。</p>
 *
 * <p><b>⚠️ 注入前提</b>：{@code @MapperScan("com.example.mvp.dao.mapper")}。</p>
 */
@Mapper
public interface UserCouponMapper extends BaseMapper<UserCouponDO> {
}
