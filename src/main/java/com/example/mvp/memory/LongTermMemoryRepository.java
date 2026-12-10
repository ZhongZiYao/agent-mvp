package com.example.mvp.memory;

import java.util.List;

/**
 * ★ 站 32 阶段二：<b>长期记忆存储 SPI</b>。
 *
 * <p>形状对齐 ragent 的 {@code AgentMemoryRepository}，
 * 但<b>职责收窄了</b>：只管「记忆表 + 游标」，
 * <b>不负责读消息素材</b>（素材走 {@code ChatMessageStore}）
 * ⇒ 两个存储各管各的，不混。</p>
 *
 * <h3>★ 游标是干什么的</h3>
 * <p>后台学习是<b>增量</b>的：每次只学「上次学完之后的发言」。
 * 游标就是那条界线（最后一个已学消息的 id）。
 * 没有游标 ⇒ 不知道从哪开始学 ⇒ <b>宁可这次不学</b>，
 * 也不拿「当前最新一条」去补界线（那样会漏掉中间的历史）。</p>
 *
 * <h3>★ 为什么提交要带 CAS</h3>
 * <p>{@link #commitBackground} 用「期望的旧游标」去推进游标：
 * 影响行数不是 1 ⇒ 说明<b>别人已经推进过了</b> ⇒ 本批放弃。
 * ⇒ <b>多实例部署时，锁只是优化，CAS 才是正确性保证。</b></p>
 */
public interface LongTermMemoryRepository {

    /**
     * 当前有效记忆（{@code invalid_at IS NULL}），按写入顺序。
     */
    List<LongTermMemoryItem> listActiveItems(String userId);

    /**
     * 读游标行。
     *
     * @return 游标行；<b>没有游标行时返回 null</b>（调用方应放弃本轮学习）；
     *         行存在但 {@code lastMessageId} 为 null = 「还没推进过」（第一次学习的正常状态）
     */
    LongTermMemoryCursor loadCursor(String userId);

    /**
     * 确保游标行存在（幂等）。
     */
    void ensureCursor(String userId);

    /**
     * ★ 站 32 阶段三：<b>用户主动删除一条记忆</b>。
     *
     * <p>★ 数据库实现走「失效」（{@code invalid_at = now()}）而不是物理删
     * ⇒ 事后能查「什么时候被删的」；
     * 内存实现直接移除（进程内没有失效列，对用户可见的效果一致）。</p>
     *
     * @param id 记忆 id
     * @return true = 确实删掉了；false = 没有这条（或已失效）
     */
    boolean invalidate(String userId, String id);

    /**
     * ★ 站 32 阶段四：读用户的记忆开关。
     *
     * @return 开关状态；<b>从未设置过返回 null</b>（调用方按「默认允许」处理）
     */
    LongTermMemoryConsent loadConsent(String userId);

    /**
     * ★ 站 32 阶段四：写用户的记忆开关。
     */
    void saveConsent(String userId, boolean enabled);

    /**
     * ★ 站 32 阶段四：清空某个用户的<b>全部</b>记忆（用户说「把我记的关于我的东西全删了」）。
     *
     * @return 清掉多少条
     */
    int clearAll(String userId);

    /**
     * ★ 站 32 阶段六：<b>清空全部 + 推进游标</b>（原子）—— 修复「清空与在飞行的后台抽取」的竞态。
     *
     * <p><b>★ 为什么必须推进游标</b>：后台抽取器在飞行途中已经读到了旧游标 C 和一批发言；
     * 用户此时清空记忆 ⇒ 抽取器随后提交时，CAS 期望的仍是 C ⇒ <b>CAS 照样通过</b>
     * ⇒ 记忆被写回来 ⇒ 用户刚清空的东西又出现了（实测复现）。
     * <br>⇒ 清空时把游标推进到<b>当前水位</b>（最新一条用户消息 id）⇒
     * 在飞批次的 CAS 必然失败 ⇒ 那批被放弃。</p>
     *
     * <p>★ <b>语义上这也是对的</b>：用户说「把关于我的都删了」，
     * 那这批还没被学的发言也一并丢掉 ⇒ 游标推进过去正是这个意思。</p>
     *
     * <p>★ 必须<b>同一事务/同一临界区</b>：否则「清空」与「推进游标」之间
     * 仍可能挤进一个抽取批次。</p>
     *
     * @param userId     用户
     * @param nextCursor 新的游标值（当前水位）；<b>null = 只清空、不推进</b>（这个用户还没有消息）
     * @return 清掉多少条
     */
    int clearAllAndAdvanceCursor(String userId, String nextCursor);

    /**
     * ★ 站 32 阶段四：删除某个用户在给定时间<b>之前</b>写入的记忆（保留期清理）。
     *
     * @return 删掉多少条
     */
    int deleteExpiredBefore(String userId, java.time.LocalDateTime before);

    /**
     * ★ 站 32 阶段五：<b>立即写入</b>（不推进游标）。
     *
     * <p>★ 为什么单独一条路径：游标是「后台抽取学到哪了」的水位；
     * 工具写入的内容<b>不在消息流里</b> ⇒ 推进游标会把那批发言标记成「已学」而实际没学
     * ⇒ 工具写入<b>只应用编辑、不碰游标</b>。</p>
     *
     * @param edit 编辑计划
     * @return 实际写入/删除的条数
     */
    int commitNow(String userId, LongTermMemoryEdit edit);

    /**
     * 提交一批后台学习的结果：<b>CAS 推进游标 + 应用编辑</b>，同一事务。
     *
     * @param userId       用户
     * @param expectedCursor 期望的旧游标（null = 还没有游标值）
     * @param nextCursor   新的游标（本批最后一条消息的 id）
     * @param edit         编辑计划
     * @return true = 提交成功；false = 游标已被别人推进过（<b>本批放弃</b>）
     */
    boolean commitBackground(String userId, String expectedCursor, String nextCursor,
                             LongTermMemoryEdit edit);
}
