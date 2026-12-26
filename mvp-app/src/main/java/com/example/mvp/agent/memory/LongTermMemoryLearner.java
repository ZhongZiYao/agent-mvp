package com.example.mvp.agent.memory;

import com.example.mvp.agent.config.LongTermMemoryProperties;
import com.example.mvp.core.context.CurrentUserContext;
import com.example.mvp.identity.session.ChatMessage;
import com.example.mvp.identity.session.ChatMessageStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * ★ 站 32 阶段二：<b>学习器</b> —— 把「用户的发言」变成「长期记忆」。
 *
 * <p>形状对齐参考实现的 {@code AgentMemoryLearner}。</p>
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
        LongTermMemoryDecision.Judgement judgement = null;
        LongTermMemoryEdit edit;
        /** ★ 站 32 阶段九：原始批次最后一条的 id —— 游标要推过它（含被跳过的那些）。 */
        Long rawLastId;
        /** ★ 站 56：本批是不是因为「裁决输出格式漂移」被跳过的。 */
        boolean skipped = false;

        try {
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
            // ★ 站 32 阶段九.5：【不再跳过】工具已经处理过的消息。
            //   原因：整条跳过 ⇒ 「工具只记了消息里的一件事」时，另一件【永久丢失】
            //   ⇒ 真实业务是「宁可多记也不能漏记」⇒ 改成【重新裁决这条消息】，
            //   由「同一件事不写两遍」的判重来挡重复（内容判重，与参考实现同口径）。
            //   ⇒ 工具那条记忆仍在【已有记忆】里 ⇒ 裁决器看得见、不会换个说法再记一遍。
            rawLastId = batch.get(batch.size() - 1).id();
            int alreadyHandled = countHandled(batch, active);
            if (alreadyHandled > 0) {
                log.info("[memory] 本批有 {} 条消息此前已被工具处理过，本次仍重新裁决（漏掉的事实能补上）",
                        alreadyHandled);
            }
            Long beforeId = batch.get(0).id();
            background = CurrentUserContext.callWith(userId,
                    () -> messageStore.findRecentByUser(userId, beforeId, properties.resolvedBackgroundLimit()));
            try {
                judgement = judge.judge(active, batch, background, properties.resolvedMaxChars());
                edit = LongTermMemoryEdit.plan(active, judgement.decisions(), properties.resolvedMaxChars());
            } catch (LongTermMemoryJudge.JudgeFormatException drift) {
                // ★ 站 56：格式漂移 ⇒ 本批一条记忆都不写，但【游标照常推进】。
                //
                //   为什么必须推进（这是这一站最关键的一条）：
                //   旧写法是「失败 ⇒ 不提交 ⇒ 游标不动」⇒ 下一轮又拿【同一批】去判
                //   ⇒ 又失败 ⇒ 又不推进 ⇒ 同一批被反复重判、反复失败，
                //   而游标之后【所有】新事实也都学不到 ⇒ 长期记忆彻底停摆，
                //   而且每轮还要多烧一次模型调用。
                //
                //   真机实测就是这个形状：游标停在 1440 没动过一天多，
                //   期间每一轮都判一次、每轮都失败，事实一条没记进去。
                //
                //   代价要说清楚：这批的事实是真的丢了（游标一推就再也回不来）。
                //   但「丢一批」与「从此永远学不到」不是一个量级的前者。
                skipped = true;
                edit = LongTermMemoryEdit.plan(active, List.of(), properties.resolvedMaxChars());
                log.error("[memory] 长期记忆裁决输出格式漂移（模型答了但不是 JSON），本批事实被跳过；"
                        + "游标仍推进 —— 否则同一批会被反复重判、反复失败，学习就此卡死，userId={}", userId);
            }
        } catch (LongTermMemoryEdit.CapacityException e) {
            log.warn("[memory] 长期记忆本批超出容量，未提交，userId={}，渲染字符={}，上限={}",
                    userId, e.projectedChars(), e.maxChars());
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.CAPACITY_EXCEEDED);
        } catch (RuntimeException e) {
            log.warn("[memory] 长期记忆读取、裁决或校验失败，未提交，userId={}", userId, e);
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.FAILED);
        }

        String nextCursor = String.valueOf(rawLastId);
        // ★ 站 56：edit 在两条分支里都被赋值 ⇒ 不是「实际上的 final」⇒ lambda 里不能直接引用
        final LongTermMemoryEdit commitEdit = edit;
        boolean committed;
        try {
            committed = CurrentUserContext.callWith(userId, () ->
                    repository.commitBackground(userId, cursor, nextCursor, commitEdit));
        } catch (RuntimeException e) {
            log.error("[memory] 长期记忆提交抛出异常，是否已写入无法确认，userId={}", userId, e);
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.UNKNOWN);
        }
        if (!committed) {
            log.warn("[memory] 长期记忆游标已被推过，本批未提交，userId={}，读取时游标={}", userId, cursor);
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.FAILED);
        }
        if (skipped) {
            // 游标已推进（上面那次提交），但这一批一条记忆都没写 ⇒ 不谎报「已提交内容」
            log.warn("[memory] 长期记忆本批因格式漂移被跳过（游标已推进），userId={}，本批={} 条",
                    userId, batch.size());
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.SKIPPED_FORMAT);
        }
        log.info("[memory] 长期记忆后台学习已提交，userId={}，本批={} 条，内容变更={} 条：{}",
                userId, batch.size(), edit.changes().size(), edit.changes());
        return LongTermMemoryOutcome.committed(edit, judgement);
    }

    /**
     * 本批里「已经有有效记忆指向它」的消息条数 —— <b>只用于日志</b>。
     *
     * <p>★ 站 32 阶段九.5：这里<b>只数、不剔</b>。
     * 阶段九第一版是「剔除」⇒ 「工具只记了消息里的一件事」时，另一件<b>永久丢失</b>
     * ⇒ 真实业务是「宁可多记也不能漏记」⇒ 改成<b>重新裁决</b>，
     * 由「同一件事不写两遍」的内容判重来挡重复（与参考实现同口径）。</p>
     *
     * <p>⚠️ <b>id 口径必须一致</b>：{@code source_message_id} 这一列里，
     * 后台裁决写的是 {@link ChatMessage#messageId()}（业务消息号），
     * 工具写的也必须是同一个口径 ⇒ 否则这里永远数不出来。</p>
     */
    private static int countHandled(List<ChatMessage> batch, List<LongTermMemoryItem> active) {
        java.util.Set<String> handled = new java.util.HashSet<>();
        for (LongTermMemoryItem item : active) {
            if (item.sourceMessageId() != null && !item.sourceMessageId().isBlank()) {
                handled.add(item.sourceMessageId());
            }
        }
        if (handled.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (ChatMessage msg : batch) {
            String messageId = msg.messageId();
            if (messageId != null && handled.contains(messageId)) {
                count++;
            }
        }
        return count;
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
