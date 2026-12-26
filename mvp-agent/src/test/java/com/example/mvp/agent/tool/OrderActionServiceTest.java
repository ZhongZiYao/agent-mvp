package com.example.mvp.agent.tool;

import com.example.mvp.agent.tool.AfterSaleTools;
import com.example.mvp.agent.tool.OrderActionTools;
import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.business.entity.UrgeRequestDO;
import com.example.mvp.business.order.OrderActionService;
import com.example.mvp.business.order.OrderService;
import com.example.mvp.core.exception.AbstractException;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 51：订单动作域（改址 / 取消 / 催发货）的<b>闸门测试</b>。
 *
 * <p>本类盯住四件事：</p>
 * <ol>
 *   <li><b>前置条件在代码里</b>：仅售中可改址、仅未发货可取消 —— 模型跳步会被拒；</li>
 *   <li><b>不越权</b>：别人的订单改不动、取消不了（与「不存在」同一句话）；</li>
 *   <li><b>不越界</b>：改址不碰仓库、取消不碰支付、催发货不改订单状态；</li>
 *   <li><b>不承诺</b>：文案里没有时效、没有到账时间。</li>
 * </ol>
 */
class OrderActionServiceTest {

    private static final String USER = "u-demo";
    private static final String ORDER_NO = "SO202612150001";

    /**
     * 编造的时效 / 到账承诺一律不许出现。
     *
     * <p>⚠️ 只收<b>不可能出现在否定句里</b>的词：像「已退款」这种词，
     * 「已发货、已完成、已退款的订单会被拒绝」里本来就有 —— 断言它不许出现
     * 会把「说明哪些订单会被拒绝」这种必要说明也一起打红。</p>
     */
    private static final List<String> FORBIDDEN = List.of(
            "预计明天", "24小时内", "马上发货", "立即发货", "保证到账", "当天发货", "今日发出",
            "退款已到账", "原路退回", "秒退", "必定发货");

    private static OrderPO order(String status) {
        OrderPO po = new OrderPO();
        po.setOrderNo(ORDER_NO);
        po.setUserId(USER);
        po.setStatus(status);
        po.setAmount(new BigDecimal("299.00"));
        po.setItemName("降噪蓝牙耳机 Pro");
        return po;
    }

    /** 订单归属：只认自己的单（与生产同一口径 —— 别人的单查不到）。 */
    private static OrderService orderService(OrderPO order) {
        return new OrderService(new OrderService.OrderQuery() {
            @Override
            public Optional<OrderPO> find(String orderNo, String userId) {
                return order != null && order.getOrderNo().equals(orderNo) && order.getUserId().equals(userId)
                        ? Optional.of(order) : Optional.empty();
            }

            @Override
            public List<OrderPO> list(String userId, String status, int limit) {
                return List.of();
            }
        });
    }

    /** 记录写入的假实现：顺便断言「数据范围条件确实带上了 userId」。 */
    private static final class RecordingUpdate implements OrderActionService.OrderUpdate {

        private final List<String> calls = new ArrayList<>();
        private String address;
        private String status;
        private int rows = 1;

        @Override
        public int updateAddress(String orderNo, String userId, String newAddress) {
            calls.add("address|" + orderNo + "|" + userId);
            address = newAddress;
            return rows;
        }

        @Override
        public int updateStatus(String orderNo, String userId, String newStatus) {
            calls.add("status|" + orderNo + "|" + userId + "|" + newStatus);
            status = newStatus;
            return rows;
        }
    }

    private static final class RecordingUrgeInsert implements OrderActionService.UrgeInsert {

        private final List<UrgeRequestDO> rows = new ArrayList<>();

        @Override
        public void insert(UrgeRequestDO row) {
            rows.add(row);
        }
    }

    private static RuntimeContext ctx(String userId) {
        return RuntimeContext.builder().userId(userId).sessionId("s-1").build();
    }

    @Test
    @DisplayName("站51-9：售中订单可改地址（仅改本平台记录）")
    void modifiesAddressForUnshippedOrder() {
        RecordingUpdate update = new RecordingUpdate();
        OrderActionService svc = new OrderActionService(orderService(order("PAID")), update,
                new RecordingUrgeInsert());

        svc.modifyAddress(ORDER_NO, USER, "上海市黄浦区南京东路 100 号 2 座 1501 室");

        assertEquals(1, update.calls.size(), "应只写一次：" + update.calls);
        assertEquals("address|" + ORDER_NO + "|" + USER, update.calls.get(0),
                "写入条件必须同时带 order_no 与 user_id（数据范围）");
        assertEquals("上海市黄浦区南京东路 100 号 2 座 1501 室", update.address);
        assertNull(update.status, "改址不应改订单状态");
    }

    @Test
    @DisplayName("站51-10：已发货订单改址被拒（闸门在代码里，不靠提示词）")
    void refusesAddressChangeAfterShipment() {
        RecordingUpdate update = new RecordingUpdate();
        OrderActionService svc = new OrderActionService(orderService(order("SHIPPED")), update,
                new RecordingUrgeInsert());

        AbstractException e = assertThrows(AbstractException.class,
                () -> svc.modifyAddress(ORDER_NO, USER, "上海市黄浦区南京东路 100 号"));
        assertTrue(e.getMessage().contains("仅未发货"), "拒绝原因要说清前置条件：" + e.getMessage());
        assertEquals(0, update.calls.size(), "被拒时不该写任何行");
    }

    @Test
    @DisplayName("站51-11：未发货订单可取消，状态置为 CANCELLED（只改状态，不退钱）")
    void cancelsUnshippedOrder() {
        RecordingUpdate update = new RecordingUpdate();
        OrderActionService svc = new OrderActionService(orderService(order("PENDING_PAYMENT")), update,
                new RecordingUrgeInsert());

        svc.cancelOrder(ORDER_NO, USER, "不想要了");

        assertEquals(1, update.calls.size(), "应只写一次：" + update.calls);
        assertTrue(update.calls.get(0).endsWith("|CANCELLED"),
                "取消应把状态置为 CANCELLED：" + update.calls);
    }

    @Test
    @DisplayName("站51-12：已发货订单取消被拒")
    void refusesCancelAfterShipment() {
        RecordingUpdate update = new RecordingUpdate();
        OrderActionService svc = new OrderActionService(orderService(order("SHIPPED")), update,
                new RecordingUrgeInsert());

        AbstractException e = assertThrows(AbstractException.class,
                () -> svc.cancelOrder(ORDER_NO, USER, "不想要了"));
        assertTrue(e.getMessage().contains("仅未发货"), "拒绝原因要说清前置条件：" + e.getMessage());
        assertEquals(0, update.calls.size(), "被拒时不该写任何行");
    }

    @Test
    @DisplayName("站51-13：越权订单被拒（别人的单改不动、也查不到）")
    void refusesForeignOrder() {
        RecordingUpdate update = new RecordingUpdate();
        RecordingUrgeInsert urge = new RecordingUrgeInsert();
        OrderActionService svc = new OrderActionService(orderService(order("PAID")), update, urge);

        assertThrows(AbstractException.class,
                () -> svc.modifyAddress(ORDER_NO, "u-other", "上海市黄浦区南京东路 100 号"));
        assertThrows(AbstractException.class,
                () -> svc.cancelOrder(ORDER_NO, "u-other", "不想要了"));
        assertThrows(AbstractException.class,
                () -> svc.urgeShipment(ORDER_NO, "u-other"));
        assertEquals(0, update.calls.size(), "越权时不该写任何行");
        assertEquals(0, urge.rows.size(), "越权时不该登记任何行");
    }

    @Test
    @DisplayName("站51-14：催发货只登记一条请求，订单状态不变")
    void urgeRegistersRequestWithoutChangingOrder() {
        RecordingUpdate update = new RecordingUpdate();
        RecordingUrgeInsert urge = new RecordingUrgeInsert();
        OrderActionService svc = new OrderActionService(orderService(order("PAID")), update, urge);

        UrgeRequestDO row = svc.urgeShipment(ORDER_NO, USER);

        assertEquals(1, urge.rows.size(), "应登记一条催发货请求");
        assertNotNull(row.getUrgeNo(), "应生成催发货单号");
        assertTrue(row.getUrgeNo().startsWith("UR"), "单号应形如 UR…：" + row.getUrgeNo());
        assertEquals(ORDER_NO, row.getOrderNo());
        assertEquals(USER, row.getUserId());
        assertEquals("PENDING", row.getStatus());
        assertEquals(0, update.calls.size(), "催发货不得改订单状态（不得写 cs_order）");
    }

    @Test
    @DisplayName("站51-15：已发货订单无需催 —— 拒绝登记")
    void refusesUrgeAfterShipment() {
        RecordingUpdate update = new RecordingUpdate();
        RecordingUrgeInsert urge = new RecordingUrgeInsert();
        OrderActionService svc = new OrderActionService(orderService(order("SHIPPED")), update, urge);

        assertThrows(AbstractException.class, () -> svc.urgeShipment(ORDER_NO, USER));
        assertEquals(0, urge.rows.size(), "被拒时不该登记任何行");
    }

    @Test
    @DisplayName("站51-16：工具文案不承诺时效、不承诺到账")
    void toolTextsPromiseNothing() {
        RecordingUpdate update = new RecordingUpdate();
        RecordingUrgeInsert urge = new RecordingUrgeInsert();
        OrderActionService svc = new OrderActionService(orderService(order("PAID")), update, urge);
        OrderActionTools tools = new OrderActionTools(svc);

        String cancel = tools.cancelOrder(ORDER_NO, "拍错了", ctx(USER));
        assertTrue(cancel.contains("没有调用任何支付渠道"), "取消文案必须写清没碰支付渠道：" + cancel);
        assertTrue(cancel.contains("请勿承诺到账"), "取消文案必须禁止承诺到账：" + cancel);
        for (String bad : FORBIDDEN) {
            assertFalse(cancel.contains(bad), "取消文案出现不该有的承诺「" + bad + "」：" + cancel);
        }

        String address = tools.modifyAddress(ORDER_NO, "上海市黄浦区南京东路 100 号 2 座 1501 室", ctx(USER));
        assertTrue(address.contains("没有通知仓库"), "改址文案必须写清没通知仓库：" + address);
        for (String bad : FORBIDDEN) {
            assertFalse(address.contains(bad), "改址文案出现不该有的承诺「" + bad + "」：" + address);
        }

        String urged = tools.urgeShipment(ORDER_NO, ctx(USER));
        assertTrue(urged.contains("订单状态未改变"), "催发货文案必须写清没改订单状态：" + urged);
        for (String bad : FORBIDDEN) {
            assertFalse(urged.contains(bad), "催发货文案出现不该有的承诺「" + bad + "」：" + urged);
        }
    }

    @Test
    @DisplayName("站51-17：工具描述带触发语、参数示例与前置条件")
    void toolDescriptionsCarryContract() {
        Map<String, String> descriptions = toolDescriptions(OrderActionTools.class);
        assertEquals(3, descriptions.size(), "订单动作域应有 3 个工具：" + descriptions.keySet());
        for (Map.Entry<String, String> entry : descriptions.entrySet()) {
            String desc = entry.getValue();
            assertTrue(desc.contains("当"),
                    "工具 " + entry.getKey() + " 的描述缺「当…时调用」的触发语：" + desc);
            assertTrue(desc.contains("SO202611250001"),
                    "工具 " + entry.getKey() + " 的描述应给出订单号示例：" + desc);
            for (String bad : FORBIDDEN) {
                assertFalse(desc.contains(bad),
                        "工具 " + entry.getKey() + " 的描述出现编造的承诺「" + bad + "」：" + desc);
            }
        }
        // 前置条件必须写在描述里（模型据此决定要不要先查订单状态）
        assertTrue(descriptions.get("modify_address").contains("仅售中"), "改址描述应写明前置条件");
        assertTrue(descriptions.get("cancel_order").contains("仅未发货"), "取消描述应写明前置条件");
    }

    @Test
    @DisplayName("站51-18：参数非法与身份缺失都被拒（不越权、不写脏数据）")
    void rejectsBadInputAndMissingIdentity() {
        RecordingUpdate update = new RecordingUpdate();
        OrderActionService svc = new OrderActionService(orderService(order("PAID")), update,
                new RecordingUrgeInsert());
        OrderActionTools tools = new OrderActionTools(svc);

        String badOrderNo = tools.cancelOrder("不是订单号", "拍错了", ctx(USER));
        assertTrue(badOrderNo.contains("参数不合法"), "订单号格式不对要说清怎么改：" + badOrderNo);
        assertEquals(0, update.calls.size(), "参数不合法时不该写任何行");

        String noIdentity = tools.cancelOrder(ORDER_NO, "拍错了", ctx(null));
        assertTrue(noIdentity.contains("身份"), "身份缺失应拒绝操作：" + noIdentity);
        assertEquals(0, update.calls.size(), "身份缺失时不该写任何行");
    }

    /** 反射收集工具的 {@code @Tool} 描述 —— 描述是给模型看的「契约」，要能被测到。 */
    private static Map<String, String> toolDescriptions(Class<?> clazz) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Method method : clazz.getDeclaredMethods()) {
            Tool tool = method.getAnnotation(Tool.class);
            if (tool == null) {
                continue;
            }
            String name = tool.name() == null || tool.name().isBlank() ? method.getName() : tool.name();
            out.put(name, tool.description());
        }
        return out;
    }
}
