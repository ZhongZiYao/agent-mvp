package com.example.mvp.app.guard;

import io.agentscope.core.tool.mcp.McpClientWrapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import com.example.mvp.agent.McpPolicyClient;
import com.example.mvp.core.support.RepoPaths;

/**
 * ★ 站 69：<b>MCP 接入</b>的门禁。
 *
 * <p>钉的是：① server 起得来、② 工具清单里真的有那个工具、③ 工具调用能返回内容、
 * ④ server 不可用时<b>降级而不是让应用起不来</b>。</p>
 */
class McpPolicyClientTest {

    private static boolean pythonPresent() {
        String cmd = System.getProperty("mcp.command",
                System.getenv().getOrDefault("MVP_MCP_COMMAND", "python"));
        try {
            Process p = new ProcessBuilder(cmd, "--version").redirectErrorStream(true).start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static McpPolicyClient client() {
        String script = System.getProperty("mcp.script",
                System.getenv().getOrDefault("MVP_MCP_ARGS",
                        RepoPaths.at("scripts", "mcp_policy_server.py").toString()));
        return new McpPolicyClient(System.getProperty("mcp.command",
                System.getenv().getOrDefault("MVP_MCP_COMMAND", "python")), script);
    }

    @Test
    @DisplayName("站69-01：★ MCP server 起得来，且能列出工具")
    void serverExposesTools() {
        assumeTrue(pythonPresent(), "本机没有 python ⇒ 跳过（MCP 需要子进程）");
        McpPolicyClient client = client();

        McpClientWrapper wrapper = client.wrapper();

        assertThat(wrapper).as("MCP server 应当连得上").isNotNull();
        List<?> tools = wrapper.listTools().block();
        assertThat(tools).as("MCP server 至少要提供一个工具").isNotEmpty();
    }

    @Test
    @DisplayName("站69-02：★ 工具调用能返回内容（关键词检索）")
    void toolCallReturnsContent() {
        assumeTrue(pythonPresent(), "本机没有 python ⇒ 跳过");
        McpPolicyClient client = client();
        McpClientWrapper wrapper = client.wrapper();
        assumeTrue(wrapper != null, "MCP server 连不上 ⇒ 跳过");

        var result = wrapper.callTool("lookup_policy", java.util.Map.of("keyword", "退款")).block();

        assertThat(result).as("工具调用要返回结果").isNotNull();
        assertThat(result.content()).as("结果里要有内容").isNotEmpty();
    }

    @Test
    @DisplayName("站69-03：★ server 不可用 ⇒ 降级返回 null（不让应用起不来）")
    void unavailableServerDegradesGracefully() {
        McpPolicyClient broken = new McpPolicyClient("definitely-not-a-real-command-xyz",
                RepoPaths.at("scripts", "mcp_policy_server.py").toString());

        assertThat(broken.wrapper()).as("★ MCP 不可用必须降级成 null，而不是抛异常").isNull();
    }

    @Test
    @DisplayName("站69-04：server 脚本与语料文件都在（别把路径写错）")
    void serverFilesExist() {
        File server = RepoPaths.at("scripts", "mcp_policy_server.py").toFile();
        File corpus = RepoPaths.at("scripts", "mcp_policy_corpus.json").toFile();
        assertThat(server).as("MCP server 脚本必须存在").exists();
        assertThat(corpus).as("语料文件必须存在").exists();
    }
}
