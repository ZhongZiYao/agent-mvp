package com.example.mvp.agent.tool;

import com.example.mvp.agent.tool.AfterSaleTools;
import com.example.mvp.business.aftersale.AfterSaleService;
import com.example.mvp.business.entity.AfterSaleRequestDO;
import com.example.mvp.business.entity.OrderPO;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.business.order.OrderService;

/**
 * ★ 站 60：<b>售后申请的用户侧查询</b>。
 *
 * <p>站 59 补上了「人审 ⇒ 状态流转」，但<b>用户问不出结果</b>：
 * 退款有 {@code query_refund_status}，售后<b>一个读工具都没有</b> ——
 * 模型只能反问订单号，甚至编一个状态。这一站补上那一格，并让
 * <b>复核意见 / 驳回理由</b>能被用户看到。</p>
 *
 * <p>本类放在 {@code com.example.mvp.service} 包，是为了能用包级构造（窄接口），
 * <b>不连数据库</b>就能断言输出。</p>
 */
class AfterSaleStatusQueryTest {

    private static final String USER = "u-demo";
    private static final String ORDER_NO = "SO202612150001";

    private static RuntimeContext ctx(String userId) {
        return RuntimeContext.builder().userId(userId).sessionId(userId + "-s").build();
    }

    private static OrderPO order() {
        OrderPO po = new OrderPO();
        po.setOrderNo(ORDER_NO);
        po.setUserId(USER);
        po.setStatus("PAID");
        po.setAmount(new BigDecimal("299.00"));
        po.setItemName("降噪蓝牙耳机 Pro");
        po.setCreateTime(LocalDateTime.now().minusDays(2));
        return po;
    }

    private static AfterSaleRequestDO row(String kind, String status, String note) {
        AfterSaleRequestDO row = new AfterSaleRequestDO();
        row.setId(1L);
        row.setKind(kind);
        row.setOrderNo(ORDER_NO);
        row.setUserId(USER);
        row.setReason("拍错了");
        row.setStatus(status);
        row.setCreateTime(LocalDateTime.now().minusDays(1));
        if (note != null) {
            row.setApproveTime(LocalDateTime.now());
            row.setApproveNote(note);
            row.setApprover("admin-1");
        }
        return row;
    }

    /** 服务 + 工具：预置若干申请行。 */
    private static AfterSaleTools tools(List<AfterSaleRequestDO> rows) {
        AfterSaleService service = new AfterSaleService(orderService(), new AfterSaleService.AfterSaleQuery() {
            @Override
            public Optional<AfterSaleRequestDO> findExisting(String orderNo, String kind, String userId) {
                return Optional.empty();
            }

            @Override
            public List<AfterSaleRequestDO> listByOrder(String orderNo, String userId) {
                List<AfterSaleRequestDO> out = new ArrayList<>();
                for (AfterSaleRequestDO row : rows) {
                    if (row.getOrderNo().equals(orderNo) && row.getUserId().equals(userId)) {
                        out.add(row);
                    }
                }
                return out;
            }

            @Override
            public void insert(AfterSaleRequestDO row) {
                rows.add(row);
            }
        });
        return new AfterSaleTools(service, null);
    }

    private static OrderService orderService() {
        return new OrderService((orderNo, userId) ->
                ORDER_NO.equals(orderNo) && USER.equals(userId)
                        ? Optional.of(order()) : Optional.empty());
    }

    @Test
    @DisplayName("站60-01：查询 ⇒ 回显申请状态与申请时间（待人工复核）")
    void queryShowsPendingReview() {
        AfterSaleTools tools = tools(new ArrayList<>(List.of(
                row(AfterSaleService.KIND_RETURN, AfterSaleService.STATUS_PENDING_REVIEW, null))));

        String out = tools.queryAfterSaleStatus(ORDER_NO, null, ctx(USER));

        assertTrue(out.contains("退货"), "应说明是哪一类申请：" + out);
        assertTrue(out.contains("待人工复核"), "应回显状态：" + out);
        assertTrue(out.contains("申请原因"), "应带申请原因：" + out);
        assertTrue(out.contains("申请时间"), "应带申请时间：" + out);
    }

    @Test
    @DisplayName("站60-02：★ 复核通过 ⇒ 回显「复核已通过」+ 复核意见")
    void queryShowsApprovedWithNote() {
        AfterSaleTools tools = tools(new ArrayList<>(List.of(
                row(AfterSaleService.KIND_RETURN, "APPROVED", "同意退货，请寄回原地址"))));

        String out = tools.queryAfterSaleStatus(ORDER_NO, null, ctx(USER));

        assertTrue(out.contains("复核已通过"), "应回显复核结果：" + out);
        assertTrue(out.contains("同意退货，请寄回原地址"), "★ 复核意见必须给用户看：" + out);
        assertTrue(out.contains("复核时间"), "应带复核时间：" + out);
    }

    @Test
    @DisplayName("站60-03：★ 驳回 ⇒ 回显「复核未通过」+ 驳回理由（用户最想知道的就是为什么）")
    void queryShowsRejectedWithReason() {
        AfterSaleTools tools = tools(new ArrayList<>(List.of(
                row(AfterSaleService.KIND_EXCHANGE, "REJECTED", "该型号已无货，无法换货"))));

        String out = tools.queryAfterSaleStatus(ORDER_NO, null, ctx(USER));

        assertTrue(out.contains("复核未通过"), "应回显复核结果：" + out);
        assertTrue(out.contains("该型号已无货，无法换货"), "★ 驳回理由必须给用户看：" + out);
    }

    @Test
    @DisplayName("站60-04：类型过滤 ⇒ kind=RETURN 只回退货那笔")
    void kindFilterNarrowsResult() {
        AfterSaleTools tools = tools(new ArrayList<>(List.of(
                row(AfterSaleService.KIND_RETURN, AfterSaleService.STATUS_PENDING_REVIEW, null),
                row(AfterSaleService.KIND_EXCHANGE, AfterSaleService.STATUS_PENDING_REVIEW, null))));

        String only = tools.queryAfterSaleStatus(ORDER_NO, "RETURN", ctx(USER));
        assertTrue(only.contains("共有 1 笔"), "类型过滤后只该有一笔：" + only);
        assertTrue(only.contains("退货申请"), "应回退货那笔：" + only);
        // ⚠️ 断言「不含换货」要按【申请类型标签】判，不能按「换货」二字 ——
        //   状态文案里本身就有「也不会自动回寄、退款或换货」这句话。
        assertFalse(only.contains("换货申请"), "不该回换货那笔：" + only);

        String all = tools.queryAfterSaleStatus(ORDER_NO, null, ctx(USER));
        assertTrue(all.contains("退货") && all.contains("换货"), "不指定类型 ⇒ 全部：" + all);
    }

    @Test
    @DisplayName("站60-05：查不到 ⇒ 明确说「没有你提交的售后申请」（不能让模型编一个状态）")
    void noRequestSaysSo() {
        AfterSaleTools tools = tools(new ArrayList<>());

        String out = tools.queryAfterSaleStatus(ORDER_NO, null, ctx(USER));

        assertTrue(out.contains("没有"), "应明确说没有：" + out);
        assertFalse(out.contains("待人工复核"), "没有申请时不得回显状态：" + out);
    }

    @Test
    @DisplayName("站60-07：★ 订单查询顺带带上售后申请进度（模型最常走这条路 ⇒ 答案就在手边）")
    void orderQueryCarriesAfterSaleProgress() {
        AfterSaleRequestDO approved = row(AfterSaleService.KIND_RETURN, "APPROVED", "同意退货，请寄回原地址");
        AfterSaleService service = new AfterSaleService(orderService(), new AfterSaleService.AfterSaleQuery() {
            @Override
            public Optional<AfterSaleRequestDO> findExisting(String orderNo, String kind, String userId) {
                return Optional.empty();
            }

            @Override
            public List<AfterSaleRequestDO> listByOrder(String orderNo, String userId) {
                return USER.equals(userId) ? List.of(approved) : List.of();
            }

            @Override
            public void insert(AfterSaleRequestDO row) {
            }
        });
        com.example.mvp.agent.tool.OrderTools orderTools =
                new com.example.mvp.agent.tool.OrderTools(orderService());
        orderTools.setAfterSaleService(service);

        String out = orderTools.queryOrderStatus(ORDER_NO, ctx(USER));

        assertTrue(out.contains("售后申请：1 笔"), "订单状态应带上申请进度：" + out);
        assertTrue(out.contains("复核已通过"), "应带上复核结果：" + out);
        assertTrue(out.contains("同意退货，请寄回原地址"), "应带上复核意见：" + out);
    }

    @Test
    @DisplayName("站60-08：没有申请时【什么都不加】—— 不能写「暂无申请」（那会让模型说成「确定没有」）")
    void noAfterSaleRequestAddsNothing() {
        AfterSaleService service = new AfterSaleService(orderService(), new AfterSaleService.AfterSaleQuery() {
            @Override
            public Optional<AfterSaleRequestDO> findExisting(String orderNo, String kind, String userId) {
                return Optional.empty();
            }

            @Override
            public List<AfterSaleRequestDO> listByOrder(String orderNo, String userId) {
                return List.of();
            }

            @Override
            public void insert(AfterSaleRequestDO row) {
            }
        });
        com.example.mvp.agent.tool.OrderTools orderTools =
                new com.example.mvp.agent.tool.OrderTools(orderService());
        orderTools.setAfterSaleService(service);

        String out = orderTools.queryOrderStatus(ORDER_NO, ctx(USER));

        assertFalse(out.contains("售后申请"), "没有申请时不应出现申请段落：" + out);
    }

    @Test
    @DisplayName("站60-09：★ 退款查询也带上售后申请（模型常把「退货」当成退款去查）")
    void refundQueryAlsoCarriesAfterSaleProgress() {
        AfterSaleService afterSale = new AfterSaleService(orderService(), new AfterSaleService.AfterSaleQuery() {
            @Override
            public Optional<AfterSaleRequestDO> findExisting(String orderNo, String kind, String userId) {
                return Optional.empty();
            }

            @Override
            public List<AfterSaleRequestDO> listByOrder(String orderNo, String userId) {
                return USER.equals(userId)
                        ? List.of(row(AfterSaleService.KIND_RETURN, AfterSaleService.STATUS_PENDING_REVIEW, null))
                        : List.of();
            }

            @Override
            public void insert(AfterSaleRequestDO row) {
            }
        });
        com.example.mvp.business.entity.RefundPO refund = new com.example.mvp.business.entity.RefundPO();
        refund.setId(9L);
        refund.setRefundNo("RF20261215001");
        refund.setOrderNo(ORDER_NO);
        refund.setUserId(USER);
        refund.setAmount(new BigDecimal("299.00"));
        refund.setReason("拍错了");
        refund.setStatus("APPLYING");
        com.example.mvp.business.refund.RefundService refundService =
                new com.example.mvp.business.refund.RefundService(new com.example.mvp.business.refund.RefundService.RefundQuery() {
                    @Override
                    public Optional<com.example.mvp.business.entity.RefundPO> findByRefundNo(String no, String userId) {
                        return Optional.of(refund);
                    }

                    @Override
                    public List<com.example.mvp.business.entity.RefundPO> listByOrderNo(String orderNo, String userId) {
                        return List.of(refund);
                    }
                });
        com.example.mvp.agent.tool.RefundTools refundTools =
                new com.example.mvp.agent.tool.RefundTools(orderService(), refundService);
        refundTools.setAfterSaleService(afterSale);

        String out = refundTools.queryRefundStatus(ORDER_NO, null, ctx(USER));

        assertTrue(out.contains("售后申请"), "退款查询也应带上售后申请进度：" + out);
        assertTrue(out.contains("待人工复核"), "应带上申请状态：" + out);
    }

    @Test
    @DisplayName("站60-06：★ 水平越权 —— 别人的申请查不到（查询必须带 userId）")
    void cannotSeeOthersRequests() {
        AfterSaleService service = new AfterSaleService(orderService(), new AfterSaleService.AfterSaleQuery() {
            @Override
            public Optional<AfterSaleRequestDO> findExisting(String orderNo, String kind, String userId) {
                return Optional.empty();
            }

            @Override
            public List<AfterSaleRequestDO> listByOrder(String orderNo, String userId) {
                // 只回本人（与生产实现同一口径）
                List<AfterSaleRequestDO> out = new ArrayList<>();
                if (USER.equals(userId)) {
                    out.add(row(AfterSaleService.KIND_RETURN, AfterSaleService.STATUS_PENDING_REVIEW, null));
                }
                return out;
            }

            @Override
            public void insert(AfterSaleRequestDO row) {
            }
        });

        assertEquals(1, service.listByOrder(ORDER_NO, USER).size(), "本人能查到");
        assertTrue(service.listByOrder(ORDER_NO, "u-other").isEmpty(), "别人的查不到");
        assertTrue(service.listByOrder(ORDER_NO, null).isEmpty(), "没身份查不到");
    }
}
