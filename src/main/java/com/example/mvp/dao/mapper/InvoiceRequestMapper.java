package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.InvoiceRequestDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 发票申请 Mapper —— 对应 {@code cs_invoice_request}。
 */
@Mapper
public interface InvoiceRequestMapper extends BaseMapper<InvoiceRequestDO> {
}
