package com.example.mvp.core.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 24：<b>模型 Key 的 fail-fast 只对云端端点生效</b>。
 *
 * <h3>为什么开这个口子</h3>
 * <p>MiniMax 账号 429（Token Plan 上限）时，demo 就变成「<b>一次都没用真模型跑过</b>」——
 * 那是这个项目最大的诚实缺口。而本机 Ollama 的 {@code qwen3:8b} 可以补上它
 * （零额度、零下载）：把 base-url 指到 {@code http://127.0.0.1:11434/v1} 即可。
 * <b>本地模型服务不鉴权</b> ⇒ 不该逼着人填一个假 Key。</p>
 *
 * <p>⚠️ 但<b>云端端点漏配 Key 必须照旧炸出来</b> ——
 * 「密钥漏配一眼可见」这条纪律不能为了本地路径而破例。</p>
 */
class ModelConfigLocalEndpointTest {

    private static ModelConfig config(String apiKey, String baseUrl) {
        return new ModelConfig("minimax", apiKey, baseUrl, "qwen3:8b", true, 0.3, 1024);
    }

    @Test
    @DisplayName("站24-01：云端端点没有 Key ⇒ 照旧 fail-fast（缺 Key 一眼可见）")
    void cloudEndpointWithoutKeyStillFails() {
        ModelConfig config = config("", "https://api.minimaxi.com/v1");

        IllegalStateException error = assertThrows(IllegalStateException.class, config::build,
                "云端端点漏配 Key 必须立刻失败 —— 不能为了本地路径把这条纪律破掉");
        assertTrue(error.getMessage().contains("API Key"), "失败信息要指向 Key：" + error.getMessage());
    }

    @Test
    @DisplayName("站24-02：本地端点没有 Key ⇒ 允许启动（本地模型服务不鉴权）")
    void localEndpointWithoutKeyIsAllowed() {
        ModelConfig config = config("", "http://127.0.0.1:11434/v1");

        assertTrue(config.build() != null, "本地端点没有 Key 也应当能建出模型");
    }

    @Test
    @DisplayName("站24-03：回环地址的判定（localhost / 127.0.0.1 / ::1 / 0.0.0.0）")
    void localEndpointDetection() {
        assertTrue(ModelConfig.isLocalEndpoint("http://127.0.0.1:11434/v1"));
        assertTrue(ModelConfig.isLocalEndpoint("http://localhost:11434/v1"));
        assertTrue(ModelConfig.isLocalEndpoint("http://[::1]:11434/v1"));
        assertTrue(ModelConfig.isLocalEndpoint("http://0.0.0.0:11434/v1"));
        assertFalse(ModelConfig.isLocalEndpoint("https://api.minimaxi.com/v1"));
        assertFalse(ModelConfig.isLocalEndpoint("https://api.minimax.io/v1"));
        assertFalse(ModelConfig.isLocalEndpoint(null));
        assertFalse(ModelConfig.isLocalEndpoint(""));
    }

    @Test
    @DisplayName("站24-04：端点可被 env 覆盖（不改 yml 就能切本地模型）")
    void baseUrlIsConfigurable() {
        ModelConfig config = config("key", "http://127.0.0.1:11434/v1");

        assertTrue(config.resolvedBaseUrl().startsWith("http://127.0.0.1"), "端点必须取配置值");
    }
}
