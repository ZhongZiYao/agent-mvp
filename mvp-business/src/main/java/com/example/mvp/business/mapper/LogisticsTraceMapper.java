package com.example.mvp.business.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.business.entity.LogisticsTracePO;
import org.apache.ibatis.annotations.Mapper;

/**
 * ★ 站 14：物流轨迹 Mapper。
 *
 * <p>与 {@code OrderMapper} 同构 —— {@code BaseMapper} 覆盖了 99% 的场景，
 * 只有复杂查询才值得写 XML。轨迹按 {@code (order_no, seq)} 取，
 * 由 {@code idx_trace_order} 索引支撑。</p>
 */
@Mapper
public interface LogisticsTraceMapper extends BaseMapper<LogisticsTracePO> {
}
