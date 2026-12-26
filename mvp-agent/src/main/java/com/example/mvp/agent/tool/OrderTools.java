package com.example.mvp.agent.tool;

import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.core.exception.AbstractException;
import com.example.mvp.business.order.OrderService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 业务工具 —— <b>订单</b>（站 14：补齐「我的订单列表」）。
 *
 * <p><b>站 2 的边界判定（没变）</b>：框架<b>直接给</b>了整套工具机制 ——
 * {@code @Tool} / {@code @ToolParam} 注解、参数 Schema 自动生成、
 * {@code Toolkit.registerTool(Object)} 反射注册、{@code ToolResultBlock} 包装、
 * 甚至「模型返回 tool_call → 框架执行 → 结果回灌 → 模型再推理」这条 ReAct 闭环。
 * <b>我们只写业务逻辑本身。</b></p>
 *
 * <h3>★ 站 11：身份从 {@code RuntimeContext} 来，不从参数来</h3>
 * <p>改造前工具签名里<b>只有订单号</b>，于是「查谁的订单」这个问题根本没有答案：
 * 任何登录用户报出别人的订单号都能查到别人的订单。
 * 现在签名多一个 {@link RuntimeContext}（框架在执行工具时注入），
 * 工具从里面取 {@code userId} 并交给 {@link OrderService} 做数据范围过滤。</p>
 *
 * <p><b>⚠️ 两条纪律</b>：</p>
 * <ul>
 *   <li><b>身份绝不能从模型给的参数里来</b> —— 模型是被用户话术影响的，
 *       让它填 userId 等于让用户自己填；</li>
 *   <li><b>拿不到身份就拒绝查询</b>（fail-closed），绝不退化成「不带范围的全表查」。</li>
 * </ul>
 *
 * <h3>★ 站 14：入参校验与工具描述</h3>
 * <ul>
 *   <li>格式与取值校验在 {@link ToolParamValidator}（第二层），业务规则在 service（第三层）；
 *       框架自动生成的 schema 只管 type + required（第一层）。</li>
 *   <li><b>描述里写清「什么时候调用」</b> —— 这是模型选不选对工具的主要依据
 *       （对照生产级客服系统：它每条描述都带「当用户询问…时调用」）。</li>
 *   <li><b>可选参数必须显式 {@code required = false}</b>：
 *       {@code @ToolParam.required()} 的默认值是 {@code true}（实测），
 *       漏写的话模型省略该参数就会被框架驳回。</li>
 * </ul>
 */
public class OrderTools {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final OrderService orderService;

    /**
     * ★ 站 60：售后申请查询（<b>可选</b>；没有就不带这段）。
     *
     * <p><b>为什么订单查询要顺带返回售后申请进度</b>：真机上模型被问
     * 「订单 X 的退货申请批了吗」时，<b>只会调 {@code query_order_status}</b>
     * （问句里「订单」最显眼），压根不会串联到申请查询工具 ⇒
     * 模型只看订单状态就作答 ⇒ <b>把「有申请」说成「没有申请」</b>（幻觉）。
     * <br>⇒ 让<b>最可能被调用的那条路</b>把答案给足，就不依赖模型会不会串联工具。</p>
     */
    private com.example.mvp.business.aftersale.AfterSaleService afterSaleService;

    /**
     * ★ 站 66：发票服务（可选）——
     *
     * <p>★ <b>为什么订单查询也要带发票申请</b>：真机实测里，模型问「我的订单 SO… 的发票申请批了吗」
     * 走的是 <b>{@code query_order_status}</b>（它带了订单号），<b>不是</b>退款查询工具
     * ⇒ 只在退款查询工具里带发票，模型照样查不到。
     * ⇒ 站 60 的纪律（「模型选哪个查询工具都拿得到」）在这里要补齐第三条线。</p>
     */
    private com.example.mvp.business.invoice.InvoiceService invoiceService;

    /** 装配用：注入售后申请查询（可选）。 */
    public void setAfterSaleService(com.example.mvp.business.aftersale.AfterSaleService afterSaleService) {
        this.afterSaleService = afterSaleService;
    }

    /** ★ 站 66：注入发票服务（可选；没有数据源时工具走降级路径）。 */
    public void setInvoiceService(com.example.mvp.business.invoice.InvoiceService invoiceService) {
        this.invoiceService = invoiceService;
    }

    /**
     * 构造。
     *
     * @param orderService 订单服务；<b>允许为 null</b> ——
     *                       表示「数据库未配置」，此时工具会返回明确说明而不是编造数据。
     */
    public OrderTools(OrderService orderService) {
        this.orderService = orderService;
    }

    /**
     * 查询订单状态。
     *
     * @param orderId 订单号
     * @param context 运行时上下文（框架注入）—— <b>userId 只能从这里取</b>
     * @return 订单状态描述
     */
    @Tool(
            name = "query_order_status",
            description = "根据订单号查询订单的当前状态、金额、商品与物流单号。"
                    + "当用户询问订单进度、金额、或想查物流时，先调用本工具。"
                    + "订单号形如 SO202611250001（SO 开头 + 12~20 位数字或大写字母）。"
                    + "只返回事实状态，不承诺送达时间。")
    public String queryOrderStatus(
            @ToolParam(name = "orderId", description = "订单号，形如 SO202611250001") String orderId,
            RuntimeContext context) {

        String orderNo;
        try {
            orderNo = ToolParamValidator.requireOrderNo(orderId);
        } catch (AbstractException e) {
            // 参数不合法：把「怎么改」原样回灌给模型（框架会把它作为 tool_result 交给模型）
            return "参数不合法：" + e.getMessage();
        }

        if (orderService == null) {
            // ⚠️ 降级路径：数据库没配（如本地只跑 demo）。
            //    【不编造状态】—— 明确说查不到，比给一个假状态安全得多。
            return "订单 " + orderNo + "：当前未接入订单数据源，无法查询真实状态。"
                    + "请提示用户稍后再试，或联系人工处理。";
        }

        // ★ 站 11：身份只能来自 RuntimeContext；拿不到就拒绝（fail-closed）
        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，暂不能查询订单。请提示用户重新登录后再试。";
        }

        try {
            // ★ 数据范围在 Service 里：按 (orderNo, userId) 一起过滤
            OrderPO order = orderService.queryByOrderNo(orderNo, userId);
            StringBuilder sb = new StringBuilder();
            sb.append("订单 ").append(order.getOrderNo())
                    .append(" 当前状态：").append(orderService.describeStatus(order));
            if (order.getItemName() != null && !order.getItemName().isBlank()) {
                sb.append("；商品：").append(order.getItemName());
            }
            if (order.getAmount() != null) {
                sb.append("；金额：").append(order.getAmount()).append(" 元");
            }
            if (order.getShippingNo() != null && !order.getShippingNo().isBlank()) {
                sb.append("；物流单号：").append(order.getShippingNo());
            }
            if (order.getCreateTime() != null) {
                sb.append("；下单时间：").append(order.getCreateTime().format(TIME));
            }
            // ★ 站 60：顺带带上该订单的售后申请进度（模型最常走这条路 ⇒ 答案就在手边）
            appendAfterSaleRequests(sb, order.getOrderNo(), userId);
            // ★ 站 66：发票申请也带上一份（模型可能只走订单查询这条路）
            appendInvoiceRequests(sb, order.getOrderNo(), userId);
            // ⚠️ 收货电话【不】在这里加 —— 出站脱敏由 RedactionMiddleware 统一处理。
            //    在这里脱敏会与中间件脱敏叠加，且审计留痕会记下未脱敏的原文。
            return sb.toString();
        } catch (AbstractException e) {
            // 业务异常（订单不存在 / 不属于该用户 / 数据库不可用）—— 把 message 带回给模型，
            // 让它能对用户说人话，而不是抛栈。
            // ⚠️ 「订单不存在」已经涵盖了「存在但不是你的」—— 不泄露订单是否存在。
            return "查询失败：" + e.getMessage();
        }
    }

    /**
     * ★ 站 14：列出当前用户自己的订单。
     *
     * @param status  订单状态（可空；不填表示全部状态）
     * @param limit   最多返回几条（可空；默认 10，上限 20）
     * @param context 运行时上下文（框架注入）
     * @return 订单摘要列表
     */
    /**
     * ★ 站 60：把该订单的售后申请（退货 / 换货）状态接在订单状态后面。
     *
     * <p>没有申请 ⇒ <b>什么都不加</b>（不要写「暂无申请」——
     * 那会让模型把「没查到」说成「确定没有」）。</p>
     */
    /**
     * ★ 站 66：把该订单的<b>发票申请</b>状态接在订单信息后面。
     *
     * <p>没有申请 ⇒ <b>什么都不加</b>（不写「暂无申请」——
     * 那会让模型把「没查到」说成「确定没有」；站 60 定下的口径）。</p>
     */
    private void appendInvoiceRequests(StringBuilder sb, String orderNo, String userId) {
        if (invoiceService == null) {
            return;
        }
        try {
            java.util.List<com.example.mvp.business.entity.InvoiceRequestDO> requests =
                    invoiceService.listByOrder(orderNo, userId);
            if (requests == null || requests.isEmpty()) {
                return;
            }
            sb.append("\n该订单另有发票申请 ").append(requests.size()).append(" 笔：");
            for (int i = 0; i < requests.size(); i++) {
                if (i > 0) {
                    sb.append('、');
                }
                sb.append(invoiceService.describeRequest(requests.get(i)));
            }
        } catch (RuntimeException e) {
            // 查不到发票申请不该让「订单查询」整个查不出来 ⇒ 降级为不追加
        }
    }

    private void appendAfterSaleRequests(StringBuilder sb, String orderNo, String userId) {
        if (afterSaleService == null) {
            return;
        }
        try {
            java.util.List<com.example.mvp.business.entity.AfterSaleRequestDO> requests =
                    afterSaleService.listByOrder(orderNo, userId);
            if (requests == null || requests.isEmpty()) {
                return;
            }
            sb.append("；售后申请：").append(requests.size()).append(" 笔（");
            for (int i = 0; i < requests.size(); i++) {
                if (i > 0) {
                    sb.append('、');
                }
                sb.append(afterSaleService.describeRequest(requests.get(i)));
            }
            sb.append('）');
        } catch (RuntimeException e) {
            // 查不到申请不该让「订单状态」整个查不出来 ⇒ 降级为不追加
        }
    }

    @Tool(
            name = "list_my_orders",
            description = "列出当前用户自己的订单（可按状态筛选，按下单时间倒序）。"
                    + "当用户说「我的订单」「我买的东西」「我有哪些订单」，或没有提供订单号时调用。"
                    + "返回订单号、状态、金额、商品与下单时间；不返回收货电话。"
                    + "status 可选值：PENDING_PAYMENT / PAID / SHIPPED / COMPLETED / REFUNDED，不填表示全部。")
    public String listMyOrders(
            @ToolParam(name = "status", description = "订单状态，可空；不填表示全部状态", required = false)
            String status,
            @ToolParam(name = "limit", description = "最多返回几条，可空；默认 10，上限 20", required = false)
            Integer limit,
            RuntimeContext context) {

        String safeStatus;
        int safeLimit;
        try {
            safeStatus = ToolParamValidator.optionalOrderStatus(status);
            safeLimit = ToolParamValidator.clampLimit(limit, 10, 1, 20);
        } catch (AbstractException e) {
            return "参数不合法：" + e.getMessage();
        }

        if (orderService == null) {
            return "当前未接入订单数据源，无法查询订单列表。请提示用户稍后再试，或联系人工处理。";
        }

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，暂不能查询订单。请提示用户重新登录后再试。";
        }

        try {
            List<OrderPO> orders = orderService.listMyOrders(userId, safeStatus, safeLimit);
            if (orders.isEmpty()) {
                // 「没有订单」是正常业务状态，不是错误 —— 不要说成「查询失败」
                return safeStatus == null
                        ? "您名下暂无订单。"
                        : "您名下没有状态为 " + safeStatus + " 的订单。";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("您共有 ").append(orders.size()).append(" 笔订单（按下单时间倒序）：\n");
            for (OrderPO order : orders) {
                sb.append("- ").append(order.getOrderNo())
                        .append("：").append(orderService.describeStatus(order));
                if (order.getItemName() != null && !order.getItemName().isBlank()) {
                    sb.append("；商品：").append(order.getItemName());
                }
                if (order.getAmount() != null) {
                    sb.append("；金额：").append(order.getAmount()).append(" 元");
                }
                if (order.getCreateTime() != null) {
                    sb.append("；下单时间：").append(order.getCreateTime().format(TIME));
                }
                sb.append('\n');
            }
            // ⚠️ 刻意不返回收货电话（工具结果会进模型上下文，脱敏中间件只管出站）
            return sb.toString().trim();
        } catch (AbstractException e) {
            return "查询失败：" + e.getMessage();
        }
    }
}
