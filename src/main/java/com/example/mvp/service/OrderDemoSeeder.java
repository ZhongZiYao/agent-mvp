package com.example.mvp.service;

import com.example.mvp.dao.entity.OrderPO;
import com.example.mvp.dao.mapper.OrderMapper;
import com.example.mvp.security.CurrentUserContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * 演示订单播种器 —— <b>注册时给该用户造几条「他自己的」订单</b>。
 *
 * <h3>★ 站 11：为什么需要它</h3>
 * <p>订单工具现在按 {@code (order_no, user_id)} 一起过滤（用户级数据范围）。
 * 于是 {@code postgres/init/01-schema.sql} 里那 5 条种子订单（{@code user_id = 'demo'}）
 * <b>对任何真实用户都是不可见的</b> —— 这正是隔离生效的证据，
 * 但也意味着「注册完没单可查」，没法验证「只能查自己的」这条链路。</p>
 *
 * <p>所以注册时给新用户播种一批<b>属于他自己</b>的演示订单：
 * 商品与状态沿用 init 脚本那 5 条，订单号按 {@code 用户标识尾段 + 序号} 生成以保证全局唯一。</p>
 *
 * <p><b>⚠️ 这是 demo 行为，不是生产逻辑</b> —— 生产里订单来自业务系统。
 * 它存在的唯一目的是让「用户级隔离」能被真机验证：
 * alice 能查到自己的单、查不到 bob 的单、也查不到 init 脚本里那批 demo 单。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class OrderDemoSeeder {

    private static final Logger log = LoggerFactory.getLogger(OrderDemoSeeder.class);

    /** 收货电话用测试号 —— 出站脱敏中间件会把它变成 138****8000（真机验证时能看见脱敏生效）。 */
    private static final String DEMO_PHONE = "13800138000";

    private final OrderMapper orderMapper;

    public OrderDemoSeeder(OrderMapper orderMapper) {
        this.orderMapper = orderMapper;
    }

    /**
     * 给指定用户播种演示订单。
     *
     * <p><b>失败不影响注册</b>：注册已经成功，播种失败只记 WARN ——
     * 不能因为「造演示数据失败」把用户的账号搞没了。</p>
     *
     * @param userId 用户标识
     */
    public void seedFor(String userId) {
        if (userId == null || userId.isBlank() || orderMapper == null) {
            return;
        }
        try {
            // ★ 阶段 C6：这段操作明确属于该用户 ⇒ 以它的身份执行
            //   （注册请求此刻还没有身份上下文，DAO 层补 where user_id 时会 fail-closed）
            CurrentUserContext.callWith(userId, () -> {
                String prefix = "SO" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
                String tail = userId.length() > 6
                        ? userId.substring(userId.length() - 6).toUpperCase(Locale.ROOT)
                        : "000000";

                List<OrderPO> templates = templates();
                int seq = 1;
                for (OrderPO order : templates) {
                    order.setUserId(userId);
                    order.setOrderNo(prefix + tail + String.format("%02d", seq++));
                    orderMapper.insert(order);
                }
                log.info("[demo] 已为 userId={} 播种 {} 条演示订单", userId, templates.size());
                return null;
            });
        } catch (RuntimeException e) {
            log.warn("[demo] 播种演示订单失败 userId={}: {}", userId, e.getMessage());
        }
    }

    /** 演示订单模板 —— 与 init 脚本那 5 条同构（商品/状态/金额一致），归属换成当前用户。 */
    private static List<OrderPO> templates() {
        return List.of(
                order("机械键盘", "SHIPPED", new BigDecimal("128.00"), "SF1234567890"),
                order("无线鼠标", "PAID", new BigDecimal("89.50"), null),
                order("显示器支架", "COMPLETED", new BigDecimal("299.00"), "SF9876543210"),
                order("Type-C 数据线", "REFUNDED", new BigDecimal("59.90"), null),
                order("鼠标垫", "PENDING_PAYMENT", new BigDecimal("45.00"), null));
    }

    private static OrderPO order(String itemName, String status, BigDecimal amount, String shippingNo) {
        OrderPO po = new OrderPO();
        po.setItemName(itemName);
        po.setStatus(status);
        po.setAmount(amount);
        po.setShippingNo(shippingNo);
        po.setReceiverPhone(DEMO_PHONE);
        po.setReceiverName("张三");
        return po;
    }
}
