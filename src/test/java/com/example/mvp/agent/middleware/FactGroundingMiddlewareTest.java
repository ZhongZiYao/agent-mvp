package com.example.mvp.agent.middleware;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.middleware.AgentInput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 14：<b>数字接地校验（grounding check）</b>的用例。
 *
 * <h3>它防的是什么</h3>
 * <p>【实测，站 17】问「我的订单有哪些」，模型输出：</p>
 * <pre>
 * - SO2026120888471A03：已完成，0.00 元，显示器支架
 * </pre>
 * <p>而库里真值是 <b>299.00</b> ⇒ <b>工具返回的是对的，是模型把数字抄错了</b>。
 * 本类把这种错误在出网前改回真值。</p>
 *
 * <h3>为什么这些用例都直接驱动中间件</h3>
 * <p>治理件的语义是「给它一条事件流，看它吐出什么」，
 * 直接灌事件流能覆盖框架很难构造出来的边界
 * （工具输出被切成多片、来源是退款工具、订单号含字母…）。
 * 端到端那条路（真实 Agent + 工具调用）由
 * {@code GovernanceSemanticsTest} 与站 17 的真机验收兜底。</p>
 */
class FactGroundingMiddlewareTest {

    /** 站 17 实测到的真实单号（尾段含字母）。 */
    private static final String ORDER_WITH_LETTERS = "SO2026120888471A03";

    /** 工具返回的真值。 */
    private static final String TRUTH = "299.00";

    /** 模型抄错后的金额。 */
    private static final String WRONG = "0.00";

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("u1-s").build();
    }

    /** 直接驱动中间件：把给定事件流灌进去，看它吐出什么。 */
    private static List<AgentEvent> drive(FactGroundingMiddleware middleware, List<AgentEvent> events) {
        AgentInput input = new AgentInput(List.of());
        List<AgentEvent> out = middleware.onAgent(null, ctx(), input, ignored -> Flux.fromIterable(events))
                .collectList()
                .block();
        return out == null ? List.of() : out;
    }

    /** 工具结果事件（一段工具输出）。 */
    private static ToolResultTextDeltaEvent toolText(String toolName, String text) {
        return new ToolResultTextDeltaEvent("r1", "call_1", toolName, text);
    }

    /** 最终答复事件。 */
    private static AgentResultEvent result(Msg msg) {
        return new AgentResultEvent(msg);
    }

    /** 最终答复里的文本。 */
    private static String finalText(List<AgentEvent> events) {
        for (AgentEvent e : events) {
            if (e instanceof AgentResultEvent r && r.getResult() != null) {
                return r.getResult().getTextContent();
            }
        }
        return "";
    }

    /** 工具输出的一行（订单工具的真实形状）。 */
    private static String orderToolLine(String orderNo, String amount) {
        return "- " + orderNo + "：已完成；商品：显示器支架；金额：" + amount + " 元；下单时间：2026-12-08 10:00";
    }

    // ------------------------------------------------------------------

    @Test
    @DisplayName("站14-01：模型抄错的金额被改回工具返回的真值")
    void wrongAmountIsCorrected() {
        FactGroundingMiddleware middleware = new FactGroundingMiddleware();
        List<AgentEvent> in = List.of(
                toolText("list_my_orders", orderToolLine(ORDER_WITH_LETTERS, TRUTH)),
                result(Msg.builder().textContent(
                        "- " + ORDER_WITH_LETTERS + "：已完成，" + WRONG + " 元，显示器支架").build()));

        List<AgentEvent> out = drive(middleware, in);

        assertEquals("- " + ORDER_WITH_LETTERS + "：已完成，" + TRUTH + " 元，显示器支架", finalText(out),
                "抄错的金额必须被改回真值，实际输出: " + finalText(out));
        assertEquals(1, middleware.corrections(), "应当记一次修正");
    }

    @Test
    @DisplayName("站14-02：金额本来就对时一律不动 —— 校验器不能变成内容过滤器")
    void correctAmountIsLeftAlone() {
        FactGroundingMiddleware middleware = new FactGroundingMiddleware();
        List<AgentEvent> in = List.of(
                toolText("list_my_orders", orderToolLine(ORDER_WITH_LETTERS, TRUTH)),
                result(Msg.builder().textContent(
                        "- " + ORDER_WITH_LETTERS + "：已完成，" + TRUTH + " 元，显示器支架").build()));

        List<AgentEvent> out = drive(middleware, in);

        assertEquals("- " + ORDER_WITH_LETTERS + "：已完成，" + TRUTH + " 元，显示器支架", finalText(out));
        assertEquals(0, middleware.corrections(), "没有冲突就不该记修正");
    }

    @Test
    @DisplayName("站14-03：工具输出被切成多片时也要学到真值 —— 逐片匹配会静默失效")
    void toolOutputSplitAcrossDeltasStillLearns() {
        FactGroundingMiddleware middleware = new FactGroundingMiddleware();
        String line = orderToolLine(ORDER_WITH_LETTERS, TRUTH);
        // ★ 关键：把「订单号」与「金额」切开在两片里
        int cut = line.indexOf(TRUTH);
        List<AgentEvent> in = new ArrayList<>();
        in.add(toolText("list_my_orders", line.substring(0, cut)));
        in.add(toolText("list_my_orders", line.substring(cut)));
        in.add(result(Msg.builder().textContent(
                "- " + ORDER_WITH_LETTERS + "：已完成，" + WRONG + " 元，显示器支架").build()));

        List<AgentEvent> out = drive(middleware, in);

        assertTrue(finalText(out).contains(TRUTH),
                "工具输出跨片时也必须学到真值并完成修正，实际输出: " + finalText(out));
        assertFalse(finalText(out).contains(WRONG + " 元"), "错金额必须被换掉");
    }

    @Test
    @DisplayName("站14-04：退款工具返回的是【退款金额】—— 不得当成订单金额真值")
    void refundAmountIsNotOrderAmount() {
        FactGroundingMiddleware middleware = new FactGroundingMiddleware();
        // 退款工具的真实输出形状：订单号在括号里，金额标签是「退款金额」
        String refundLine = "- 退款单 RF202611250001（订单 " + ORDER_WITH_LETTERS
                + "）状态：已退款；退款金额：59.90 元；原因：不想要了";
        List<AgentEvent> in = List.of(
                toolText("query_refund_status", refundLine),
                result(Msg.builder().textContent(
                        "- " + ORDER_WITH_LETTERS + "：已完成，299.00 元，显示器支架").build()));

        List<AgentEvent> out = drive(middleware, in);

        assertEquals("- " + ORDER_WITH_LETTERS + "：已完成，299.00 元，显示器支架", finalText(out),
                "退款金额不是订单金额，不得改写答复（改成 59.90 比不改更糟），实际输出: " + finalText(out));
        assertEquals(0, middleware.corrections(), "不该有修正");
    }

    @Test
    @DisplayName("站14-05：没有工具输出时原样放行 —— 没有真值可比就不校验")
    void noToolOutputMeansNoCorrection() {
        FactGroundingMiddleware middleware = new FactGroundingMiddleware();
        List<AgentEvent> in = List.of(result(Msg.builder().textContent(
                "- " + ORDER_WITH_LETTERS + "：已完成，" + WRONG + " 元，显示器支架").build()));

        List<AgentEvent> out = drive(middleware, in);

        assertTrue(finalText(out).contains(WRONG), "没有真值时不得改写（fail-safe），实际输出: " + finalText(out));
        assertEquals(0, middleware.corrections());
    }

    @Test
    @DisplayName("站14-06：非订单类工具的输出不提供真值 —— 未知来源一律不信")
    void unknownToolSourceIsNotTrusted() {
        FactGroundingMiddleware middleware = new FactGroundingMiddleware();
        List<AgentEvent> in = List.of(
                toolText("query_logistics_trace", orderToolLine(ORDER_WITH_LETTERS, TRUTH)),
                result(Msg.builder().textContent(
                        "- " + ORDER_WITH_LETTERS + "：已完成，" + WRONG + " 元，显示器支架").build()));

        List<AgentEvent> out = drive(middleware, in);

        assertTrue(finalText(out).contains(WRONG), "未知来源不学真值 ⇒ 不改写，实际输出: " + finalText(out));
    }

    @Test
    @DisplayName("站14-07：修正只换正文，消息元数据（id / 结束原因）必须原样保留")
    void correctionKeepsMetadata() {
        FactGroundingMiddleware middleware = new FactGroundingMiddleware();
        Msg original = Msg.builder()
                .id("msg-42")
                .generateReason(GenerateReason.MAX_ITERATIONS)
                .textContent("- " + ORDER_WITH_LETTERS + "：已完成，" + WRONG + " 元，显示器支架")
                .build();
        List<AgentEvent> in = List.of(
                toolText("list_my_orders", orderToolLine(ORDER_WITH_LETTERS, TRUTH)),
                result(original));

        List<AgentEvent> out = drive(middleware, in);

        Msg fixed = null;
        for (AgentEvent e : out) {
            if (e instanceof AgentResultEvent r && r.getResult() != null) {
                fixed = r.getResult();
            }
        }
        assertNotNull(fixed, "应当拿到修正后的结果消息");
        assertEquals("msg-42", fixed.getId(), "消息 id 不能丢");
        assertEquals(GenerateReason.MAX_ITERATIONS, fixed.getGenerateReason(),
                "结束原因不能丢 —— 重建消息会静默退回 MODEL_STOP");
        assertTrue(fixed.getTextContent().contains(TRUTH), "正文应当已被修正");
    }

    @Test
    @DisplayName("站14-08：同一行有多笔订单时，各改各的")
    void multipleOrdersOnOneLine() {
        FactGroundingMiddleware middleware = new FactGroundingMiddleware();
        String other = "SO202611250001";
        List<AgentEvent> in = List.of(
                toolText("list_my_orders", orderToolLine(ORDER_WITH_LETTERS, TRUTH)),
                toolText("list_my_orders", orderToolLine(other, "128.00")),
                result(Msg.builder().textContent(
                        "- " + ORDER_WITH_LETTERS + "：已完成，" + WRONG + " 元，显示器支架；"
                                + "- " + other + "：已发货，0.00 元，机械键盘").build()));

        List<AgentEvent> out = drive(middleware, in);

        assertTrue(finalText(out).contains(TRUTH + " 元，显示器支架"), "第一单的金额要改对");
        assertTrue(finalText(out).contains("128.00 元，机械键盘"), "第二单的金额要改对");
        assertEquals(2, middleware.corrections(), "两处都该被修正");
    }

    @Test
    @DisplayName("站14-09：结果消息为空时原样透传 —— 校验器不得因此抛异常")
    void emptyResultMessagePassesThrough() {
        FactGroundingMiddleware middleware = new FactGroundingMiddleware();
        // 用一个结果为 null 的事件触发「拿不到最终答复」这条分支
        List<AgentEvent> in = List.of(result(null));

        List<AgentEvent> out = drive(middleware, in);

        assertEquals(1, out.size(), "事件应当原样透传");
    }

    // ------------------------------------------------------------------
    // ★ 站 52：金额真值来源扩到退款资格与价保两个工具
    // ------------------------------------------------------------------

    @Test
    @DisplayName("站52-01：退款资格工具的「可退金额上限」是订单金额 ⇒ 可作真值")
    void eligibilityToolProvidesTruth() {
        FactGroundingMiddleware mw = new FactGroundingMiddleware();
        List<AgentEvent> out = drive(mw, List.of(
                toolText("check_refund_eligibility",
                        "该订单具备退款资格：订单 SO202612150001，可退金额上限 299.00 元，退订截止 2026-12-17T10:00"),
                result(Msg.builder().content(TextBlock.builder()
                        .text("- SO202612150001：已付款；金额：0.00 元").build()).build())));

        assertEquals(1, mw.corrections(), "应修正一处金额");
        assertTrue(finalText(out).contains("299.00 元"), "金额应被改回真值：" + finalText(out));
    }

    @Test
    @DisplayName("站52-02：价保工具的「下单金额」是订单金额 ⇒ 可作真值")
    void priceProtectionToolProvidesTruth() {
        FactGroundingMiddleware mw = new FactGroundingMiddleware();
        List<AgentEvent> out = drive(mw, List.of(
                toolText("check_price_protection",
                        "订单 SO202612150002 的下单金额为 1299.00 元，商品：便携咖啡机 Air"),
                result(Msg.builder().content(TextBlock.builder()
                        .text("- SO202612150002：已发货；金额：19.00 元").build()).build())));

        assertEquals(1, mw.corrections(), "应修正一处金额");
        assertTrue(finalText(out).contains("1299.00 元"), "金额应被改回真值：" + finalText(out));
    }

    @Test
    @DisplayName("站52-03：积分不是金额 ⇒ 不作真值（混进来只会造出假真值）")
    void pointsAreNotAmounts() {
        FactGroundingMiddleware mw = new FactGroundingMiddleware();
        List<AgentEvent> out = drive(mw, List.of(
                toolText("query_points", "当前积分余额 1280 分，其中 200 分即将到期"),
                result(Msg.builder().content(TextBlock.builder()
                        .text("- SO202612150001：已付款；金额：0.00 元").build()).build())));

        assertEquals(0, mw.corrections(), "积分不该触发金额修正");
        assertTrue(finalText(out).contains("0.00 元"), "没有真值就不该改：" + finalText(out));
    }

    @Test
    @DisplayName("站52-04：退款申请登记返回的是退款金额 ⇒ 仍不作订单金额真值")
    void refundRequestAmountIsNotOrderAmount() {
        FactGroundingMiddleware mw = new FactGroundingMiddleware();
        List<AgentEvent> out = drive(mw, List.of(
                toolText("submit_refund_request",
                        "退款申请已登记：申请单号 RF20261215000123，订单 SO202612150001，金额 59.90 元，状态 APPLYING"),
                result(Msg.builder().content(TextBlock.builder()
                        .text("- SO202612150001：已付款；金额：0.00 元").build()).build())));

        assertEquals(0, mw.corrections(), "退款金额不该被当成订单金额真值");
    }
}
