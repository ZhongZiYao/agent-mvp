package com.example.mvp.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.common.ErrorCode;
import com.example.mvp.dao.entity.InvoiceRequestDO;
import com.example.mvp.dao.mapper.InvoiceRequestMapper;
import com.example.mvp.exception.ClientException;
import com.example.mvp.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 发票申请登记（对齐 customer_work 的 {@code AfterSalesTools#requestInvoice}）。
 *
 * <p><b>只登记，不开票</b>：写一行 {@code cs_invoice_request}
 * （status=PENDING_REVIEW、approver 为空）就结束 ——
 * <b>不开票、不重开、不发送</b>。
 * 「受理申请」与「发票已开具」是两件事，工具描述里必须这么写。</p>
 *
 * <p><b>⚠️ 闸门在代码里</b>：订单归属（不属于当前用户 ⇒ 拒绝）+ 同订单待开具去重。
 * 去重口径与表的<b>部分唯一索引</b>一致
 * （{@code (order_no, user_id) WHERE status = 'PENDING_REVIEW'}）——
 * 已开完票的订单可以再申请，但同时只能有一条「待开具」。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class InvoiceService {

    /** 状态：待开具（本服务唯一写入的状态）。 */
    public static final String STATUS_PENDING_REVIEW = "PENDING_REVIEW";

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /** 窄接口 —— 生产走 MyBatis，单测注入假实现。 */
    interface InvoiceQuery {

        /** 该订单该用户待开具的申请（去重用）。 */
        Optional<InvoiceRequestDO> findPending(String orderNo, String userId);

        /** 写入一条申请。 */
        void insert(InvoiceRequestDO row);
    }

    private final OrderService orderService;
    private final InvoiceQuery query;

    @Autowired
    public InvoiceService(OrderService orderService, InvoiceRequestMapper mapper) {
        this(orderService, new InvoiceQuery() {
            @Override
            public Optional<InvoiceRequestDO> findPending(String orderNo, String userId) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "发票服务不可用（数据库未配置）");
                }
                return Optional.ofNullable(mapper.selectOne(new LambdaQueryWrapper<InvoiceRequestDO>()
                        .eq(InvoiceRequestDO::getOrderNo, orderNo)
                        .eq(InvoiceRequestDO::getUserId, userId)
                        .eq(InvoiceRequestDO::getStatus, STATUS_PENDING_REVIEW)
                        .last("LIMIT 1")));
            }

            @Override
            public void insert(InvoiceRequestDO row) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "发票服务不可用（数据库未配置）");
                }
                mapper.insert(row);
            }
        });
    }

    /** 单测用：直接给一个查询实现。 */
    InvoiceService(OrderService orderService, InvoiceQuery query) {
        this.orderService = orderService;
        this.query = query;
    }

    /** 申请单号：IV + 时间戳 + 3 位随机（与退款单号/工单号同一形状）。 */
    static String nextInvoiceNo() {
        int salt = ThreadLocalRandom.current().nextInt(100, 1000);
        return "IV" + LocalDateTime.now().format(NO_FMT) + salt;
    }

    /**
     * 登记一条待开具的发票申请。
     *
     * @param orderNo     订单号
     * @param userId      当前用户（数据范围，<b>必填</b>）
     * @param invoiceTitle 发票抬头（个人姓名或公司名称）
     * @param taxNo       纳税人识别号（个人开票可空）
     * @return 登记好的申请单
     */
    public InvoiceRequestDO request(String orderNo, String userId, String invoiceTitle, String taxNo) {
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "无法确认当前用户身份，不能登记发票申请");
        }
        if (orderNo == null || orderNo.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "订单号为空，无法登记发票申请");
        }
        String safeOrderNo = orderNo.trim();

        // ① 订单归属：查不到 = 不存在或不是你的（同一句话，不泄露存在性）
        //    ⚠️ 订单只用于归属校验 —— 开票申请不改变订单状态。
        orderService.queryByOrderNo(safeOrderNo, userId);

        // ② 去重：同订单已有待开具的申请 ⇒ 拒绝（与部分唯一索引同口径）
        Optional<InvoiceRequestDO> existing = query.findPending(safeOrderNo, userId);
        if (existing.isPresent()) {
            throw new ClientException(ErrorCode.DUPLICATE_REQUEST,
                    "该订单已有待开具的发票申请（申请单号 " + existing.get().getInvoiceNo() + "），不能重复登记");
        }

        InvoiceRequestDO row = new InvoiceRequestDO();
        row.setInvoiceNo(nextInvoiceNo());
        row.setOrderNo(safeOrderNo);
        row.setUserId(userId);
        row.setInvoiceTitle(invoiceTitle == null ? "" : invoiceTitle.trim());
        row.setTaxNo(taxNo == null || taxNo.isBlank() ? null : taxNo.trim());
        row.setStatus(STATUS_PENDING_REVIEW);
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        query.insert(row);
        return row;
    }

    /**
     * 面向用户的状态文案 —— <b>受理 ≠ 已开具</b>。
     */
    public String describeStatus(InvoiceRequestDO row) {
        if (row == null) {
            return "状态未知";
        }
        String status = row.getStatus();
        if (status == null) {
            return "状态未知";
        }
        return switch (status) {
            case STATUS_PENDING_REVIEW -> "待开具（受理不代表发票已开具、重开或发送）";
            case "ISSUED" -> "已开具";
            case "REJECTED" -> "申请未通过";
            default -> "状态未知（" + status + "）";
        };
    }
}
