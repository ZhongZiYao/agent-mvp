package com.example.mvp.business.order;

import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 11：订单查询的<b>用户级数据范围</b>。
 *
 * <p>改造前 {@code queryByOrderNo} 只按订单号查 —— 任何登录用户报出别人的订单号
 * 都能查到别人的订单。本类钉住「查询必须带 userId」这件事。</p>
 *
 * <p><b>为什么用窄接口而不是直接测 Mapper</b>：本项目的测试纪律是
 * 「不联网、不烧 token、零外部依赖」，{@code BaseMapper} 手写假实现不现实。
 * {@code OrderService} 的包级构造收一个 {@code OrderQuery}，
 * 于是「查询带没带 userId」这件事可以被<b>直接断言</b>。</p>
 */
class OrderServiceTest {

    private static OrderPO order(String orderNo, String userId) {
        OrderPO po = new OrderPO();
        po.setOrderNo(orderNo);
        po.setUserId(userId);
        po.setStatus("SHIPPED");
        po.setItemName("机械键盘");
        po.setAmount(new BigDecimal("128.00"));
        return po;
    }

    @Test
    @DisplayName("★ 查询必须带上 userId —— 这是「只能查自己的」的唯一保证")
    void queryCarriesUserId() {
        AtomicReference<String> seenUser = new AtomicReference<>();
        AtomicReference<String> seenOrder = new AtomicReference<>();
        OrderService service = new OrderService((orderNo, userId) -> {
            seenOrder.set(orderNo);
            seenUser.set(userId);
            return Optional.of(order(orderNo, userId));
        });

        OrderPO found = service.queryByOrderNo("  SO202611250001  ", "u-alice");

        assertEquals("u-alice", seenUser.get(), "查询必须带当前用户标识");
        assertEquals("SO202611250001", seenOrder.get(), "订单号要去空格");
        assertEquals("机械键盘", found.getItemName());
    }

    @Test
    @DisplayName("★ 别人的订单：查不到，且统一说「订单不存在」（不泄露订单是否存在）")
    void foreignOrderLooksExactlyLikeMissingOrder() {
        // 查询实现：只有 alice 的订单才返回
        OrderService service = new OrderService((orderNo, userId) ->
                "u-alice".equals(userId) ? Optional.of(order(orderNo, userId)) : Optional.empty());

        ClientException e = assertThrows(ClientException.class,
                () -> service.queryByOrderNo("SO202611250001", "u-bob"));

        assertEquals(ErrorCode.ORDER_NOT_FOUND, e.getCode());
        assertTrue(e.getMessage().contains("订单不存在"),
                "「不存在」与「不是你的」必须是同一句，否则就变成了订单号枚举 oracle");
        assertFalse(e.getMessage().contains("无权"),
                "不区分「无权访问」与「不存在」");
    }

    @Test
    @DisplayName("★ 缺 userId 直接失败，且根本不查库（fail-closed）")
    void missingIdentityFailsWithoutQuerying() {
        AtomicBoolean queried = new AtomicBoolean(false);
        OrderService service = new OrderService((orderNo, userId) -> {
            queried.set(true);
            return Optional.of(order(orderNo, userId));
        });

        assertThrows(ServiceException.class, () -> service.queryByOrderNo("SO1", null));
        assertThrows(ServiceException.class, () -> service.queryByOrderNo("SO1", "   "));
        assertFalse(queried.get(), "身份缺失时不得退化成不带范围的全表查");
    }

    @Test
    @DisplayName("订单号为空：客户端错误（4xx 语义），不是服务端错误")
    void blankOrderNoIsClientError() {
        OrderService service = new OrderService((orderNo, userId) -> Optional.empty());

        ClientException e = assertThrows(ClientException.class,
                () -> service.queryByOrderNo("  ", "u-alice"));

        assertEquals(ErrorCode.INVALID_PARAM, e.getCode());
    }

    @Test
    @DisplayName("状态翻译仍是业务规则（不按订单号末位猜）")
    void statusTranslationStaysInService() {
        OrderService service = new OrderService((orderNo, userId) -> Optional.empty());

        OrderPO shipped = order("SO1", "u-alice");
        shipped.setStatus("SHIPPED");
        assertTrue(service.describeStatus(shipped).contains("已发货"));

        OrderPO unknown = order("SO1", "u-alice");
        unknown.setStatus("WEIRD");
        assertTrue(service.describeStatus(unknown).contains("状态未知"),
                "未知状态必须明说，不能编一个状态出来");
    }
}
