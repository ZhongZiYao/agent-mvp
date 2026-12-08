package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.RefundPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * ★ 站 14：退款单 Mapper。
 *
 * <p><b>这张表的 mapper 迟到了一站</b>：表在站 10 就建好了，但此前没有任何代码用它。
 * 站 14 的「退款状态查询」工具接上它。</p>
 */
@Mapper
public interface RefundMapper extends BaseMapper<RefundPO> {
}
