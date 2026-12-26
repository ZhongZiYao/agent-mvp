package com.example.mvp.agent.tool;

import com.example.mvp.agent.tool.KnowledgeTools;
import com.example.mvp.business.invoice.InvoiceService;
import com.example.mvp.business.logistics.LogisticsTraceService;
import com.example.mvp.business.order.OrderService;
import com.example.mvp.business.refund.RefundService;
import com.example.mvp.knowledge.retrieval.PolicySearch;
import com.example.mvp.knowledge.retrieval.RagChunk;
import com.example.mvp.agent.tool.LogisticsTools;
import com.example.mvp.agent.tool.OrderTools;
import com.example.mvp.agent.tool.RefundTools;
import com.example.mvp.business.entity.InvoiceRequestDO;
import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.business.entity.LogisticsTracePO;
import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.business.entity.RefundPO;
import io.agentscope.core.agent.RuntimeContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 14：<b>新增四个工具的行为与边界</b>。
 *
 * <p><b>放在 {@code com.example.mvp.service} 包</b>是为了能用各 Service 的包级构造（窄查询接口），
 * 从而<b>不连库</b>就断言「数据范围 + 不编造 + 不承诺」这三件事
 * （与站 11 的 {@code OrderToolsIdentityTest} 同一手法）。</p>
 */
class Station14ToolsTest {

    private static RuntimeContext ctx(String userId) {
        return RuntimeContext.builder().userId(userId).sessionId(userId + "-s").build();
    }

    private static OrderPO order(String orderNo, String userId, String status, String shippingNo) {
        OrderPO po = new OrderPO();
        po.setOrderNo(orderNo);
        po.setUserId(userId);
        po.setStatus(status);
        po.setItemName("机械键盘");
        po.setAmount(new BigDecimal("128.00"));
        po.setShippingNo(shippingNo);
        po.setCreateTime(LocalDateTime.now().minusDays(3));
        return po;
    }

    private static LogisticsTracePO node(int seq, String location, String desc) {
        LogisticsTracePO po = new LogisticsTracePO();
        po.setSeq(seq);
        po.setLocation(location);
        po.setDescription(desc);
        po.setNodeTime(LocalDateTime.now().minusDays(seq));
        return po;
    }

    // ================= 我的订单列表 =================

    /** alice 名下有两单（SHIPPED / PAID），bob 什么都没有。 */
    private static OrderTools ordersOwnedByAlice() {
        return new OrderTools(new OrderService(new OrderService.OrderQuery() {
            @Override
            public Optional<OrderPO> find(String orderNo, String userId) {
                return "u-alice".equals(userId) && orderNo.startsWith("SO")
                        ? Optional.of(order(orderNo, userId, "SHIPPED", "SF123"))
                        : Optional.empty();
            }

            @Override
            public List<OrderPO> list(String userId, String status, int limit) {
                if (!"u-alice".equals(userId)) {
                    return List.of();
                }
                List<OrderPO> all = List.of(
                        order("SO202611250001", userId, "SHIPPED", "SF123"),
                        order("SO202611250002", userId, "PAID", null));
                if (status == null) {
                    return all;
                }
                return all.stream().filter(o -> status.equals(o.getStatus())).limit(limit).toList();
            }
        }));
    }

    /**
     * ★ 站 66：订单查询工具也要带发票申请状态。
     *
     * <p>真机实测的形状：模型问「我的订单 SO… 的发票申请批了吗」走的是
     * {@code query_order_status}（问句里「订单」最显眼），
     * <b>不是</b>退款查询工具 ⇒ 发票状态必须挂在这条路上。</p>
     */
    private static OrderTools ordersWithInvoice(InvoiceRequestDO invoice) {
        OrderTools tools = ordersOwnedByAlice();
        tools.setInvoiceService(new InvoiceService(null, new InvoiceService.InvoiceQuery() {
            @Override
            public Optional<InvoiceRequestDO> findPending(String orderNo, String userId) {
                return Optional.empty();
            }

            @Override
            public void insert(InvoiceRequestDO row) {
                // 不落库（单测不连库）
            }

            @Override
            public List<InvoiceRequestDO> listByOrder(String orderNo, String userId) {
                return invoice != null && "u-alice".equals(userId) ? List.of(invoice) : List.of();
            }
        }));
        return tools;
    }

    @Test
    @DisplayName("站66-09：订单查询的输出里也要带发票申请状态与复核意见")
    void orderQueryAlsoShowsInvoiceRequests() {
        InvoiceRequestDO invoice = new InvoiceRequestDO();
        invoice.setId(3L);
        invoice.setInvoiceNo("IV20261220001");
        invoice.setOrderNo("SO202611250001");
        invoice.setUserId("u-alice");
        invoice.setInvoiceTitle("杭州某某科技有限公司");
        invoice.setStatus(InvoiceService.STATUS_APPROVED);
        invoice.setApproveNote("同意开票");
        invoice.setApproveTime(LocalDateTime.now());
        invoice.setCreateTime(LocalDateTime.now().minusDays(1));

        OrderTools tools = ordersWithInvoice(invoice);

        String out = tools.queryOrderStatus("SO202611250001", ctx("u-alice"));

        assertTrue(out.contains("IV20261220001"), "★ 输出里要有发票申请单号：" + out);
        assertTrue(out.contains("复核已通过"), "★ 发票的审批状态要能看到：" + out);
        assertTrue(out.contains("同意开票"), "★ 复核意见要能看到：" + out);
    }

    @Test
    @DisplayName("站14-11：我的订单列表 —— 只列自己的，别人的一条都看不到")
    void listOnlyOwnOrders() {
        OrderTools tools = ordersOwnedByAlice();

        String mine = tools.listMyOrders(null, null, ctx("u-alice"));
        assertTrue(mine.contains("SO202611250001") && mine.contains("SO202611250002"),
                "自己的订单应当都列出来，实际: " + mine);
        assertFalse(mine.contains("13800138000"), "不得返回收货电话（工具结果会进模型上下文）");

        String theirs = tools.listMyOrders(null, null, ctx("u-bob"));
        assertTrue(theirs.contains("暂无订单"), "别人名下没有订单，如实说，实际: " + theirs);
    }

    @Test
    @DisplayName("站14-12：按状态筛选 + 非法状态要给出可选值")
    void listFiltersByStatusAndRejectsIllegalOne() {
        OrderTools tools = ordersOwnedByAlice();

        String shipped = tools.listMyOrders("SHIPPED", null, ctx("u-alice"));
        assertTrue(shipped.contains("SO202611250001"));
        assertFalse(shipped.contains("SO202611250002"), "状态筛选要真的生效");

        String bad = tools.listMyOrders("已发货", null, ctx("u-alice"));
        assertTrue(bad.contains("参数不合法") && bad.contains("PENDING_PAYMENT"),
                "非法状态必须给出可选值，让模型能自纠，实际: " + bad);
    }

    @Test
    @DisplayName("站14-13：拿不到身份就拒绝（fail-closed），没数据源时降级说明")
    void listRejectsMissingIdentityAndDegrades() {
        OrderTools tools = ordersOwnedByAlice();
        assertTrue(tools.listMyOrders(null, null, null).contains("无法确认当前用户身份"));
        assertTrue(tools.listMyOrders(null, null, ctx("  ")).contains("无法确认当前用户身份"));

        String degraded = new OrderTools(null).listMyOrders(null, null, ctx("u-alice"));
        assertTrue(degraded.contains("未接入订单数据源"), "实际: " + degraded);
        assertFalse(degraded.contains("已发货"), "没有数据源时不得出现任何具体状态");
    }

    // ================= 物流轨迹 =================

    private static LogisticsTools logisticsFor(String userId, String status, String shippingNo,
                                               List<LogisticsTracePO> nodes) {
        OrderService orderService = new OrderService((orderNo, uid) ->
                userId.equals(uid) ? Optional.of(order(orderNo, uid, status, shippingNo))
                        : Optional.empty());
        LogisticsTraceService traceService = new LogisticsTraceService((orderNo, uid) ->
                userId.equals(uid) ? nodes : List.of());
        return new LogisticsTools(orderService, traceService);
    }

    @Test
    @DisplayName("站14-14：物流轨迹 —— 有节点就如实列，且不承诺送达时间")
    void traceListsNodesWithoutPromisingDelivery() {
        LogisticsTools tools = logisticsFor("u-alice", "SHIPPED", "SF123",
                List.of(node(1, "上海转运中心", "已揽收"), node(2, "杭州转运中心", "快件已到达转运中心")));

        String out = tools.queryLogisticsTrace("SO202611250001", ctx("u-alice"));

        assertTrue(out.contains("已揽收") && out.contains("杭州转运中心"), "实际: " + out);
        assertFalse(out.contains("预计"), "★ 不得预测/承诺送达时间，实际: " + out);
    }

    @Test
    @DisplayName("站14-15：订单未发货 —— 如实说暂无轨迹，绝不编节点")
    void noTraceWhenNotShipped() {
        LogisticsTools tools = logisticsFor("u-alice", "PAID", null, List.of());

        String out = tools.queryLogisticsTrace("SO202611250002", ctx("u-alice"));

        assertTrue(out.contains("暂无物流轨迹"), "实际: " + out);
        assertFalse(out.contains("已揽收"), "没有轨迹时不得编造节点");
    }

    @Test
    @DisplayName("站14-16：别人的订单 —— 与「不存在」同一句话，不泄露存在性")
    void foreignOrderTraceIsIndistinguishable() {
        LogisticsTools tools = logisticsFor("u-alice", "SHIPPED", "SF123",
                List.of(node(1, "上海转运中心", "已揽收")));

        String out = tools.queryLogisticsTrace("SO202611250001", ctx("u-bob"));

        assertTrue(out.contains("订单不存在"), "实际: " + out);
        assertFalse(out.contains("已揽收"), "不得泄露任何轨迹信息");
    }

    // ================= 退款进度 =================

    private static RefundTools refundToolsFor(RefundPO refund) {
        OrderService orderService = new OrderService((orderNo, uid) ->
                Optional.of(order(orderNo, uid, "PAID", null)));
        RefundService refundService = new RefundService(new RefundService.RefundQuery() {
            @Override
            public Optional<RefundPO> findByRefundNo(String refundNo, String userId) {
                return refund != null && "u-alice".equals(userId) && refundNo.equals(refund.getRefundNo())
                        ? Optional.of(refund) : Optional.empty();
            }

            @Override
            public List<RefundPO> listByOrderNo(String orderNo, String userId) {
                return refund != null && "u-alice".equals(userId) ? List.of(refund) : List.of();
            }
        });
        return new RefundTools(orderService, refundService);
    }

    /**
     * ★ 站 66：带发票服务的退款查询工具。
     *
     * <p>「发票」关键词落在 after_sale 工具组，但用户可能拿订单号去问退款工具
     * ⇒ 发票申请的状态也必须在那份输出里（站 60 的「模型选哪个查询工具都拿得到」）。</p>
     */
    private static RefundTools refundToolsWithInvoice(RefundPO refund, InvoiceRequestDO invoice) {
        OrderService orderService = new OrderService((orderNo, uid) ->
                Optional.of(order(orderNo, uid, "PAID", null)));
        RefundService refundService = new RefundService(new RefundService.RefundQuery() {
            @Override
            public Optional<RefundPO> findByRefundNo(String refundNo, String userId) {
                return refund != null && "u-alice".equals(userId) && refundNo.equals(refund.getRefundNo())
                        ? Optional.of(refund) : Optional.empty();
            }

            @Override
            public List<RefundPO> listByOrderNo(String orderNo, String userId) {
                return refund != null && "u-alice".equals(userId) ? List.of(refund) : List.of();
            }
        });
        InvoiceService invoiceService = new InvoiceService(null, new InvoiceService.InvoiceQuery() {
            @Override
            public Optional<InvoiceRequestDO> findPending(String orderNo, String userId) {
                return Optional.empty();
            }

            @Override
            public void insert(InvoiceRequestDO row) {
                // 不落库（单测不连库）
            }

            @Override
            public List<InvoiceRequestDO> listByOrder(String orderNo, String userId) {
                return invoice != null && "u-alice".equals(userId) ? List.of(invoice) : List.of();
            }
        });
        return new RefundTools(orderService, refundService, invoiceService);
    }

    private static RefundPO refund(String status) {
        RefundPO po = new RefundPO();
        po.setRefundNo("RF202611250001");
        po.setOrderNo("SO202611250002");
        po.setUserId("u-alice");
        po.setAmount(new BigDecimal("89.50"));
        po.setReason("拍错型号");
        po.setStatus(status);
        po.setCreateTime(LocalDateTime.now().minusDays(1));
        return po;
    }

    @Test
    @DisplayName("站14-17：退款状态 —— 「审核通过」不得说成「已退款」，更不得承诺到账")
    void refundStatusDoesNotOverpromise() {
        RefundTools tools = refundToolsFor(refund("APPROVED"));

        String out = tools.queryRefundStatus(null, "RF202611250001", ctx("u-alice"));

        assertTrue(out.contains("审核已通过"), "实际: " + out);
        assertFalse(out.contains("已退款"), "★ 审核通过 ≠ 已退款，实际: " + out);
        assertTrue(out.contains("资金尚未到账"), "必须明说还没到账，实际: " + out);
        assertFalse(out.contains("3 个工作日"), "到账时间由政策工具回答，不在这里承诺");
    }

    @Test
    @DisplayName("站14-18：退款查询 —— 两个标识都不给要拒绝并说明怎么改")
    void refundRequiresOneIdentifier() {
        RefundTools tools = refundToolsFor(refund("APPLYING"));

        String out = tools.queryRefundStatus(null, null, ctx("u-alice"));

        assertTrue(out.contains("参数不合法") && out.contains("至少要提供一个"),
                "框架表达不了「二选一必填」，只能在工具层校验，实际: " + out);
    }

    @Test
    @DisplayName("站14-19：退款查询 —— 订单名下没有退款单时如实说，并建议人工")
    void noRefundRecordIsHonest() {
        RefundTools tools = refundToolsFor(null);

        String out = tools.queryRefundStatus("SO202611250002", null, ctx("u-alice"));

        assertTrue(out.contains("没有退款申请"), "实际: " + out);
        assertTrue(out.contains("人工"), "没有退款单时不能假装能办理，要指向人工");
    }

    @Test
    @DisplayName("站66-08：退款查询的输出里也要带发票申请状态与复核意见（用户问发票批了吗）")
    void refundQueryAlsoShowsInvoiceRequests() {
        InvoiceRequestDO invoice = new InvoiceRequestDO();
        invoice.setId(3L);
        invoice.setInvoiceNo("IV20261220001");
        invoice.setOrderNo("SO202611250002");
        invoice.setUserId("u-alice");
        invoice.setInvoiceTitle("杭州某某科技有限公司");
        invoice.setStatus(InvoiceService.STATUS_APPROVED);
        invoice.setApproveNote("同意开票");
        invoice.setApproveTime(LocalDateTime.now());
        invoice.setCreateTime(LocalDateTime.now().minusDays(1));

        RefundTools tools = refundToolsWithInvoice(refund("APPLYING"), invoice);

        String out = tools.queryRefundStatus("SO202611250002", null, ctx("u-alice"));

        assertTrue(out.contains("IV20261220001"), "★ 输出里要有发票申请单号：" + out);
        assertTrue(out.contains("复核已通过"), "★ 发票的审批状态要能看到：" + out);
        assertTrue(out.contains("同意开票"), "★ 复核意见要能看到：" + out);
        assertTrue(out.contains("杭州某某科技有限公司"), "发票抬头要能看到：" + out);
    }

    // ================= 政策检索 =================

    /**
     * ★ 站 22：政策工具的检索层换成了【混合检索】（向量路 + 关键词路，RRF 融合），
     * 工具不再自己调关键词服务 ⇒ 这里给一个假的检索端口。
     */
    private static KnowledgeTools knowledgeToolsWith(RagChunk hit) {
        PolicySearch search = (query, topK) -> hit == null ? List.of() : List.of(hit);
        return new KnowledgeTools(search);
    }

    private static RagChunk policy() {
        return new RagChunk("kb-refund-arrival", "c0", "退款到账时间", "退款",
                "after-sales-policy.md", "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。",
                0.82, "向量", null);
    }

    @Test
    @DisplayName("站14-20：政策检索 —— 命中要带来源（模型才能说「依据平台规则」）")
    void policyHitCarriesSource() {
        KnowledgeTools tools = knowledgeToolsWith(policy());

        String out = tools.searchPolicy("到账", null, null);

        assertTrue(out.contains("退款到账时间"), "实际: " + out);
        assertTrue(out.contains("after-sales-policy.md"), "必须带来源文件，实际: " + out);
    }

    @Test
    @DisplayName("站14-21：政策检索 —— 查不到就说查不到，不许模型凭印象答规则")
    void policyMissIsHonest() {
        KnowledgeTools tools = knowledgeToolsWith(null);

        String out = tools.searchPolicy("七天", null, null);

        assertTrue(out.contains("未检索到"), "实际: " + out);
        assertTrue(out.contains("不要凭印象"), "规则类问题最忌讳编造，必须显式禁止");
    }

    @Test
    @DisplayName("站14-22：政策检索 —— query 与 category 同时为空要拒绝（那不叫检索）")
    void policyRequiresKeywordOrCategory() {
        KnowledgeTools tools = knowledgeToolsWith(policy());

        String out = tools.searchPolicy(null, null, null);

        assertTrue(out.contains("至少要提供一个"), "实际: " + out);
    }
}
