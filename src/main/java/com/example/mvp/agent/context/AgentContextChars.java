package com.example.mvp.agent.context;

import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;

import java.util.List;

/**
 * ★ 站 32 阶段一：<b>上下文体量口径</b> —— 一轮上下文到底有多大。
 *
 * <h3>★ 为什么必须单独立一个口径类（这是站 32 挖出来的洞）</h3>
 * <p>改造前，本项目的「上下文总字符数」是这么算的：</p>
 * <pre>
 *   for (Msg msg : messages) {
 *       String text = msg.getTextContent();
 *       if (text != null) total += text.length();
 *   }
 * </pre>
 * <p><b>而 {@code Msg#getTextContent()} 只拼接「文本块」</b>（框架实现：
 * {@code content.stream().filter(TextBlock).map(getText).collect(joining("\n"))}，
 * javap -c 实测）。于是：</p>
 * <ul>
 *   <li><b>工具结果正文完全不算</b> —— 工具结果是 {@code ToolResultBlock}，
 *       {@code getTextContent()} 对它返回<b>空串</b>（探针实测：一条 70 字的检索结果，
 *       计出来是 <b>0</b>）；</li>
 *   <li><b>工具调用的入参不算</b> —— {@code ToolUseBlock} 的 name/input 不算；</li>
 *   <li><b>模型的思考块不算</b> —— {@code ThinkingBlock} 不算。</li>
 * </ul>
 * <p>⇒ <b>「一轮上下文的总预算」这个概念在本项目里其实并不存在</b>：
 * 站 32 加的「单条命中块 800 字封顶」只管住了<b>一次</b>检索，
 * 而<b>跨轮累积</b>（聊得越久，工具结果堆得越多）没有任何闸门。</p>
 *
 * <h3>口径定义（对齐 ragent 的 {@code AgentContextChars}）</h3>
 * <table border="1">
 *   <caption>各内容块的计法</caption>
 *   <tr><th>块类型</th><th>计入</th></tr>
 *   <tr><td>{@code TextBlock}</td><td>正文字符数</td></tr>
 *   <tr><td>{@code ThinkingBlock}</td><td>思考文本字符数</td></tr>
 *   <tr><td>{@code ToolUseBlock}</td><td>工具名长度 + 入参 toString 长度</td></tr>
 *   <tr><td>{@code ToolResultBlock}</td><td>其 output 里各块之和（递归）</td></tr>
 *   <tr><td>其它</td><td>0</td></tr>
 * </table>
 *
 * <p><b>为什么用字符数而不用 token 数</b>：token 数要一个额外的分词器依赖，
 * 而分词器必须与线上模型一致（换模型就得换口径）⇒ 本项目用字符数做粗代理，
 * <b>换模型时只需要调一个数</b>（{@code mvp.memory.context-window-chars}）。
 * 代价是<b>中英混排时字符数与 token 数不成固定比例</b>（中文约 1 字 ≈ 0.6~1 token，
 * 英文约 4 字符 ≈ 1 token）⇒ 这里是<b>工程预算</b>，不是精确的 token 计费。</p>
 */
public final class AgentContextChars {

    private AgentContextChars() {
    }

    /**
     * 一轮上下文的总字符数。
     *
     * @param context 上下文消息列表（可为 null / 空）
     * @return 总字符数
     */
    public static int total(List<Msg> context) {
        if (context == null || context.isEmpty()) {
            return 0;
        }
        int sum = 0;
        for (Msg msg : context) {
            sum += of(msg);
        }
        return sum;
    }

    /** 单条消息的字符数（各内容块之和）。 */
    public static int of(Msg msg) {
        if (msg == null || msg.getContent() == null) {
            return 0;
        }
        int sum = 0;
        for (ContentBlock block : msg.getContent()) {
            sum += ofBlock(block);
        }
        return sum;
    }

    /** 工具结果块的字符数（递归进 output）。 */
    public static int ofOutput(ToolResultBlock block) {
        if (block == null || block.getOutput() == null) {
            return 0;
        }
        int sum = 0;
        for (ContentBlock nested : block.getOutput()) {
            sum += ofBlock(nested);
        }
        return sum;
    }

    /** 单个内容块的字符数。 */
    public static int ofBlock(ContentBlock block) {
        if (block instanceof TextBlock text) {
            return length(text.getText());
        }
        if (block instanceof ThinkingBlock thinking) {
            return length(thinking.getThinking());
        }
        if (block instanceof ToolUseBlock toolUse) {
            return length(toolUse.getName())
                    + (toolUse.getInput() == null ? 0 : toolUse.getInput().toString().length());
        }
        if (block instanceof ToolResultBlock result) {
            return ofOutput(result);
        }
        return 0;
    }

    private static int length(String value) {
        return value == null ? 0 : value.length();
    }
}
