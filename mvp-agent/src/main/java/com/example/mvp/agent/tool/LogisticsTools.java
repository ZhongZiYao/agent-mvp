package com.example.mvp.agent.tool;

import com.example.mvp.business.entity.LogisticsTracePO;
import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.core.exception.AbstractException;
import com.example.mvp.business.logistics.LogisticsTraceService;
import com.example.mvp.business.order.OrderService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * ★ 站 14：<b>物流</b>工具 —— 查订单的物流轨迹。
 *
 * <p><b>为什么单独一个工具类而不是塞进 {@code OrderTools}</b>：
 * 「订单」与「物流」是两个业务域（对应生产级客服系统的工具分组习惯），
 * 分开之后：① 描述各自独立、模型更容易选对；② 后续要按组收窄工具面时不用再拆。</p>
 *
 * <p><b>⚠️ 两条不编造的纪律</b>：</p>
 * <ul>
 *   <li>订单还没发货 ⇒ 如实说「暂无物流轨迹」，<b>不编节点</b>；</li>
 *   <li>轨迹里有什么说什么，<b>不承诺送达时间</b>（模型很容易顺着用户「什么时候到」编一个）。</li>
 * </ul>
 */
public class LogisticsTools {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final OrderService orderService;
    private final LogisticsTraceService traceService;

    public LogisticsTools(OrderService orderService, LogisticsTraceService traceService) {
        this.orderService = orderService;
        this.traceService = traceService;
    }

    /**
     * 查订单的物流轨迹。
     *
     * @param orderId 订单号
     * @param context 运行时上下文（框架注入）
     * @return 轨迹节点（按时间正序）
     */
    @Tool(
            name = "query_logistics_trace",
            description = "查询订单的物流轨迹（包裹到哪了）。"
                    + "当用户问「我的快递到哪了」「物流到哪一步了」时调用，必须先有订单号。"
                    + "订单号形如 SO202611250001；没有订单号时先问用户，或先用 list_my_orders 找到订单号。"
                    + "返回轨迹节点（时间/地点/描述）；订单未发货时返回「暂无轨迹」。"
                    + "只返回已发生的节点，不预测也不承诺送达时间。")
    public String queryLogisticsTrace(
            @ToolParam(name = "orderId", description = "订单号，形如 SO202611250001") String orderId,
            RuntimeContext context) {

        String orderNo;
        try {
            orderNo = ToolParamValidator.requireOrderNo(orderId);
        } catch (AbstractException e) {
            return "参数不合法：" + e.getMessage();
        }

        if (orderService == null || traceService == null) {
            return "当前未接入物流数据源，无法查询真实轨迹。请提示用户稍后再试，或联系人工处理。";
        }

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，暂不能查询物流。请提示用户重新登录后再试。";
        }

        try {
            // ① 先确认订单归属（否则「别人的订单有没有轨迹」就成了探测手段）
            OrderPO order = orderService.queryByOrderNo(orderNo, userId);

            // ② 没发货就没有轨迹 —— 如实说，不编
            if (order.getShippingNo() == null || order.getShippingNo().isBlank()) {
                return "订单 " + orderNo + " 当前状态："
                        + orderService.describeStatus(order)
                        + "；还没有物流单号，暂无物流轨迹。";
            }

            List<LogisticsTracePO> nodes = traceService.queryTrace(orderNo, userId);
            if (nodes.isEmpty()) {
                return "订单 " + orderNo + " 已有物流单号 " + order.getShippingNo()
                        + "，但暂时还查不到轨迹节点，请稍后再试。";
            }

            StringBuilder sb = new StringBuilder();
            sb.append("订单 ").append(orderNo).append("（物流单号 ")
                    .append(order.getShippingNo()).append("）的轨迹：\n");
            for (LogisticsTracePO node : nodes) {
                sb.append("- ");
                if (node.getNodeTime() != null) {
                    sb.append(node.getNodeTime().format(TIME)).append(' ');
                }
                if (node.getLocation() != null && !node.getLocation().isBlank()) {
                    sb.append('[').append(node.getLocation()).append("] ");
                }
                sb.append(node.getDescription()).append('\n');
            }
            // ⚠️ 刻意不写「预计送达」—— 那是编造的时效
            return sb.toString().trim();
        } catch (AbstractException e) {
            return "查询失败：" + e.getMessage();
        }
    }
}
