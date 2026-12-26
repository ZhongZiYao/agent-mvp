package com.example.mvp.business.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.business.entity.MemberDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 会员档案 Mapper（对应 {@code cs_member}）。
 *
 * <p><b>⚠️ 注入前提</b>：{@code MvpApplication} 上有
 * {@code @MapperScan("com.example.mvp.dao.mapper")} —— 本包必须被扫到，
 * 否则报「No qualifying bean of type MemberMapper」。</p>
 *
 * <p><b>查法</b>：按 {@code user_id} 查单条 ——
 * {@code selectOne(new LambdaQueryWrapper<MemberDO>().eq(MemberDO::getUserId, userId))}。</p>
 */
@Mapper
public interface MemberMapper extends BaseMapper<MemberDO> {
}
