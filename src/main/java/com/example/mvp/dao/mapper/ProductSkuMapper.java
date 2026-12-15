package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.ProductSkuDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 商品规格（SKU）Mapper —— 对应 {@code cs_product_sku}。
 *
 * <p><b>⚠️ 注入前提</b>：{@code @MapperScan("com.example.mvp.dao.mapper")}。</p>
 */
@Mapper
public interface ProductSkuMapper extends BaseMapper<ProductSkuDO> {
}
