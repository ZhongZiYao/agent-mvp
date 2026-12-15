package com.example.mvp.agent.middleware;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 58：<b>出处标注剥离器</b>的纯函数测试。
 *
 * <p>三个必守的不变量：</p>
 * <ol>
 *   <li><b>只剥出处标注</b>：别的括号（「（系统提示：…）」）必须原样保留 ——
 *       那是治理件自己写给用户看的说明，剥了就等于把告警吞了；</li>
 *   <li><b>整段与流式同结果</b>：两条出口（同步看最终答复、流式看分片）必须一致，
 *       否则「审计 == 用户所见」那条契约就断了；</li>
 *   <li><b>跨片不漏</b>：标注被切在两个分片之间也必须剥掉。</li>
 * </ol>
 */
class AttributionStripperTest {

    @Test
    @DisplayName("站58-30：整段剥离 —— 各种出处标注形状都剥掉")
    void stripsAttributionShapes() {
        assertEquals("退款一般 3 个工作日到账。",
                AttributionStripper.strip("退款一般 3 个工作日到账。（来源：退款政策.md）"));
        assertEquals("退款一般 3 个工作日到账。",
                AttributionStripper.strip("退款一般 3 个工作日到账。(来源:退款政策.md)"));
        assertEquals("退款一般 3 个工作日到账。",
                AttributionStripper.strip("退款一般 3 个工作日到账。（出处：退款政策.md）"));
        assertEquals("退款一般 3 个工作日到账。",
                AttributionStripper.strip("退款一般 3 个工作日到账。（依据平台政策：退款政策.md）"));
        assertEquals("退款一般 3 个工作日到账。",
                AttributionStripper.strip("退款一般 3 个工作日到账。（参考来源：《退款到账时间》｜退款政策.md）"));
    }

    @Test
    @DisplayName("站58-31：★ 只剥出处标注 —— 别的括号必须原样保留")
    void keepsNonAttributionBrackets() {
        String notice = "您的订单已发货。（系统提示：本次处理已达到轮次上限）";
        assertEquals(notice, AttributionStripper.strip(notice),
                "治理件自己写的说明不能被剥掉（剥了等于把告警吞了）");

        String place = "收货地址在（来源地：上海）";
        assertEquals(place, AttributionStripper.strip(place),
                "「来源地」不是出处标注 —— 词根后面必须紧跟冒号才算");
    }

    @Test
    @DisplayName("站58-32：没有出处标注 ⇒ 原样返回")
    void leavesPlainTextAlone() {
        String text = "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。";
        assertEquals(text, AttributionStripper.strip(text));
    }

    @Test
    @DisplayName("站58-33：★ 流式与整段结果一致（标注被切在两片之间也不漏）")
    void streamingMatchesWholeText() {
        String text = "退款一般 3 个工作日到账（来源：退款/kb-refund-arrival.md）。后续如有问题可联系人工客服。";

        AttributionStripper.Stream stream = new AttributionStripper.Stream();
        StringBuilder released = new StringBuilder();
        for (String part : List.of(text.substring(0, 20), text.substring(20, 35), text.substring(35))) {
            released.append(stream.accept(part));
        }
        released.append(stream.flush());

        assertEquals(AttributionStripper.strip(text), released.toString(),
                "两条出口必须给出同一段文本");
        assertFalse(released.toString().contains("来源"), "出处标注应被剥掉：" + released);
        assertTrue(released.toString().contains("退款一般 3 个工作日到账"));
        assertTrue(released.toString().contains("后续如有问题可联系人工客服"));
    }

    @Test
    @DisplayName("站58-34：未闭合的出处标注在流末被整条丢掉（宁可少一句，不能留半截元信息）")
    void dropsUnclosedAttributionAtFlush() {
        AttributionStripper.Stream stream = new AttributionStripper.Stream();
        String released = stream.accept("退款一般 3 个工作日到账（来源：退款政策.md");
        released += stream.flush();

        assertFalse(released.contains("来源"), "未闭合的出处标注应被丢掉：" + released);
        assertTrue(released.startsWith("退款一般 3 个工作日到账"), "正文其余部分要保留：" + released);
    }

    @Test
    @DisplayName("站58-35：括号里的词根只写了一半 ⇒ 按住等下一片（不误放行）")
    void holdsPartialStem() {
        AttributionStripper.Stream stream = new AttributionStripper.Stream();
        String released = stream.accept("退款到账（来");

        assertTrue(released.isEmpty(), "词根没写完 ⇒ 应当按住：" + released);

        String rest = stream.accept("源：退款政策.md）后续。");
        assertFalse(rest.contains("来源"), "补全后应剥掉：" + rest);
        // ⚠️ 未闭合期间整段被按住（含标注前面的正文）⇒ 补全后正文与后缀一起出来
        assertEquals("退款到账后续。", rest);
    }
}
