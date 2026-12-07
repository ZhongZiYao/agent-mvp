package com.example.mvp.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.dao.entity.UserAccountPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户账户 Mapper。
 *
 * <p>{@code BaseMapper} 已覆盖增删改查；按用户名查用
 * {@code selectOne(new LambdaQueryWrapper<UserAccountPO>().eq(UserAccountPO::getUsername, name))}。</p>
 */
@Mapper
public interface UserAccountMapper extends BaseMapper<UserAccountPO> {
}
