package com.example.mvp.agent.tool;

import com.example.mvp.agent.tool.OrderTools;
import com.example.mvp.business.entity.OrderPO;
import io.agentscope.core.agent.RuntimeContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.business.order.OrderService;

/**
 * ★ 站 11：工具层的身份边界。
 *
 * <p>工具签名改造前只有订单号 —— 「查谁的订单」这个问题根本没有答案。
 * 现在身份只能来自框架注入的 {@link RuntimeContext}，且拿不到就拒绝（fail-closed）。</p>
 *
 * <p><b>本类放在 {@code com.example.mvp.service} 包</b>是为了能用到
 * {@code OrderService} 的包级构造（窄查询接口），从而在不连库的前提下断言隔离。</p>
 */
class OrderToolsIdentityTest {

    private static RuntimeContext ctx(String userId) {
        return RuntimeContext.builder().userId(userId).sessionId(userId + "-s").build();
    }

    private static OrderPO order(String orderNo, String userId) {
        OrderPO po = new OrderPO();
        po.setOrderNo(orderNo);
        po.setUserId(userId);
        po.setStatus("SHIPPED");
        po.setItemName("机械键盘");
        po.setAmount(new BigDecimal("128.00"));
        po.setShippingNo("SF1234567890");
        return po;
    }

    /** 只有 alice 名下有这张订单。 */
    private static OrderTools toolsOwnedByAlice() {
        return new OrderTools(new OrderService((orderNo, userId) ->
                "u-alice".equals(userId) ? Optional.of(order(orderNo, userId)) : Optional.empty()));
    }

    @Test
    @DisplayName("★ 自己的订单查得到，别人的查不到（且看不出「存在但不属于你」）")
    void ownOrderVisibleForeignOrderInvisible() {
        OrderTools tools = toolsOwnedByAlice();

        String mine = tools.queryOrderStatus("SO202611250001", ctx("u-alice"));
        assertTrue(mine.contains("已发货"), "自己的订单应当查到真实状态，实际: " + mine);
        assertTrue(mine.contains("机械键盘"));

        String theirs = tools.queryOrderStatus("SO202611250001", ctx("u-bob"));
        assertTrue(theirs.contains("订单不存在"),
                "别人的订单必须表现为「不存在」，实际: " + theirs);
        assertFalse(theirs.contains("已发货"), "不得泄露任何状态信息");
        assertFalse(theirs.contains("无权"), "不区分「无权」与「不存在」");
    }

    @Test
    @DisplayName("★ 拿不到身份就拒绝，绝不退化成不带范围的查询")
    void missingIdentityIsRejected() {
        OrderTools tools = toolsOwnedByAlice();

        String noContext = tools.queryOrderStatus("SO202611250001", null);
        assertTrue(noContext.contains("无法确认当前用户身份"), "实际: " + noContext);
        assertFalse(noContext.contains("已发货"));

        String blankUser = tools.queryOrderStatus("SO202611250001", ctx("   "));
        assertTrue(blankUser.contains("无法确认当前用户身份"), "实际: " + blankUser);
    }

    @Test
    @DisplayName("数据库没配时仍然降级说明，不编造状态（站 7 的纪律没被破坏）")
    void degradedPathStillHonest() {
        OrderTools tools = new OrderTools(null);

        String out = tools.queryOrderStatus("SO202611250001", ctx("u-alice"));

        assertTrue(out.contains("无法查询真实状态"), "实际: " + out);
        assertFalse(out.contains("已发货"), "没有数据源时不得出现任何具体状态");
    }

    @Test
    @DisplayName("订单号为空：直接说明，不查库")
    void blankOrderId() {
        OrderTools tools = toolsOwnedByAlice();

        assertTrue(tools.queryOrderStatus("  ", ctx("u-alice")).contains("订单号为空"));
    }
}
