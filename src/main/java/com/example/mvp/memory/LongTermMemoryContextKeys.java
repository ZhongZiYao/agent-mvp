package com.example.mvp.memory;

/**
 * ★ 站 32 阶段九：<b>运行时上下文里的键</b>。
 *
 * <h3>★ 为什么要这个键</h3>
 * <p>长期记忆有<b>两条写入路径</b>：</p>
 * <ol>
 *   <li><b>工具写</b>（{@code remember_memory}）：用户在对话里说「记住…」⇒ 模型当场调工具
 *       ⇒ <b>0 延迟</b>，但只知道「这一条消息」；</li>
 *   <li><b>后台裁决写</b>：对话结束后异步抽取 ⇒ 覆盖全，但<b>晚 10~40 秒</b>。</li>
 * </ol>
 *
 * <p>⚠️ 两条路都会处理<b>同一条用户消息</b> ⇒ 同一条事实被写两遍
 * （实测：「不接受电话催收」+「我不接受电话催收」）。</p>
 *
 * <p>⇒ 解法（对齐 ragent 的 {@code REPLY_TO_MESSAGE_ID} 机制）：
 * <b>把「本轮请求消息 id」放进运行时上下文</b>，工具写的时候记进 {@code source_message_id}；
 * 后台裁决时<b>跳过那些已经有记忆指向它们的消息</b>
 * ⇒ 同一条消息只被处理一次 ⇒ <b>确定性</b>（不依赖模型自觉）。</p>
 *
 * <p>★ ragent 的同名机制在它自己的包 {@code agent/trace/AgentTraceContextKeys} 里
 * （{@code "ragent_reply_to_message_id"}）—— 框架只提供 {@code RuntimeContext.put}，
 * 键名由应用自己定。</p>
 */
public final class LongTermMemoryContextKeys {

    private LongTermMemoryContextKeys() {
    }

    /**
     * 本轮请求消息的<b>业务消息号</b>（{@code ChatMessage#messageId()}，形如 {@code m1730…a1b2}）。
     *
     * <p>★ 约定：<b>用户消息落库后</b>再写进上下文 ⇒
     * 工具与后台裁决拿到的是同一个号。</p>
     *
     * <p>⚠️ <b>口径必须与 {@code source_message_id} 一致</b>：
     * 那一列里后台裁决写的就是业务消息号 ⇒ 工具也写业务消息号，
     * 否则「后台跳过工具处理过的消息」这条机制永远匹配不上。</p>
     */
    public static final String REPLY_TO_MESSAGE_ID = "mvp_reply_to_message_id";
}
