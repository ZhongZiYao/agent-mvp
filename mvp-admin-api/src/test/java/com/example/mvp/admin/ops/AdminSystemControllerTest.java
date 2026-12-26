package com.example.mvp.admin.ops;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 105：<b>系统总览的脱敏</b>。
 *
 * <h3>★ 钉的是「密钥一个字符都不能露」</h3>
 * <p>这一页会被截图、会进聊天记录 ⇒ 即使是打码后的片段也不该出现
 * ⇒ 只显示「已配置 / 未配置」。</p>
 */
class AdminSystemControllerTest {

    private static AdminSystemController controller(String apiKey) {
        MockEnvironment env = new MockEnvironment()
                .withProperty("mvp.model.provider", "minimax")
                .withProperty("mvp.model.model", "MiniMax-M3.1-Flash")
                .withProperty("mvp.model.api-key", apiKey)
                .withProperty("mvp.rag.enabled", "true")
                .withProperty("mvp.rag.dimensions", "1024");
        return new AdminSystemController(env);
    }

    @Test
    @DisplayName("★ 站105-01：★ 密钥只显示「已配置 / 未配置」，不露片段")
    void secretNeverLeaks() {
        Map<String, Object> overview = controller("sk-super-secret-value").overview().getData();

        @SuppressWarnings("unchecked")
        Map<String, Object> model = (Map<String, Object>) overview.get("model");
        assertEquals("已配置", model.get("apiKey"));
        assertFalse(String.valueOf(model.get("apiKey")).contains("secret"));
        assertFalse(String.valueOf(overview).contains("sk-super-secret-value"));
    }

    @Test
    @DisplayName("★ 站105-02：没配密钥就说没配")
    void missingKeyReported() {
        Map<String, Object> overview = controller("").overview().getData();

        @SuppressWarnings("unchecked")
        Map<String, Object> model = (Map<String, Object>) overview.get("model");
        assertEquals("未配置", model.get("apiKey"));
    }

    @Test
    @DisplayName("★ 站105-03：工具分组要标出「默认激活」")
    void toolGroupsShowDefaultActive() {
        Map<String, Object> overview = controller("k").overview().getData();

        @SuppressWarnings("unchecked")
        Map<String, Object> tools = (Map<String, Object>) overview.get("tools");
        @SuppressWarnings("unchecked")
        java.util.List<Map<String, Object>> groups = (java.util.List<Map<String, Object>>) tools.get("groups");
        assertTrue(groups.size() >= 3);
        assertTrue(groups.stream().anyMatch(group -> Boolean.TRUE.equals(group.get("defaultActive"))));
        assertTrue(groups.stream().anyMatch(group -> Boolean.FALSE.equals(group.get("defaultActive"))));
    }
}
