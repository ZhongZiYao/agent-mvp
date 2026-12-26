package com.example.mvp.identity.session;

import java.util.List;
import java.util.Optional;

/**
 * 压缩留痕存储 SPI —— <b>站 11 阶段 B6</b>。
 *
 * <p>形状与 {@link ChatSessionStore} 一致：memory（默认，零依赖）/ jdbc（生产）两个实现，
 * 由 {@code ChatConfig} 按 {@code mvp.chat-log.store} 选型。</p>
 */
public interface ChatCompactionStore {

    /**
     * 记一条压缩留痕。
     *
     * @param compaction 留痕
     */
    void record(ChatCompaction compaction);

    /** 该会话最新一条压缩留痕（= 会话摘要）。 */
    Optional<ChatCompaction> latest(String sessionId, String userId);

    /** 该会话的压缩留痕（按时间倒序）。 */
    List<ChatCompaction> listBySession(String sessionId, String userId, int limit);

    /** 该会话已压缩过几次（决定下一条的 generation 序号）。 */
    int countBySession(String sessionId);
}
