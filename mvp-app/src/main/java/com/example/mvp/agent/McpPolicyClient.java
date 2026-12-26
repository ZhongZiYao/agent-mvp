package com.example.mvp.agent;

import io.agentscope.core.tool.mcp.McpClientBuilder;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 69：<b>MCP 工具接入</b>（差距表 A1 的首选项）。
 *
 * <h3>它让什么变了</h3>
 * <p>工具面从「<b>写死在本项目里的 26 个</b>」变成「<b>可扩展</b>」：
 * 外部服务按 MCP 协议提供工具 ⇒ 本项目<b>不用改 Java 代码</b>就能多出能力。
 * 本项目自带一个最小的只读 MCP server（{@code scripts/mcp_policy_server.py}）作为被接的一端。</p>
 *
 * <h3>★ 为什么是【单例】</h3>
 * <p>MCP 的 stdio 传输 = <b>起一个子进程</b>（本项目是 python）⇒ 每个请求起一个进程太浪费
 * ⇒ 这里<b>懒加载 + 全局复用</b>同一个 {@link McpClientWrapper}
 * ⇒ 第一次调用时握手并拉一次工具清单，之后框架用缓存。</p>
 *
 * <h3>★ 为什么用 setter 注入而不是构造参数</h3>
 * <p>本类在测试里有十几处直接 {@code new MvpAgentFactory(...)} ⇒ 加构造参数就是「改一处、动全身」
 * （站 7 记过的反面教材）⇒ 走可选 setter（同 {@code afterSaleTools} 的做法）。</p>
 */
@Component
@ConditionalOnProperty(name = "mvp.mcp.enabled", havingValue = "true")
public class McpPolicyClient {

    private static final Logger log = LoggerFactory.getLogger(McpPolicyClient.class);

    /** MCP server 名（工具的来源标识）。 */
    private static final String SERVER_NAME = "policy-mcp";

    private final String command;
    private final List<String> args;

    private volatile McpClientWrapper wrapper;

    public McpPolicyClient(@Value("${mvp.mcp.command:python}") String command,
                            @Value("${mvp.mcp.args:scripts/mcp_policy_server.py}") String script) {
        this.command = command;
        List<String> list = new ArrayList<>();
        if (script != null && !script.isBlank()) {
            list.add(script);
        }
        this.args = list;
    }

    /**
     * 取（并在首次调用时创建）MCP 客户端。
     *
     * @return MCP 客户端；创建失败时返回 null（调用方降级：不挂 MCP 工具，应用照常起）
     */
    public McpClientWrapper wrapper() {
        McpClientWrapper local = wrapper;
        if (local != null) {
            return local;
        }
        synchronized (this) {
            if (wrapper != null) {
                return wrapper;
            }
            try {
                McpClientWrapper created = McpClientBuilder.create(SERVER_NAME)
                        .stdioTransport(command, args.toArray(new String[0]))
                        .buildSync();
                created.initialize().block();
                wrapper = created;
                log.info("[mcp] 已连接 MCP server：{}（命令 {} {}），可用工具 {} 个",
                        SERVER_NAME, command, args, created.listTools().block().size());
                return created;
            } catch (Exception e) {
                // ★ MCP 不可用不该让应用起不来 ⇒ 降级：这次不挂 MCP 工具
                log.warn("[mcp] MCP server 不可用（{} {}）⇒ 本次不挂 MCP 工具：{}",
                        command, args, e.getMessage());
                return null;
            }
        }
    }

    /** MCP server 名（工具的来源标识）。 */
    public static String serverName() {
        return SERVER_NAME;
    }
}
