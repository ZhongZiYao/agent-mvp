package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.AfterSaleRequestDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 售后申请 Mapper —— 对应 {@code cs_after_sale_request}。
 *
 * <p>退货与换货共用一张表，用 {@code kind} 区分 ⇒ 这里不需要两个 Mapper。</p>
 */
@Mapper
public interface AfterSaleRequestMapper extends BaseMapper<AfterSaleRequestDO> {
}
