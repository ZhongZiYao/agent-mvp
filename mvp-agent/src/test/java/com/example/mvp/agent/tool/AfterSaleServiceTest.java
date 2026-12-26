package com.example.mvp.agent.tool;

import com.example.mvp.agent.tool.AfterSaleTools;
import com.example.mvp.business.aftersale.AfterSaleService;
import com.example.mvp.business.entity.AfterSaleRequestDO;
import com.example.mvp.business.entity.InvoiceRequestDO;
import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.business.invoice.InvoiceService;
import com.example.mvp.business.order.OrderService;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import io.agentscope.core.agent.RuntimeContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.knowledge.config.RagConfig;

/**
 * ★ 站 51：售后域的「只登记、不执行」与「受理 ≠ 获批」。
 *
 * <p>本类放在 {@code com.example.mvp.service} 包，是为了能用到
 * {@code AfterSaleService} / {@code InvoiceService} 的包级构造（窄接口），
 * 从而<b>不连数据库</b>就能断言「写了什么、没写什么」。</p>
 */
class AfterSaleServiceTest {

    private static final String USER = "u-demo";
    private static final String ORDER_NO = "SO202612150001";

    private static RuntimeContext ctx(String userId) {
        return RuntimeContext.builder().userId(userId).sessionId(userId + "-s").build();
    }

    private static OrderPO order(String orderNo, String userId, String status) {
        OrderPO po = new OrderPO();
        po.setOrderNo(orderNo);
        po.setUserId(userId);
        po.setStatus(status);
        po.setAmount(new BigDecimal("299.00"));
        po.setItemName("降噪蓝牙耳机 Pro");
        po.setCreateTime(LocalDateTime.now().minusDays(2));
        return po;
    }

    /** 只有 order 的归属人能在 find 里查到它 —— 与 OrderService 的用户级口径一致。 */
    private static OrderService orderService(OrderPO order) {
        return new OrderService((orderNo, userId) ->
                order != null && order.getOrderNo().equals(orderNo) && order.getUserId().equals(userId)
                        ? Optional.of(order) : Optional.empty());
    }

    /** 假后端：记录写入的行，并可预置一条「已存在」的申请（模拟重复申请）。 */
    private static AfterSaleService service(OrderPO order,
                                             List<AfterSaleRequestDO> written,
                                             AfterSaleRequestDO existing) {
        return new AfterSaleService(orderService(order), new AfterSaleService.AfterSaleQuery() {
            @Override
            public Optional<AfterSaleRequestDO> findExisting(String orderNo, String kind, String userId) {
                if (existing != null
                        && existing.getOrderNo().equals(orderNo)
                        && existing.getKind().equals(kind)
                        && existing.getUserId().equals(userId)) {
                    return Optional.of(existing);
                }
                return Optional.empty();
            }

            @Override
            public List<AfterSaleRequestDO> listByOrder(String orderNo, String userId) {
                // ★ 站 60：只回本人（userId 不匹配的当没有）
                List<AfterSaleRequestDO> out = new ArrayList<>();
                for (AfterSaleRequestDO row : written) {
                    if (row.getOrderNo().equals(orderNo) && row.getUserId().equals(userId)) {
                        out.add(row);
                    }
                }
                return out;
            }

            @Override
            public void insert(AfterSaleRequestDO row) {
                written.add(row);
            }
        });
    }

    private static InvoiceService invoiceService(List<InvoiceRequestDO> written) {
        return new InvoiceService(orderService(order(ORDER_NO, USER, "PAID")),
                new InvoiceService.InvoiceQuery() {
                    @Override
                    public Optional<InvoiceRequestDO> findPending(String orderNo, String userId) {
                        return Optional.empty();
                    }

                    @Override
                    public void insert(InvoiceRequestDO row) {
                        written.add(row);
                    }
                });
    }

    @Test
    @DisplayName("站51-1：退货登记 ⇒ 只写一行待复核的申请（不回寄、不退款、不改订单）")
    void registersReturnRequestOnly() {
        List<AfterSaleRequestDO> written = new ArrayList<>();
        OrderPO order = order(ORDER_NO, USER, "PAID");

        AfterSaleRequestDO row = service(order, written, null).submitReturn(ORDER_NO, USER, "拍错了");

        assertEquals(1, written.size(), "只该写一行申请单，不该有别的副作用");
        assertEquals(AfterSaleService.KIND_RETURN, row.getKind());
        assertEquals(AfterSaleService.STATUS_PENDING_REVIEW, row.getStatus(), "登记的申请必须处于待复核态");
        assertNull(row.getApprover(), "还没人复核，不该有复核人");
        assertNull(row.getApproveTime(), "还没人复核，不该有复核时间");
        assertEquals(USER, row.getUserId());
        assertEquals("PAID", order.getStatus(), "登记售后申请不得改动订单状态");
    }

    @Test
    @DisplayName("站51-2：换货登记 ⇒ 目标规格落到申请单上，仍是待复核态")
    void registersExchangeWithTargetSpec() {
        List<AfterSaleRequestDO> written = new ArrayList<>();

        AfterSaleRequestDO row = service(order(ORDER_NO, USER, "SHIPPED"), written, null)
                .submitExchange(ORDER_NO, USER, "颜色不喜欢", "白色 / 标准版");

        assertEquals(AfterSaleService.KIND_EXCHANGE, row.getKind());
        assertEquals("白色 / 标准版", row.getTargetSpec());
        assertEquals(AfterSaleService.STATUS_PENDING_REVIEW, row.getStatus());
        assertNull(row.getApprover());
        assertEquals(1, written.size());
    }

    @Test
    @DisplayName("站51-3：越权订单 ⇒ 拒绝登记，且不区分「不存在」与「不是你的」")
    void refusesForeignOrder() {
        List<AfterSaleRequestDO> written = new ArrayList<>();
        AfterSaleService svc = service(order(ORDER_NO, "u-other", "PAID"), written, null);

        ClientException e = assertThrows(ClientException.class,
                () -> svc.submitReturn(ORDER_NO, USER, "不想买了"));

        assertTrue(e.getMessage().contains("订单不存在"), "不泄露订单是否存在：" + e.getMessage());
        assertEquals(0, written.size(), "越权时不该写任何行");
    }

    @Test
    @DisplayName("站51-4：同一订单同一类型重复申请 ⇒ 拒绝（与表的唯一约束同口径）")
    void refusesDuplicateRequest() {
        List<AfterSaleRequestDO> written = new ArrayList<>();
        AfterSaleRequestDO existing = new AfterSaleRequestDO();
        existing.setKind(AfterSaleService.KIND_RETURN);
        existing.setOrderNo(ORDER_NO);
        existing.setUserId(USER);
        existing.setStatus(AfterSaleService.STATUS_PENDING_REVIEW);

        AfterSaleService svc = service(order(ORDER_NO, USER, "PAID"), written, existing);
        ClientException e = assertThrows(ClientException.class,
                () -> svc.submitReturn(ORDER_NO, USER, "还是想退"));

        assertTrue(e.getMessage().contains("不能重复登记"), "拒绝原因要说清：" + e.getMessage());
        assertEquals(0, written.size(), "重复申请不该写第二行");
    }

    @Test
    @DisplayName("站51-5：未支付订单 ⇒ 拒绝登记（没有退货对象）")
    void refusesUnpaidOrder() {
        List<AfterSaleRequestDO> written = new ArrayList<>();
        AfterSaleService svc = service(order(ORDER_NO, USER, "PENDING_PAYMENT"), written, null);

        ClientException e = assertThrows(ClientException.class,
                () -> svc.submitReturn(ORDER_NO, USER, "不想要了"));

        assertTrue(e.getMessage().contains("不满足售后条件"), "拒绝原因要说清：" + e.getMessage());
        assertEquals(0, written.size());
    }

    @Test
    @DisplayName("站51-6：价保参考只给金额 —— 结构里就没有资格/补差字段")
    void priceProtectionCarriesAmountOnly() {
        AfterSaleService svc = service(order(ORDER_NO, USER, "PAID"), new ArrayList<>(), null);

        AfterSaleService.PriceReference ref = svc.checkPriceProtection(ORDER_NO, USER);

        assertEquals(new BigDecimal("299.00"), ref.amount());
        assertEquals(ORDER_NO, ref.orderNo());
        for (var component : ref.getClass().getRecordComponents()) {
            String name = component.getName().toLowerCase();
            assertFalse(name.contains("eligible"), "价保参考不得带资格字段：" + component.getName());
            assertFalse(name.contains("compens") || name.contains("diff"),
                    "价保参考不得带补差金额字段：" + component.getName());
        }
    }

    @Test
    @DisplayName("站51-7：缺身份 ⇒ 拒绝，且一次都不写")
    void refusesWithoutIdentity() {
        List<AfterSaleRequestDO> written = new ArrayList<>();
        AfterSaleService svc = service(order(ORDER_NO, USER, "PAID"), written, null);

        assertThrows(ServiceException.class, () -> svc.submitReturn(ORDER_NO, "  ", "拍错了"));
        assertThrows(ServiceException.class, () -> svc.submitReturn(ORDER_NO, null, "拍错了"));
        assertEquals(0, written.size(), "拿不到身份就不该写任何行");
    }

    @Test
    @DisplayName("站51-8：没有数据源 ⇒ 工具如实降级，不编造「已登记」")
    void toolDegradesHonestly() {
        AfterSaleTools tools = new AfterSaleTools(null, null);

        String out = tools.submitReturnRequest(ORDER_NO, "拍错了", ctx(USER));

        assertTrue(out.contains("当前未接入"), "实际: " + out);
        assertFalse(out.contains("已登记"), "没有数据源时不得出现任何具体结果: " + out);
    }

    @Test
    @DisplayName("站51-9：工具回复必须写清「受理≠获批」，且不得出现已回寄/已退款")
    void toolReplyDoesNotPromiseExecution() {
        List<AfterSaleRequestDO> written = new ArrayList<>();
        AfterSaleTools tools = new AfterSaleTools(
                service(order(ORDER_NO, USER, "PAID"), written, null), null);

        String out = tools.submitReturnRequest(ORDER_NO, "拍错了", ctx(USER));

        assertTrue(out.contains("退货申请已登记"), "实际: " + out);
        assertTrue(out.contains("不代表获批"), "受理≠获批 必须写进答复: " + out);
        assertFalse(out.contains("已退款"), "不得把受理说成退款完成: " + out);
        assertFalse(out.contains("已寄回"), "不得把受理说成已回寄: " + out);
        assertFalse(out.contains("已换货"), "不得把受理说成已换货: " + out);
    }

    @Test
    @DisplayName("站51-10：发票申请 ⇒ 只登记待开具，且答复写明「不代表已开具」")
    void invoiceRequestIsRegistrationOnly() {
        List<InvoiceRequestDO> written = new ArrayList<>();
        InvoiceService invoiceService = invoiceService(written);
        AfterSaleTools tools = new AfterSaleTools(null, invoiceService);

        String out = tools.requestInvoice(ORDER_NO, "上海星海网络科技有限公司", null, ctx(USER));

        assertEquals(1, written.size(), "只该写一行发票申请");
        InvoiceRequestDO row = written.get(0);
        assertEquals(InvoiceService.STATUS_PENDING_REVIEW, row.getStatus());
        assertNull(row.getApprover(), "还没开票，不该有开票人");
        assertNotNull(row.getInvoiceNo());
        assertTrue(row.getInvoiceNo().startsWith("IV"), "申请单号应形如 IV…：" + row.getInvoiceNo());
        assertTrue(out.contains("不代表发票已开具"), "受理≠已开具 必须写进答复: " + out);
        assertFalse(out.contains("已寄出"), "不得承诺寄出: " + out);
    }
}
