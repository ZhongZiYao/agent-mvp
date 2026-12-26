package com.example.mvp.agent.tool;

import com.example.mvp.business.entity.UrgeRequestDO;
import com.example.mvp.core.exception.AbstractException;
import com.example.mvp.business.order.OrderActionService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * 订单动作工具组（站 51，对齐生产级客服系统的 {@code OrderTools} 的写动作部分）。
 *
 * <p><b>这三个工具与 {@code OrderTools}（只读）分开放</b>，理由和
 * {@code LogisticsTools} 一样：「查」与「办」是两个业务面，描述各自独立，
 * 模型选工具时不容易混；将来按组收窄工具面也不用再拆。</p>
 *
 * <h3>⚠️ 一条纪律贯穿本类：<b>只在本平台改状态 / 登记记录，不触发任何外部渠道</b></h3>
 * <ul>
 *   <li>改地址 ⇒ 不通知仓库、不改快递单；</li>
 *   <li>取消订单 ⇒ 不调用支付渠道做退款，<b>不承诺到账</b>；</li>
 *   <li>催发货 ⇒ 只登记请求，<b>不改订单状态、不承诺发货时间</b>。</li>
 * </ul>
 * <p>「受理 ≠ 获批 ≠ 到账」—— 这句话要同时出现在<b>描述</b>（给模型看）
 * 与<b>返回文案</b>（模型照着复述给用户）里，只写一处不够。</p>
 */
public class OrderActionTools {

    private final OrderActionService orderActionService;

    /**
     * 构造。
     *
     * @param orderActionService 订单动作服务；<b>允许为 null</b> ——
     *                          表示「数据库未配置」，此时工具会明确说明而不是假装成功。
     */
    public OrderActionTools(OrderActionService orderActionService) {
        this.orderActionService = orderActionService;
    }

    /**
     * 售中改收货地址（写）。
     *
     * @param orderNo    订单号
     * @param newAddress 新的完整收货地址
     * @param context    运行时上下文（框架注入）
     * @return 结果描述
     */
    @Tool(
            name = "modify_address",
            description = "修改订单的收货地址（售中写操作，会改变订单记录）。"
                    + "当用户说「这个订单地址写错了」「帮我改收货地址」「要换个地址」时调用。"
                    + "orderNo 形如 SO202611250001；newAddress 填完整的新收货地址（省市区 + 详细地址）。"
                    + "⚠️ 仅售中（未发货：待付款 / 已付款）的订单可改，已发货、已完成、已退款的订单会被拒绝。"
                    + "⚠️ 改完只是本平台的订单记录：不会通知仓库、不会更改快递单 —— "
                    + "若该单已安排发货，请提示用户转人工与仓库确认，不要说「仓库会按新地址发」。")
    public String modifyAddress(
            @ToolParam(name = "orderNo", description = "订单号，形如 SO202611250001")
            String orderNo,
            @ToolParam(name = "newAddress", description = "新的完整收货地址")
            String newAddress,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，暂不能修改收货地址。请提示用户重新登录后再试。";
        }
        if (orderActionService == null) {
            return "当前未接入订单数据源，无法修改收货地址。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeOrderNo = ToolParamValidator.requireOrderNo(orderNo);
            String safeAddress = ToolParamValidator.requireText(newAddress, "新收货地址", 256);
            try {
                orderActionService.modifyAddress(safeOrderNo, userId, safeAddress);
            } catch (AbstractException e) {
                return "未修改：" + e.getMessage();
            }
            return "订单 " + safeOrderNo + " 的收货地址已在本平台更新为「" + safeAddress + "」。"
                    + "⚠️ 本次只更新了平台上的订单记录：没有通知仓库、没有更改快递单；"
                    + "若该单已安排发货，请转人工与仓库确认。";
        } catch (AbstractException e) {
            return "参数不合法：" + e.getMessage();
        }
    }

    /**
     * 售中取消订单（写）。
     *
     * @param orderNo 订单号
     * @param reason  取消原因（可选）
     * @param context 运行时上下文（框架注入）
     * @return 结果描述
     */
    @Tool(
            name = "cancel_order",
            description = "取消订单（售中写操作，会改变订单状态）。"
                    + "当用户明确说「这个订单不要了」「帮我取消订单」「不想要了」时调用。"
                    + "orderNo 形如 SO202611250001；reason 可选，填用户自己说的取消原因。"
                    + "⚠️ 仅未发货（待付款 / 已付款）的订单可取消，已发货、已完成的订单会被拒绝。"
                    + "⚠️ 本工具只把订单在本平台置为已取消，【不调用任何支付渠道做退款】："
                    + "已支付金额如何退回需要另行核实，请勿向用户承诺到账或到账时间。")
    public String cancelOrder(
            @ToolParam(name = "orderNo", description = "订单号，形如 SO202611250001")
            String orderNo,
            @ToolParam(name = "reason", description = "取消原因（可选），填用户自己的说法，如「拍错了」", required = false)
            String reason,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，暂不能取消订单。请提示用户重新登录后再试。";
        }
        if (orderActionService == null) {
            return "当前未接入订单数据源，无法取消订单。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeOrderNo = ToolParamValidator.requireOrderNo(orderNo);
            try {
                orderActionService.cancelOrder(safeOrderNo, userId, reason);
            } catch (AbstractException e) {
                return "未取消：" + e.getMessage();
            }
            StringBuilder sb = new StringBuilder();
            sb.append("订单 ").append(safeOrderNo).append(" 已在本平台置为已取消");
            if (reason != null && !reason.isBlank()) {
                sb.append("（用户给出的原因：").append(reason.trim()).append("）");
            }
            sb.append("。⚠️ 本工具只改了平台上的订单状态，没有调用任何支付渠道做退款：")
                    .append("已支付金额如何退回需另行核实，请勿承诺到账或到账时间。");
            return sb.toString();
        } catch (AbstractException e) {
            return "参数不合法：" + e.getMessage();
        }
    }

    /**
     * 登记催发货请求（只登记，不改订单状态）。
     *
     * @param orderNo 订单号
     * @param context 运行时上下文（框架注入）
     * @return 结果描述
     */
    @Tool(
            name = "urge_shipment",
            description = "★ 当用户催「怎么还不发货」「能不能快点发」「催一下发货」时，"
                    + "调用本工具登记催发货请求（只登记，不会改变订单状态）。"
                    + "orderNo 形如 SO202611250001。"
                    + "⚠️ 仅未发货（待付款 / 已付款）的订单可催，已发货的订单无需再催。"
                    + "⚠️ 本工具只是登记请求供运营跟进：不会改变订单状态，也不会承诺发货时间 —— "
                    + "请勿向用户给出「今天/明天就能发」这类说法。")
    public String urgeShipment(
            @ToolParam(name = "orderNo", description = "订单号，形如 SO202611250001")
            String orderNo,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，暂不能登记催发货请求。请提示用户重新登录后再试。";
        }
        if (orderActionService == null) {
            return "当前未接入订单数据源，无法登记催发货请求。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeOrderNo = ToolParamValidator.requireOrderNo(orderNo);
            UrgeRequestDO urge;
            try {
                urge = orderActionService.urgeShipment(safeOrderNo, userId);
            } catch (AbstractException e) {
                return "未登记：" + e.getMessage();
            }
            return "已登记催发货请求：单号 " + urge.getUrgeNo() + "，订单 " + urge.getOrderNo()
                    + "，状态 " + urge.getStatus()
                    + "（供运营跟进；订单状态未改变，本工具也不承诺发货时间）";
        } catch (AbstractException e) {
            return "参数不合法：" + e.getMessage();
        }
    }
}
