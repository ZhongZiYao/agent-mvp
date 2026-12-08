package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.AuditLogDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * ★ 站 14：审计日志 Mapper —— {@code cs_audit_log}。
 *
 * <p>写入时 {@code user_id} 由 DAO 层的用户范围拦截器自动补（见 {@code AuditLogDO} 的说明）。</p>
 */
@Mapper
public interface AuditLogMapper extends BaseMapper<AuditLogDO> {
}
