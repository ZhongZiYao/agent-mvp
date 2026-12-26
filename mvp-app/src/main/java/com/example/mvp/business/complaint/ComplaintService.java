package com.example.mvp.business.complaint;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.business.entity.ComplaintDO;
import com.example.mvp.business.mapper.ComplaintMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 投诉工单（对齐生产级客服系统的 {@code ComplaintTools#fileComplaint/queryComplaint}）。
 *
 * <p><b>只建单，不解决</b>：写一行 {@code cs_complaint}（status=PENDING、handler 为空）。
 * 工单存在 <b>≠</b> 有人接手 <b>≠</b> 问题解决 —— 更不能承诺处理时限。</p>
 *
 * <p><b>⚠️ 数据范围</b>：查单必须带 {@code userId}；
 * 「工单不存在」与「存在但不是你的」返回<b>同一句</b>，不泄露工单是否存在
 * （与 {@code OrderService} / {@code RefundService} 同一口径）。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class ComplaintService {

    /** 状态：待处理（本服务唯一写入的状态）。 */
    public static final String STATUS_PENDING = "PENDING";

    /** 尚未结案的状态：用于「同一内容不重复建单」。 */
    private static final List<String> OPEN_STATUS = List.of(STATUS_PENDING, "PROCESSING");

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /** 窄接口 —— 生产走 MyBatis，单测注入假实现。 */
    public interface ComplaintQuery {

        /** 按工单号 + 用户标识查。 */
        Optional<ComplaintDO> findByNo(String complaintNo, String userId);

        /** 同一用户、同一类型、同一内容且尚未结案的工单（防重复建单）。 */
        Optional<ComplaintDO> findDuplicate(String userId, String complaintType, String content);

        /** 写入一条工单。 */
        void insert(ComplaintDO row);
    }

    private final ComplaintQuery query;

    @Autowired
    public ComplaintService(ComplaintMapper mapper) {
        this(new ComplaintQuery() {
            @Override
            public Optional<ComplaintDO> findByNo(String complaintNo, String userId) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "投诉服务不可用（数据库未配置）");
                }
                return Optional.ofNullable(mapper.selectOne(new LambdaQueryWrapper<ComplaintDO>()
                        .eq(ComplaintDO::getComplaintNo, complaintNo)
                        // ★ 数据范围：缺这一行就是水平越权
                        .eq(ComplaintDO::getUserId, userId)));
            }

            @Override
            public Optional<ComplaintDO> findDuplicate(String userId, String complaintType, String content) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "投诉服务不可用（数据库未配置）");
                }
                return Optional.ofNullable(mapper.selectOne(new LambdaQueryWrapper<ComplaintDO>()
                        .eq(ComplaintDO::getUserId, userId)
                        .eq(ComplaintDO::getComplaintType, complaintType)
                        .eq(ComplaintDO::getContent, content)
                        .in(ComplaintDO::getStatus, OPEN_STATUS)
                        .last("LIMIT 1")));
            }

            @Override
            public void insert(ComplaintDO row) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "投诉服务不可用（数据库未配置）");
                }
                mapper.insert(row);
            }
        });
    }

    /** 单测用：直接给一个查询实现。 */
    public ComplaintService(ComplaintQuery query) {
        this.query = query;
    }

    /** 工单号：CP + 时间戳 + 3 位随机（与退款单号/转人工单号同一形状）。 */
    static String nextComplaintNo() {
        int salt = ThreadLocalRandom.current().nextInt(100, 1000);
        return "CP" + LocalDateTime.now().format(NO_FMT) + salt;
    }

    /**
     * 为用户建一张投诉工单。
     *
     * @param userId        当前用户（<b>必填</b>：数据范围）
     * @param complaintType 投诉类型（服务 / 质量 / 物流 等）
     * @param content       投诉内容（用户原话）
     * @return 建好的工单（含工单号）
     */
    public ComplaintDO file(String userId, String complaintType, String content) {
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "无法确认当前用户身份，不能登记投诉工单");
        }
        if (complaintType == null || complaintType.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "投诉类型为空，无法登记投诉工单");
        }
        if (content == null || content.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "投诉内容为空，无法登记投诉工单");
        }
        String safeType = complaintType.trim();
        String safeContent = content.trim();

        // 防重复建单：同一内容已有未结工单时不再建（模型重试一次就会多出一张工单）
        Optional<ComplaintDO> duplicate = query.findDuplicate(userId, safeType, safeContent);
        if (duplicate.isPresent()) {
            throw new ClientException(ErrorCode.DUPLICATE_REQUEST,
                    "同样的投诉已有工单（工单号 " + duplicate.get().getComplaintNo()
                            + "，状态 " + duplicate.get().getStatus() + "），未重复建单");
        }

        ComplaintDO row = new ComplaintDO();
        row.setComplaintNo(nextComplaintNo());
        row.setUserId(userId);
        row.setComplaintType(safeType);
        row.setContent(safeContent);
        row.setStatus(STATUS_PENDING);
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        query.insert(row);
        return row;
    }

    /**
     * 按工单号查（<b>只读</b>）。
     *
     * @throws ClientException 工单号为空、或查不到（含「存在但不属于该用户」）
     */
    public ComplaintDO queryByNo(String complaintNo, String userId) {
        if (complaintNo == null || complaintNo.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "投诉工单号为空，无法查询");
        }
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "投诉查询缺少用户标识（身份上下文未建立）");
        }
        return query.findByNo(complaintNo.trim(), userId)
                // ⚠️ 「不存在」与「不是你的」返回同一句 —— 不泄露工单是否存在（与订单同口径）
                .orElseThrow(() -> new ClientException(ErrorCode.INVALID_PARAM, "投诉工单不存在：" + complaintNo.trim()));
    }

    /**
     * 面向用户的状态文案 —— <b>处理中 ≠ 已解决</b>。
     */
    public String describeStatus(ComplaintDO row) {
        if (row == null) {
            return "状态未知";
        }
        String status = row.getStatus();
        if (status == null) {
            return "状态未知";
        }
        return switch (status) {
            case STATUS_PENDING -> "待处理（工单已登记，不代表已受理或已解决）";
            case "PROCESSING" -> "处理中（不代表已解决）";
            case "RESOLVED" -> "已解决";
            case "CLOSED" -> "已关闭";
            default -> "状态未知（" + status + "）";
        };
    }
}
