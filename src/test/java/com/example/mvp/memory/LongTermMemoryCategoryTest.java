package com.example.mvp.memory;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * ★ 站 32 阶段三补：<b>记忆分类标签</b>（身份 / 偏好 / 约束）。
 *
 * <p>本类钉住<b>规则分类器</b>的行为 —— 它是裁决器（模型）的<b>兜底</b>，
 * 规则只把结果「提升」为身份、不会降级。</p>
 */
class LongTermMemoryCategoryTest {

    @Test
    @DisplayName("★ 「我叫…」⇒ 身份")
    void classifiesName() {
        assertEquals(LongTermMemoryItem.Category.IDENTITY,
                LongTermMemoryItem.classify("我叫张三"));
    }

    @Test
    @DisplayName("★ 「我的 + 身份名词」⇒ 身份")
    void classifiesMyXxx() {
        assertEquals(LongTermMemoryItem.Category.IDENTITY,
                LongTermMemoryItem.classify("以后我的收货地址默认填杭州市西湖区文三路。"));
        assertEquals(LongTermMemoryItem.Category.IDENTITY,
                LongTermMemoryItem.classify("我的工号是 A1234"));
        assertEquals(LongTermMemoryItem.Category.IDENTITY,
                LongTermMemoryItem.classify("我的手机号 13800138000"));
    }

    @Test
    @DisplayName("★ 「我是 + 身份」⇒ 身份")
    void classifiesIAm() {
        assertEquals(LongTermMemoryItem.Category.IDENTITY,
                LongTermMemoryItem.classify("我是VIP客户"));
        assertEquals(LongTermMemoryItem.Category.IDENTITY,
                LongTermMemoryItem.classify("我是学生"));
    }

    @Test
    @DisplayName("★ 偏好 / 约束 ⇒ 不是身份")
    void doesNotOverClassify() {
        assertEquals(LongTermMemoryItem.Category.PREFERENCE,
                LongTermMemoryItem.classify("我不喜欢电话催收，只接受短信通知。"));
        assertEquals(LongTermMemoryItem.Category.PREFERENCE,
                LongTermMemoryItem.classify("我发货一般寄中通，不要邮政，太慢了。"));
        assertEquals(LongTermMemoryItem.Category.PREFERENCE,
                LongTermMemoryItem.classify("我发票抬头是杭州某某科技有限公司。"));
    }

    @Test
    @DisplayName("★ 空内容 ⇒ 偏好（不炸）")
    void handlesEmpty() {
        assertEquals(LongTermMemoryItem.Category.PREFERENCE, LongTermMemoryItem.classify(null));
        assertEquals(LongTermMemoryItem.Category.PREFERENCE, LongTermMemoryItem.classify("  "));
    }

    @Test
    @DisplayName("★ 枚举解析：认不出来 ⇒ 偏好；中文名可展示")
    void parsesCategory() {
        assertEquals(LongTermMemoryItem.Category.IDENTITY,
                LongTermMemoryItem.Category.parse("identity"));
        assertEquals(LongTermMemoryItem.Category.CONSTRAINT,
                LongTermMemoryItem.Category.parse("CONSTRAINT"));
        assertEquals(LongTermMemoryItem.Category.PREFERENCE,
                LongTermMemoryItem.Category.parse("乱写的东西"));
        assertEquals(LongTermMemoryItem.Category.PREFERENCE,
                LongTermMemoryItem.Category.parse(null));
        assertEquals("身份", LongTermMemoryItem.Category.IDENTITY.label());
    }
}
