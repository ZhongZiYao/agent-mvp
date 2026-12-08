package com.example.mvp.agent.middleware;

import com.example.mvp.agent.stream.OutboundFilter;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.event.TextBlockStartEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 站 13：<b>追加在本轮答复末尾的一段系统说明</b>（循环守卫的去向说明）。
 *
 * <h3>为什么要补两处</h3>
 * <p>本项目有两条用户可见的出口，它们看的是<b>不同的事件</b>：</p>
 * <ul>
 *   <li><b>流式出口</b>（{@code ChatStreamController} → {@link OutboundFilter}）：
 *       只取 {@code TextBlockDeltaEvent} 的正文增量，整条流没吐过 delta 才用最终结果兜底；</li>
 *   <li><b>同步出口</b>（{@code ChatController} → {@code agent.call()}）：只看最终结果。</li>
 * </ul>
 * <p>所以说明必须<b>在两处各出现恰好一次</b>：只在最终结果里补，流式用户看不到；
 * 只在增量里补，同步用户看不到。</p>
 *
 * <h3>流式那一处补在哪</h3>
 * <p>补进用户正在读的那个文本块、<b>赶在它结束之前</b>：块结束之后再往同一块追加，
 * 外层按块缓冲的脱敏中间件（{@link RedactionMiddleware}）等不到下一次放行，
 * 而另起一块又会让「历史里只剩说明、丢了正文」。
 * 赶不上块结束时才退而求其次，见 {@link #closingBlock}。</p>
 *
 * <h3>最终结果那一处只换内容</h3>
 * <p>用 {@link Msg#withContent(List)}：消息身份、元数据（含框架标的结束原因）、用量原样保留。
 * 用 {@code Msg.builder()} 重建会把「轮次用尽」这个结束原因抹成正常结束 —— 前端据此显示答复状态，
 * <b>重建会让它显示成「已完成」</b>。</p>
 */
final class AnswerAppendix {

    private final String text;
    /** 单独成块时所用的块标识：与框架自己的块区分开，外层按块缓冲的中间件不会把它与别的块混在一起。 */
    private final String standaloneBlockId;

    AnswerAppendix(String text, String standaloneBlockId) {
        this.text = text;
        this.standaloneBlockId = standaloneBlockId;
    }

    /** 说明原文。 */
    String text() {
        return text;
    }

    /** 补进仍未结束的文本块；调用方负责让它排在该块的结束事件之前。 */
    TextBlockDeltaEvent into(String replyId, String blockId) {
        return new TextBlockDeltaEvent(replyId, blockId, text);
    }

    /**
     * 赶不上块结束时的补发。
     *
     * <p>模型中途失败时框架已经发出块开始与部分正文，却再也不会发块结束 ——
     * 说明补进这个悬空的块并替它结束；没有悬空块才单独起一个开始 / 增量 / 结束齐全的块。</p>
     */
    List<AgentEvent> closingBlock(TextBlockStartEvent dangling) {
        if (dangling != null) {
            return List.of(into(dangling.getReplyId(), dangling.getBlockId()),
                    new TextBlockEndEvent(dangling.getReplyId(), dangling.getBlockId()));
        }
        String replyId = UUID.randomUUID().toString().replace("-", "");
        return List.of(new TextBlockStartEvent(replyId, standaloneBlockId), into(replyId, standaloneBlockId),
                new TextBlockEndEvent(replyId, standaloneBlockId));
    }

    /** 接到最终结果末尾：只换内容，其余原样保留。 */
    Msg appendTo(Msg msg) {
        if (msg == null) {
            return Msg.builder().role(MsgRole.ASSISTANT)
                    .content(TextBlock.builder().text(text).build()).build();
        }
        List<ContentBlock> content = new ArrayList<>(msg.getContent());
        for (int i = content.size() - 1; i >= 0; i--) {
            if (content.get(i) instanceof TextBlock last) {
                content.set(i, TextBlock.builder().text(last.getText() + text).build());
                return msg.withContent(content);
            }
        }
        content.add(TextBlock.builder().text(text).build());
        return msg.withContent(content);
    }
}
