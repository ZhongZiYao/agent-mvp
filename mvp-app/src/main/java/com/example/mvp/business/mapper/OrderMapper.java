package com.example.mvp.business.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.business.entity.OrderPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 订单 Mapper —— MyBatis-Plus 的 {@code BaseMapper} 已给全常用 CRUD。
 *
 * <p><b>为什么不用自己写 XML</b>：MyBatis-Plus 的 {@code BaseMapper} 覆盖了
 * 增删改查、条件构造、分页等 99% 的场景。
 * <b>只有复杂查询才值得写 XML</b> —— 那时候再写，别一开始就上。</p>
 *
 * <p><b>⚠️ 这条接口的注入前提</b>：{@code @MapperScan} 要扫到本包。
 * 本项目在 {@code MvpApplication} 上用
 * {@code @MapperScan("com.example.mvp.dao.mapper")} 声明 ——
 * <b>漏了它，Mapper 不会被注册，注入时报 "No qualifying bean of type ...Mapper"</b>。</p>
 */
@Mapper
public interface OrderMapper extends BaseMapper<OrderPO> {
}
