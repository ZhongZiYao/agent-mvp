package com.example.mvp.memory;

import com.example.mvp.config.LongTermMemoryProperties;
import com.example.mvp.security.CurrentUserContext;
import com.example.mvp.service.chatlog.ChatMessage;
import com.example.mvp.service.chatlog.ChatMessageStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 32 阶段二：<b>学习器</b> —— 把「用户的发言」变成「长期记忆」。
 *
 * <p>形状对齐 ragent 的 {@code AgentMemoryLearner}。</p>
 *
 * <h3>★ 五道写入门禁（每一道都有明确的拒绝理由）</h3>
 * <ol>
 *   <li><b>总开关关</b> ⇒ {@code DISABLED}（不调模型、不写库）；</li>
 *   <li><b>拿不到这个用户的锁</b> ⇒ {@code BUSY}（别人正在学）；</li>
 *   <li><b>游标缺失</b> ⇒ {@code FAILED}
 *       （<b>不拿「当前最新一条」去补界线</b> —— 那会漏掉中间的历史，
 *       宁可这次不学）；</li>
 *   <li><b>待学习的发言不够门槛</b> ⇒ {@code BELOW_THRESHOLD}（不值得叫一次模型）；</li>
 *   <li><b>没有待学习的发言</b> ⇒ {@code NOTHING_PENDING}。</li>
 * </ol>
 *
 * <h3>★ 为什么「读素材 + 裁决 + 落盘」要放在一次身份上下文里</h3>
 * <p>{@code cs_long_term_memory} 不在 DAO 过滤白名单里 ⇒ 拦截器会用
 * {@code CurrentUserContext.require()} 补条件 ⇒ <b>没有身份直接抛异常</b>。
 * 而后台学习是<b>异步</b>跑的（worker 线程，ThreadLocal 不会跟过去）
 * ⇒ 必须显式带上身份。</p>
 */
public class LongTermMemoryLearner {

    private static final Logger log = LoggerFactory.getLogger(LongTermMemoryLearner.class);

    /** 一批最多学多少条发言。 */
    private static final int MAX_MESSAGES = 50;

    private final LongTermMemoryRepository repository;
    private final ChatMessageStore messageStore;
    private final LongTermMemoryJudge judge;
    private final LongTermMemoryLock lock;
    private final LongTermMemoryProperties properties;

    public LongTermMemoryLearner(LongTermMemoryRepository repository,
                                  ChatMessageStore messageStore,
                                  LongTermMemoryJudge judge,
                                  LongTermMemoryLock lock,
                                  LongTermMemoryProperties properties) {
        this.repository = repository;
        this.messageStore = messageStore;
        this.judge = judge;
        this.lock = lock;
        this.properties = properties;
    }

    /**
     * 确保游标行存在 —— <b>聊天入口调一次</b>。
     *
     * <p>★ 为什么要「入口建、后续只推进」：游标是「从哪开始学」的界线，
     * 它必须在<b>第一条消息落库之前</b>就存在，
     * 否则第一次学习会拿不到「之前的全部历史」—— 而那时候已经晚了。</p>
     */
    public void ensureCursor(String userId) {
        if (!properties.resolvedEnabled() || userId == null) {
            return;
        }
        try {
            CurrentUserContext.callWith(userId, () -> {
                repository.ensureCursor(userId);
                return null;
            });
        } catch (RuntimeException e) {
            log.warn("[memory] 长期记忆游标初始化失败，本轮发言暂不进后台学习，userId={}", userId, e);
        }
    }

    /**
     * 学一次。
     *
     * @param userId 用户
     * @return 学习结局（<b>永远不抛异常</b> —— 学习失败不该影响对话）
     */
    public LongTermMemoryOutcome learn(String userId) {
        if (!properties.resolvedEnabled()) {
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.DISABLED);
        }
        if (userId == null || userId.isBlank()) {
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.FAILED);
        }
        if (!lock.tryAcquire(userId)) {
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.BUSY);
        }
        try {
            return learnLocked(userId);
        } catch (RuntimeException e) {
            log.warn("[memory] 长期记忆学习异常，未提交，userId={}", userId, e);
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.FAILED);
        } finally {
            lock.release(userId);
        }
    }

    private LongTermMemoryOutcome learnLocked(String userId) {
        String cursor;
        List<ChatMessage> batch;
        List<LongTermMemoryItem> active;
        List<ChatMessage> background;
        LongTermMemoryDecision.Judgement judgement;
        LongTermMemoryEdit edit;
        /** ★ 站 32 阶段九：原始批次最后一条的 id —— 游标要推过它（含被跳过的那些）。 */
        Long rawLastId;

        try {
            // ★ 站 32 阶段四：用户把记忆开关关了 ⇒ 不再学习（不写任何新记忆）
            LongTermMemoryConsent consent = CurrentUserContext.callWith(userId,
                    () -> repository.loadConsent(userId));
            if (consent != null && !consent.enabled()) {
                return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.DISABLED);
            }
            LongTermMemoryCursor cursorRow = CurrentUserContext.callWith(userId,
                    () -> repository.loadCursor(userId));
            // ★ 游标【行】缺失 ⇒ 不学。
            //   「没有游标行」意味着「入口那一下建游标失败了」⇒ 我们不知道界线在哪
            //   ⇒ 拿当前最新一条去补，会把中间的历史整段漏掉。
            //   ⚠️ 行存在但值为空 = 「还没推进过」= 第一次学习的正常状态 ⇒ 放行。
            if (cursorRow == null) {
                log.warn("[memory] 长期记忆游标缺失，本次不学习，userId={}", userId);
                return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.FAILED);
            }
            final String cur = cursorRow.lastMessageId();
            cursor = cur;
            batch = CurrentUserContext.callWith(userId,
                    () -> messageStore.findUserMessagesAfter(userId, parseId(cur), MAX_MESSAGES));
            if (batch.isEmpty()) {
                return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.NOTHING_PENDING);
            }
            if (batch.size() < properties.resolvedExtractMinTurns()) {
                return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.BELOW_THRESHOLD);
            }
            active = CurrentUserContext.callWith(userId, () -> repository.listActiveItems(userId));
            // ★ 站 32 阶段九：跳过【已经被工具处理过】的消息。
            //   工具写的那条记忆带着 source_message_id ⇒ 这里据它把消息剔掉
            //   ⇒ 同一条消息只被处理一次 ⇒ 【确定性】地不重复写（不依赖模型自觉）。
            final List<ChatMessage> rawBatch = batch;
            batch = skipHandled(batch, active);
            // ★ 游标要推过【原始批次】的最后一条 —— 被跳过的那些也算处理完了
            //   （工具已经替它们记过了）⇒ 否则它们会被反复重读、反复重跳。
            rawLastId = rawBatch.get(rawBatch.size() - 1).id();
            if (batch.isEmpty()) {
                // ★ 本批每一条都已经被工具处理过 ⇒ 没有要裁决的东西。
                //   但游标【必须推进】：否则每次学习都把这一批重读一遍，永远卡在这里。
                return advanceOverHandled(userId, cursor, rawLastId);
            }
            Long beforeId = batch.get(0).id();
            background = CurrentUserContext.callWith(userId,
                    () -> messageStore.findRecentByUser(userId, beforeId, properties.resolvedBackgroundLimit()));
            judgement = judge.judge(active, batch, background, properties.resolvedMaxChars());
            edit = LongTermMemoryEdit.plan(active, judgement.decisions(), properties.resolvedMaxChars());
        } catch (LongTermMemoryEdit.CapacityException e) {
            log.warn("[memory] 长期记忆本批超出容量，未提交，userId={}，渲染字符={}，上限={}",
                    userId, e.projectedChars(), e.maxChars());
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.CAPACITY_EXCEEDED);
        } catch (RuntimeException e) {
            log.warn("[memory] 长期记忆读取、裁决或校验失败，未提交，userId={}", userId, e);
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.FAILED);
        }

        String nextCursor = String.valueOf(rawLastId);
        boolean committed;
        try {
            committed = CurrentUserContext.callWith(userId, () ->
                    repository.commitBackground(userId, cursor, nextCursor, edit));
        } catch (RuntimeException e) {
            log.error("[memory] 长期记忆提交抛出异常，是否已写入无法确认，userId={}", userId, e);
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.UNKNOWN);
        }
        if (!committed) {
            log.warn("[memory] 长期记忆游标已被推过，本批未提交，userId={}，读取时游标={}", userId, cursor);
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.FAILED);
        }
        log.info("[memory] 长期记忆后台学习已提交，userId={}，本批={} 条，内容变更={} 条：{}",
                userId, batch.size(), edit.changes().size(), edit.changes());
        return LongTermMemoryOutcome.committed(edit, judgement);
    }

    /**
     * 剔除「已经有有效记忆指向它」的消息。
     *
     * <p>★ 这就是 ragent 的 {@code REPLY_TO_MESSAGE_ID} 机制在本项目的落地：
     * 工具写记忆时把本轮消息的<b>业务消息号</b>记进 {@code source_message_id}，
     * 后台裁决看到「这条消息已经有记忆了」⇒ 不再抽它。</p>
     *
     * <p>⚠️ <b>id 口径必须一致</b>：{@code source_message_id} 这一列里，
     * 后台裁决写的是 {@link ChatMessage#messageId()}（业务消息号），
     * 工具写的也必须是同一个口径 ⇒ 否则两边永远对不上，机制形同虚设。</p>
     *
     * <p>⚠️ <b>取舍</b>：如果一条消息里含<b>两件事</b>，而工具只记了其中一件，
     * 剔除整条消息 ⇒ 另一件也丢了。
     * ⇒ 换来的是「绝不重复写」的确定性。</p>
     */
    private static List<ChatMessage> skipHandled(List<ChatMessage> batch, List<LongTermMemoryItem> active) {
        java.util.Set<String> handled = new java.util.HashSet<>();
        for (LongTermMemoryItem item : active) {
            if (item.sourceMessageId() != null && !item.sourceMessageId().isBlank()) {
                handled.add(item.sourceMessageId());
            }
        }
        if (handled.isEmpty()) {
            return batch;
        }
        List<ChatMessage> remaining = new ArrayList<>();
        int skipped = 0;
        for (ChatMessage msg : batch) {
            String messageId = msg.messageId();
            if (messageId != null && handled.contains(messageId)) {
                skipped++;
                continue;
            }
            remaining.add(msg);
        }
        if (skipped > 0) {
            log.info("[memory] 跳过 {} 条已被工具处理过的消息（避免重复写入）", skipped);
        }
        return remaining;
    }

    /**
     * 本批每一条都已经被工具处理过 ⇒ <b>只推进游标，不写任何记忆</b>。
     *
     * <p>★ 为什么不直接返回「没事可学」：游标不推进的话，
     * 下一次学习还会把这一批重新读一遍、再跳一遍 ⇒ <b>永远卡在这一批</b>，
     * 后面新说的话反而学不到。</p>
     */
    private LongTermMemoryOutcome advanceOverHandled(String userId, String cursor, Long rawLastId) {
        if (rawLastId == null) {
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.NOTHING_PENDING);
        }
        String nextCursor = String.valueOf(rawLastId);
        boolean committed;
        try {
            committed = CurrentUserContext.callWith(userId, () -> repository.commitBackground(userId, cursor,
                    nextCursor, new LongTermMemoryEdit(List.of(), List.of(), List.of(), List.of(), false)));
        } catch (RuntimeException e) {
            log.warn("[memory] 长期记忆游标推进失败，userId={}", userId, e);
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.FAILED);
        }
        if (!committed) {
            log.warn("[memory] 长期记忆游标已被推过，本批未推进，userId={}，读取时游标={}", userId, cursor);
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.FAILED);
        }
        log.info("[memory] 本批消息均已被工具处理过，跳过裁决并推进游标，userId={}，游标={}", userId, nextCursor);
        return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.NOTHING_PENDING);
    }

    /** 游标字符串 → 消息 id。 */
    private static Long parseId(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(cursor);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
