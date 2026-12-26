package com.example.mvp.agent.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 13：<b>护栏配置的绑定口径</b>。
 *
 * <p><b>为什么这条也要用测试钉住</b>：站 10 踩过一个很贵的坑 ——
 * 配置命名空间与代码里的 {@code @ConditionalOnProperty} 对不上，
 * <b>开关永远不生效，而且不报任何错</b>（应用照常启动，只是那个能力从来没开过）。
 * 护栏的开关、阈值、规则表同理：<b>绑定错了 = 护栏没生效 = 线上裸奔</b>。</p>
 *
 * <p>本类用 {@link Binder} 直接绑定一份属性表（不启 Spring 容器），
 * 验证三件事：<b>命名空间对得上</b>、<b>嵌套结构能绑上</b>、<b>缺省值符合预期</b>。</p>
 */
class GuardPropertiesTest {

    private static GuardProperties bind(Map<String, Object> source) {
        Binder binder = new Binder(new MapConfigurationPropertySource(source));
        return binder.bind("mvp.guard", GuardProperties.class).orElseGet(GuardProperties::defaults);
    }

    @Test
    @DisplayName("站13-25：命名空间与嵌套结构绑得上（mvp.guard.loop.* / mvp.guard.tool.*）")
    void nestedPropertiesBindCorrectly() {
        Map<String, Object> source = new HashMap<>();
        source.put("mvp.guard.loop.enabled", "false");
        source.put("mvp.guard.loop.repeated-threshold", "5");
        source.put("mvp.guard.loop.exhausted-notice", "【提示】");
        source.put("mvp.guard.tool.enabled", "false");
        source.put("mvp.guard.tool.numeric-caps.limit", "50");
        source.put("mvp.guard.tool.inject-params.channel", "h5");
        source.put("mvp.guard.tool.destructive-patterns[0]", "drop\\s+table");
        source.put("mvp.guard.tool.destructive-patterns[1]", "rm\\s+-rf");

        GuardProperties props = bind(source);

        assertFalse(props.resolvedLoop().resolvedEnabled(), "循环守卫开关没绑上");
        assertEquals(5, props.resolvedLoop().resolvedRepeatedThreshold());
        assertEquals("【提示】", props.resolvedLoop().resolvedExhaustedNotice());
        assertFalse(props.resolvedTool().resolvedEnabled(), "工具护栏开关没绑上");
        assertEquals(50.0, props.resolvedTool().resolvedNumericCaps().get("limit"));
        assertEquals("h5", props.resolvedTool().resolvedInjectParams().get("channel"));
        assertEquals(2, props.resolvedTool().resolvedDestructivePatterns().size());
        assertEquals("drop\\s+table", props.resolvedTool().resolvedDestructivePatterns().get(0));
    }

    @Test
    @DisplayName("站13-26：什么都没配时用默认值（两个守卫默认开、阈值 3、破坏性规则用内置表）")
    void defaultsWhenNothingConfigured() {
        GuardProperties props = bind(Map.of());

        assertTrue(props.resolvedLoop().resolvedEnabled(), "循环守卫默认开（它只观测、不改写）");
        assertEquals(3, props.resolvedLoop().resolvedRepeatedThreshold());
        assertEquals("", props.resolvedLoop().resolvedExhaustedNotice(),
                "默认不往用户答复里塞说明 —— 单测不该被系统提示污染断言");
        assertTrue(props.resolvedTool().resolvedEnabled(), "工具护栏默认开");
        assertTrue(props.resolvedTool().resolvedInjectParams().isEmpty());
        assertTrue(props.resolvedTool().resolvedNumericCaps().isEmpty());
        assertEquals(GuardProperties.DEFAULT_DESTRUCTIVE_PATTERNS,
                props.resolvedTool().resolvedDestructivePatterns(),
                "没配规则表时用内置默认表");
    }

    @Test
    @DisplayName("站13-27：显式配成空列表 = 一条规则都不启用（与「没配」语义不同）")
    void emptyPatternListMeansNoRule() {
        GuardProperties props = bind(Map.of("mvp.guard.tool.destructive-patterns[0]", ""));

        List<String> patterns = props.resolvedTool().resolvedDestructivePatterns();
        assertNotNull(patterns);
        assertEquals(1, patterns.size(), "显式配出来的列表原样保留（空串会在编译正则时被跳过）");
    }

    @Test
    @DisplayName("站13-28：阈值配成 1 视为非法，按默认 3 处理（阈值 1 = 调一次就报循环）")
    void invalidThresholdFallsBackToDefault() {
        GuardProperties props = bind(Map.of("mvp.guard.loop.repeated-threshold", "1"));

        assertEquals(3, props.resolvedLoop().resolvedRepeatedThreshold(),
                "阈值 1 会把任何一次工具调用都误报成循环 —— 非法值按默认处理");
    }
}
