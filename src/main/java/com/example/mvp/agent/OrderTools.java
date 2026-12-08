package com.example.mvp.agent;

import com.example.mvp.dao.entity.OrderPO;
import com.example.mvp.exception.AbstractException;
import com.example.mvp.service.OrderService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * 业务工具 —— <b>查订单状态</b>。
 *
 * <p><b>站 2 的边界判定（没变）</b>：框架<b>直接给</b>了整套工具机制 ——
 * {@code @Tool} / {@code @ToolParam} 注解、参数 Schema 自动生成、
 * {@code Toolkit.registerTool(Object)} 反射注册、{@code ToolResultBlock} 包装、
 * 甚至「模型返回 tool_call → 框架执行 → 结果回灌 → 模型再推理」这条 ReAct 闭环。
 * <b>我们只写业务逻辑本身。</b></p>
 *
 * <h3>★ 站 7：从「假数据」到「查真表」</h3>
 * <p>改造前，这个工具按<b>订单号末位</b>判断状态
 * （{@code endsWith("1")} ⇒ 已发货、{@code endsWith("2")} ⇒ 已退款）——
 * 那是纯假数据，只是为了让 ReAct 闭环能跑起来。</p>
 *
 * <p>现在它<b>真的查 {@code cs_order} 表</b>（通过 {@link OrderService}）。
 * <b>「查真表」这件事的三个要点</b>：</p>
 * <ol>
 *   <li><b>业务规则不在工具里</b>：状态翻译在 {@code OrderService#describeStatus}，
 *       工具只负责「调服务 → 拼一句话」。</li>
 *   <li><b>失败要带正确语义</b>：订单不存在是<b>客户端错误</b>（4xx），
 *       数据库没配好是<b>服务端错误</b>（5xx）——
 *       <b>两者的监控含义完全不同</b>，不能都当成「查询失败」。</li>
 *   <li><b>降级要有，但不能骗人</b>：没有数据库时工具返回一句明确的说明，
 *       <b>而不是编一个状态出来</b> ——
 *       假数据时代「按末位猜」是可以接受的（那本来就是 demo），
 *       <b>接了真表之后再编就是数据造假</b>。</li>
 * </ol>
 *
 * <h3>★ 站 11：身份从 {@code RuntimeContext} 来，不从参数来</h3>
 * <p>改造前工具签名里<b>只有订单号</b>，于是「查谁的订单」这个问题根本没有答案：
 * 任何登录用户报出别人的订单号都能查到别人的订单。</p>
 *
 * <p>现在签名多一个 {@link RuntimeContext}（框架在执行工具时注入，
 * 与 {@code agent.call(msg, contextFor(userId, sessionId))} 是同一个对象），
 * 工具从里面取 {@code userId} 并交给 {@link OrderService} 做数据范围过滤。</p>
 *
 * <p><b>⚠️ 两条纪律</b>：</p>
 * <ul>
 *   <li><b>身份绝不能从模型给的参数里来</b> —— 模型是被用户话术影响的，
 *       让它填 userId 等于让用户自己填；</li>
 *   <li><b>拿不到身份就拒绝查询</b>（fail-closed），绝不退化成「不带范围的全表查」。</li>
 * </ul>
 */
public class OrderTools {

    private final OrderService orderService;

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
            description = "根据订单号查询订单的当前状态（待付款/已付款/已发货/已完成/已退款）")
    public String queryOrderStatus(
            @ToolParam(name = "orderId", description = "订单号，形如 SO202611250001") String orderId,
            RuntimeContext context) {

        if (orderId == null || orderId.isBlank()) {
            return "订单号为空，无法查询";
        }

        if (orderService == null) {
            // ⚠️ 降级路径：数据库没配（如本地只跑 demo）。
            //    【不编造状态】—— 明确说查不到，比给一个假状态安全得多。
            return "订单 " + orderId.trim() + "：当前未接入订单数据源，无法查询真实状态。"
                    + "请提示用户稍后再试，或转人工处理。";
        }

        // ★ 站 11：身份只能来自 RuntimeContext；拿不到就拒绝（fail-closed）
        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，暂不能查询订单。请提示用户重新登录后再试。";
        }

        try {
            // ★ 数据范围在 Service 里：按 (orderNo, userId) 一起过滤
            OrderPO order = orderService.queryByOrderNo(orderId, userId);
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
}
