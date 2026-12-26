package com.example.mvp.agent.handoff;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.agent.entity.HandoffDO;
import com.example.mvp.agent.mapper.HandoffMapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.core.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 转人工工单（站 50）。
 *
 * <p>口径：{@code create} 只表示【已转出、等待坐席】，
 * <b>不代表坐席已接入，也不代表问题已解决</b> ——
 * 工具描述里必须这么写，否则模型会向用户承诺「马上有人处理」。</p>
 *
 * <p>数据范围：所有查询都带 {@code userId}，
 * 与 {@code OrderService} / {@code RefundService} 同一口径（站 11：没有这一行就是水平越权）。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class HandoffService {

    /** 窄接口：单测注入假实现，生产走 MyBatis。 */
    interface HandoffQuery {
        Optional<HandoffDO> findByNo(String handoffNo, String userId);

        List<HandoffDO> listBySession(String sessionId, String userId);

        void insert(HandoffDO row);
    }

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final HandoffQuery query;

    @Autowired
    public HandoffService(HandoffMapper mapper) {
        this(new HandoffQuery() {
            @Override
            public Optional<HandoffDO> findByNo(String handoffNo, String userId) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "转人工服务不可用（数据库未配置）");
                }
                return Optional.ofNullable(mapper.selectOne(new LambdaQueryWrapper<HandoffDO>()
                        .eq(HandoffDO::getHandoffNo, handoffNo)
                        .eq(HandoffDO::getUserId, userId)));
            }

            @Override
            public List<HandoffDO> listBySession(String sessionId, String userId) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "转人工服务不可用（数据库未配置）");
                }
                return mapper.selectList(new LambdaQueryWrapper<HandoffDO>()
                        .eq(HandoffDO::getSessionId, sessionId)
                        .eq(HandoffDO::getUserId, userId)
                        .orderByDesc(HandoffDO::getCreateTime)
                        .last("LIMIT 20"));
            }

            @Override
            public void insert(HandoffDO row) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "转人工服务不可用（数据库未配置）");
                }
                mapper.insert(row);
            }
        });
    }

    /** 单测用：直接给一个查询实现。 */
    public HandoffService(HandoffQuery query) {
        this.query = query;
    }

    /** 登记一条转人工工单。 */
    public HandoffDO create(String sessionId, String userId, String reason, String detail) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "缺少会话号，无法登记转人工");
        }
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "无法确认当前用户身份，不能登记转人工");
        }
        HandoffDO row = new HandoffDO();
        row.setHandoffNo(nextNo());
        row.setSessionId(sessionId);
        row.setUserId(userId);
        row.setReason(reason == null || reason.isBlank() ? "UNRESOLVED" : reason);
        row.setDetail(detail);
        row.setStatus("PENDING");
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        query.insert(row);
        return row;
    }

    public Optional<HandoffDO> queryByNo(String handoffNo, String userId) {
        if (handoffNo == null || handoffNo.isBlank() || userId == null || userId.isBlank()) {
            return Optional.empty();
        }
        return query.findByNo(handoffNo.trim(), userId);
    }

    public List<HandoffDO> listBySession(String sessionId, String userId) {
        if (sessionId == null || sessionId.isBlank() || userId == null || userId.isBlank()) {
            return List.of();
        }
        return query.listBySession(sessionId.trim(), userId);
    }

    /** 工单号：HO + 时间戳 + 3 位随机（与 {@code ToolParamValidator} 的编号形状一致）。 */
    static String nextNo() {
        int salt = ThreadLocalRandom.current().nextInt(100, 1000);
        return "HO" + LocalDateTime.now().format(NO_FMT) + salt;
    }

    /** 面向用户的状态文案：明确「已转出」不等于「已解决」。 */
    public String describe(HandoffDO handoff) {
        if (handoff == null) {
            return "未找到转人工工单。";
        }
        return "转人工工单 " + handoff.getHandoffNo() + "，状态 " + handoff.getStatus()
                + "（已转出等待坐席接入；受理不代表坐席已在线）";
    }
}
