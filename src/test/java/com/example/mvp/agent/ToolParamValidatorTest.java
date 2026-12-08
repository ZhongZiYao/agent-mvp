package com.example.mvp.agent;

import com.example.mvp.exception.ClientException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 14：<b>工具入参第二层校验</b>的单测。
 *
 * <p><b>为什么这层必须有测试</b>：框架自动生成的 schema 只管 {@code type} + {@code required}，
 * 取值错了它管不着；而这层的错误信息会<b>回灌给模型</b>，
 * 措辞写不好（只说「查询失败」）模型就只会道歉、不会改参数重试。</p>
 */
class ToolParamValidatorTest {

    @Test
    @DisplayName("站14-01：订单号格式 —— 合法放行、非法拒绝，且错误信息要能自纠")
    void orderNoFormat() {
        assertEquals("SO202611250001", ToolParamValidator.requireOrderNo("SO202611250001"));
        assertEquals("SO202611250001", ToolParamValidator.requireOrderNo("  SO202611250001  "),
                "首尾空白要先去掉（模型经常多带空格）");

        ClientException e = assertThrows(ClientException.class,
                () -> ToolParamValidator.requireOrderNo("202611250001"));
        assertTrue(e.getMessage().contains("SO202611250001"),
                "错误信息必须给出正确样例，模型才知道怎么改，实际: " + e.getMessage());
        assertTrue(e.getMessage().contains("202611250001"), "也要带上用户给的原值");

        assertThrows(ClientException.class, () -> ToolParamValidator.requireOrderNo(null));
        assertThrows(ClientException.class, () -> ToolParamValidator.requireOrderNo("  "));
    }

    @Test
    @DisplayName("站14-02：退款单号格式")
    void refundNoFormat() {
        assertEquals("RF202611250001", ToolParamValidator.requireRefundNo("RF202611250001"));
        assertThrows(ClientException.class, () -> ToolParamValidator.requireRefundNo("SO202611250001"),
                "订单号与退款单号不能混");
        assertThrows(ClientException.class, () -> ToolParamValidator.requireRefundNo(""));
    }

    @Test
    @DisplayName("站14-03：订单状态 —— 空表示不限，非法值要列出可选值")
    void optionalOrderStatus() {
        assertNull(ToolParamValidator.optionalOrderStatus(null), "不填表示不限状态");
        assertNull(ToolParamValidator.optionalOrderStatus("  "));
        assertEquals("SHIPPED", ToolParamValidator.optionalOrderStatus("shipped"),
                "大小写不敏感（模型常给小写）");

        ClientException e = assertThrows(ClientException.class,
                () -> ToolParamValidator.optionalOrderStatus("已发货"));
        assertTrue(e.getMessage().contains("PENDING_PAYMENT"),
                "错误信息必须列出可选值，实际: " + e.getMessage());
    }

    @Test
    @DisplayName("站14-04：政策分类枚举")
    void optionalCategory() {
        assertEquals("退款", ToolParamValidator.optionalCategory("退款"));
        assertNull(ToolParamValidator.optionalCategory(null));
        assertThrows(ClientException.class, () -> ToolParamValidator.optionalCategory("售后"),
                "不在枚举里的分类必须拒绝，不能当关键词糊过去");
    }

    @Test
    @DisplayName("站14-05：条数 —— 缺省 + 钳制（不拒绝）")
    void clampLimit() {
        assertEquals(10, ToolParamValidator.clampLimit(null, 10, 1, 20), "缺省用默认值");
        assertEquals(1, ToolParamValidator.clampLimit(0, 10, 1, 20), "0 钳到下限");
        assertEquals(1, ToolParamValidator.clampLimit(-5, 10, 1, 20), "负数钳到下限");
        assertEquals(20, ToolParamValidator.clampLimit(999, 10, 1, 20), "超限钳到上限");
        assertEquals(5, ToolParamValidator.clampLimit(5, 10, 1, 20), "区间内原样保留");
    }

    @Test
    @DisplayName("站14-06：文本 —— 必填 + 超长截断（不拒绝）")
    void requireText() {
        assertEquals("退款", ToolParamValidator.requireText(" 退款 ", "关键词", 20));
        assertThrows(ClientException.class, () -> ToolParamValidator.requireText(" ", "关键词", 20));

        String long1 = "x".repeat(50);
        assertEquals(20, ToolParamValidator.requireText(long1, "关键词", 20).length(),
                "超长截断而不是拒绝 —— 用户原话可能很长");
    }
}
