package com.example.mvp.business.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.business.entity.ProductDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 商品 Mapper —— MyBatis-Plus 的 {@code BaseMapper} 已给全常用 CRUD。
 *
 * <p><b>⚠️ 注入前提</b>：{@code @MapperScan} 要扫到本包
 * （本项目在 {@code MvpApplication} 上声明
 * {@code @MapperScan("com.example.mvp.dao.mapper")}）——
 * 漏了它，Mapper 不会注册，注入时报 "No qualifying bean of type ...Mapper"。</p>
 *
 * <p><b>为什么复杂查询也不写 XML</b>：本域的查询都是「按几个字段过滤 + 取前 N 条」，
 * 用 {@code LambdaQueryWrapper} 就够；真出现多表关联排序时再上 XML。</p>
 */
@Mapper
public interface ProductMapper extends BaseMapper<ProductDO> {
}
