package com.example.mvp.agent.memory;

import com.example.mvp.agent.config.LongTermMemoryProperties;
import com.example.mvp.core.context.CurrentUserContext;
import com.example.mvp.agent.mapper.LongTermMemoryCursorMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * ★ 站 32 阶段四：<b>长期记忆的保留期清理</b>。
 *
 * <h3>★ 为什么必须有</h3>
 * <p>长期记忆是<b>从用户自己的话里抽出来的个人信息</b>。
 * 没有保留期 ⇒ 它会<b>无限期留存</b> ⇒ 这是合规硬伤，不是「最佳实践」问题。<br>
 * 生产级客服系统的做法是 L2/L3 <b>180 天</b>、撤回记录 <b>2555 天</b>（≈7 年，留撤回证明）。</p>
 *
 * <h3>★ 本项目的实现取舍</h3>
 * <ul>
 *   <li><b>逐用户清理</b>，不搞跨租户扫描 —— 本项目是单租户 demo，
 *       用户列表从<b>游标表</b>取（它在 DAO 过滤白名单里 ⇒ 能全表查）；
 *       而「有记忆 ⇒ 必有游标行」（记忆只能由学习器写，学习器先 ensureCursor）⇒ 列表不漏。</li>
 *   <li><b>按用户带身份执行</b>：记忆表不在白名单 ⇒ 拦截器会补 {@code user_id}
 *       ⇒ 清理必须带着该用户的身份跑。</li>
 *   <li><b>清理失败不影响对话</b>（fail-open）：清理是后台任务，
 *       下一轮还会再试 ⇒ 不必 fail-closed。</li>
 * </ul>
 */
@Component
public class LongTermMemoryRetentionService {

    private static final Logger log = LoggerFactory.getLogger(LongTermMemoryRetentionService.class);

    private final LongTermMemoryRepository repository;
    /** ★ 内存模式（默认）下没有这个 bean ⇒ 用 ObjectProvider，拿不到就跳过清理。 */
    private final ObjectProvider<LongTermMemoryCursorMapper> cursorMapperProvider;
    private final LongTermMemoryProperties properties;

    public LongTermMemoryRetentionService(LongTermMemoryRepository repository,
                                          ObjectProvider<LongTermMemoryCursorMapper> cursorMapperProvider,
                                          LongTermMemoryProperties properties) {
        this.repository = repository;
        this.cursorMapperProvider = cursorMapperProvider;
        this.properties = properties;
    }

    /**
     * 定时清理过期记忆。
     *
     * <p>⚠️ <b>默认关闭</b>：本项目是 demo，长期记忆本身默认关；
     * 开着长期记忆时若不配保留期，记忆会一直留着 —— 所以「开着记忆」与「开着保留期」
     * 是两件要一起决定的事。</p>
     */
    @Scheduled(fixedDelayString = "${mvp.long-term-memory.cleanup-interval-ms:3600000}",
            initialDelayString = "${mvp.long-term-memory.cleanup-initial-delay-ms:60000}")
    public void cleanup() {
        if (!properties.resolvedEnabled() || !properties.resolvedCleanupEnabled()) {
            return;
        }
        int days = properties.resolvedRetentionDays();
        if (days <= 0) {
            // ★ 启动自检：配了保留期却是非正数 ⇒ 直接抛，不让它静默变成「永不过期」
            throw new IllegalStateException("mvp.long-term-memory.retention-days 必须是正数，当前: " + days);
        }
        LocalDateTime before = LocalDateTime.now().minusDays(days);
        int total = 0;
        for (String userId : listKnownUsers()) {
            try {
                int removed = CurrentUserContext.callWith(userId,
                        () -> repository.deleteExpiredBefore(userId, before));
                total += removed;
                if (removed > 0) {
                    log.info("[memory] 保留期清理：用户 {} 删除 {} 条（早于 {}）", userId, removed, before);
                }
            } catch (RuntimeException e) {
                // ★ 清理失败不影响其他用户，也不影响对话（下一轮还会再试）
                log.warn("[memory] 保留期清理失败，userId={}", userId, e);
            }
        }
        if (total > 0) {
            log.info("[memory] 保留期清理完成：共删除 {} 条，保留期 {} 天", total, days);
        }
    }

    /**
     * 有记忆的用户列表 —— 从<b>游标表</b>取。
     *
     * <p>★ 为什么不是从记忆表取：记忆表<b>不在</b> DAO 过滤白名单里
     * ⇒ 查它会被自动补上 {@code AND user_id = 当前身份} ⇒ 拿不到全量列表。<br>
     * ⇒ 游标表在白名单里（主键就是 user_id，没有这一列）⇒ 可以全表查。</p>
     */
    private List<String> listKnownUsers() {
        LongTermMemoryCursorMapper cursorMapper = cursorMapperProvider == null
                ? null : cursorMapperProvider.getIfAvailable();
        if (cursorMapper == null) {
            // ★ 内存模式：没有游标表 ⇒ 用户列表无从得知 ⇒ 本轮跳过
            return List.of();
        }
        try {
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<
                    com.example.mvp.agent.entity.LongTermMemoryCursorDO> query =
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<>();
            return cursorMapper.selectList(query).stream()
                    .map(row -> row.getUserId())
                    .filter(java.util.Objects::nonNull)
                    .toList();
        } catch (RuntimeException e) {
            log.warn("[memory] 保留期清理：读用户列表失败，本轮跳过", e);
            return List.of();
        }
    }
}
