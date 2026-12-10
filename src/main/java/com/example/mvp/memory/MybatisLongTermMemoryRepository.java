package com.example.mvp.memory;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.mvp.dao.entity.LongTermMemoryDO;
import com.example.mvp.dao.mapper.LongTermMemoryCursorMapper;
import com.example.mvp.dao.mapper.LongTermMemoryMapper;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * MyBatis-Plus 实现 —— 生产路径（{@code mvp.chat-log.store=jdbc}）。
 *
 * <p><b>★ 提交是事务的</b>：「CAS 推进游标」与「应用编辑」必须同生共死 ——
 * 否则会出现「游标推进了但记忆只写了一半」的中间态，
 * 那批内容既没记下来、也不会再学一次（游标已经过去了）⇒ 永久丢失。</p>
 *
 * <p>⚠️ <b>需要身份上下文</b>：{@code cs_long_term_memory} 不在 DAO 过滤白名单里
 * ⇒ 拦截器会用 {@code CurrentUserContext.require()} 补条件
 * ⇒ <b>没有身份会直接抛异常</b>（fail-closed，绝不放开全表）。</p>
 */
public class MybatisLongTermMemoryRepository implements LongTermMemoryRepository {

    private final LongTermMemoryMapper memoryMapper;
    private final LongTermMemoryCursorMapper cursorMapper;
    private final com.example.mvp.dao.mapper.LongTermMemoryConsentMapper consentMapper;

    /** 事务模板；没有事务管理器时为 null（此时不保证原子性）。 */
    private final TransactionTemplate transactionTemplate;

    public MybatisLongTermMemoryRepository(LongTermMemoryMapper memoryMapper,
                                            LongTermMemoryCursorMapper cursorMapper,
                                            com.example.mvp.dao.mapper.LongTermMemoryConsentMapper consentMapper,
                                            TransactionTemplate transactionTemplate) {
        this.memoryMapper = memoryMapper;
        this.cursorMapper = cursorMapper;
        this.consentMapper = consentMapper;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public List<LongTermMemoryItem> listActiveItems(String userId) {
        return memoryMapper.selectList(Wrappers.lambdaQuery(LongTermMemoryDO.class)
                        .eq(LongTermMemoryDO::getUserId, userId)
                        .isNull(LongTermMemoryDO::getInvalidAt)
                        .orderByAsc(LongTermMemoryDO::getCreateTime)
                        .orderByAsc(LongTermMemoryDO::getId))
                .stream()
                .map(row -> new LongTermMemoryItem(String.valueOf(row.getId()), row.getContent(),
                        row.getCategory() == null ? LongTermMemoryItem.classify(row.getContent())
                                : LongTermMemoryItem.Category.parse(row.getCategory()),
                        row.getSourceType(), row.getSourceMessageId(), row.getExpressedAt()))
                .toList();
    }

    @Override
    public LongTermMemoryCursor loadCursor(String userId) {
        var row = cursorMapper.selectOne(Wrappers.lambdaQuery(
                com.example.mvp.dao.entity.LongTermMemoryCursorDO.class)
                .eq(com.example.mvp.dao.entity.LongTermMemoryCursorDO::getUserId, userId));
        // ★ 行不存在 ⇒ null；行存在但还没推进 ⇒ lastMessageId 为 null（两者含义不同）
        return row == null ? null : new LongTermMemoryCursor(userId, row.getLastMessageId());
    }

    @Override
    public LongTermMemoryConsent loadConsent(String userId) {
        var row = consentMapper.selectOne(Wrappers.lambdaQuery(
                com.example.mvp.dao.entity.LongTermMemoryConsentDO.class)
                .eq(com.example.mvp.dao.entity.LongTermMemoryConsentDO::getUserId, userId));
        if (row == null) {
            return null;
        }
        return new LongTermMemoryConsent(userId,
                row.getEnabled() == null || row.getEnabled(), row.getUpdatedAt());
    }

    @Override
    public void saveConsent(String userId, boolean enabled) {
        consentMapper.upsert(userId, enabled);
    }

    @Override
    public int clearAll(String userId) {
        return memoryMapper.delete(Wrappers.lambdaQuery(LongTermMemoryDO.class)
                .eq(LongTermMemoryDO::getUserId, userId));
    }

    @Override
    public int clearAllAndAdvanceCursor(String userId, String nextCursor) {
        // ★ 同一事务：清空与推进游标之间不能挤进一个抽取批次
        if (transactionTemplate == null) {
            return doClearAllAndAdvance(userId, nextCursor);
        }
        Integer result = transactionTemplate.execute(status -> doClearAllAndAdvance(userId, nextCursor));
        return result == null ? 0 : result;
    }

    private int doClearAllAndAdvance(String userId, String nextCursor) {
        int removed = memoryMapper.delete(Wrappers.lambdaQuery(LongTermMemoryDO.class)
                .eq(LongTermMemoryDO::getUserId, userId));
        if (nextCursor != null) {
            // 游标行【保留】：删掉会让下次学习从头重来 ⇒ 历史被重学一遍
            cursorMapper.advance(userId, currentCursor(userId), nextCursor);
        }
        return removed;
    }

    /** 当前游标值（拿不到就当 null ⇒ advance 会失败 ⇒ 内存实现里也一样：拿不到就不推进）。 */
    private String currentCursor(String userId) {
        var row = cursorMapper.selectOne(Wrappers.lambdaQuery(
                com.example.mvp.dao.entity.LongTermMemoryCursorDO.class)
                .eq(com.example.mvp.dao.entity.LongTermMemoryCursorDO::getUserId, userId));
        return row == null ? null : row.getLastMessageId();
    }

    @Override
    public int deleteExpiredBefore(String userId, java.time.LocalDateTime before) {
        return memoryMapper.delete(Wrappers.lambdaQuery(LongTermMemoryDO.class)
                .eq(LongTermMemoryDO::getUserId, userId)
                .lt(LongTermMemoryDO::getCreateTime, before));
    }

    @Override
    public void ensureCursor(String userId) {
        cursorMapper.insertIfAbsent(userId);
    }

    @Override
    public int commitNow(String userId, LongTermMemoryEdit edit) {
        if (transactionTemplate == null) {
            return applyEdit(userId, edit);
        }
        Integer result = transactionTemplate.execute(status -> applyEdit(userId, edit));
        return result == null ? 0 : result;
    }

    /** 应用编辑（不含游标推进）—— 返回影响条数。 */
    private int applyEdit(String userId, LongTermMemoryEdit edit) {
        if (edit.clearAll()) {
            return memoryMapper.delete(Wrappers.lambdaQuery(LongTermMemoryDO.class)
                    .eq(LongTermMemoryDO::getUserId, userId));
        }
        int touched = 0;
        for (String id : edit.deleteIds()) {
            requireHit(memoryMapper.invalidate(userId, Long.parseLong(id)), "删除 " + id);
            touched++;
        }
        for (LongTermMemoryEdit.Update update : edit.updates()) {
            requireHit(memoryMapper.updateContent(userId, Long.parseLong(update.id()), update.content(),
                            update.category() == null ? null : update.category().name(),
                            LongTermMemoryItem.SOURCE_BACKGROUND, update.sourceMessageId(), update.expressedAt()),
                    "修改 " + update.id());
            touched++;
        }
        for (LongTermMemoryEdit.Addition addition : edit.additions()) {
            LongTermMemoryDO row = new LongTermMemoryDO();
            row.setUserId(userId);
            row.setContent(addition.content());
            row.setCategory(addition.category() == null ? null : addition.category().name());
            row.setSourceType(LongTermMemoryItem.SOURCE_BACKGROUND);
            row.setSourceMessageId(addition.sourceMessageId());
            row.setExpressedAt(addition.expressedAt());
            requireHit(memoryMapper.insert(row), "新增");
            touched++;
        }
        return touched;
    }

    @Override
    public boolean commitBackground(String userId, String expectedCursor, String nextCursor,
                                    LongTermMemoryEdit edit) {
        if (transactionTemplate == null) {
            return doCommit(userId, expectedCursor, nextCursor, edit);
        }
        Boolean result = transactionTemplate.execute(status ->
                doCommit(userId, expectedCursor, nextCursor, edit));
        return Boolean.TRUE.equals(result);
    }

    /** 事务体：先 CAS 推进游标，再应用编辑。 */
    private boolean doCommit(String userId, String expectedCursor, String nextCursor,
                             LongTermMemoryEdit edit) {
        int advanced = cursorMapper.advance(userId, expectedCursor, nextCursor);
        if (advanced != 1) {
            // ★ 游标已被别人推进过 ⇒ 本批放弃（不改任何记忆行）
            return false;
        }
        if (edit.clearAll()) {
            // ★ 用户明确要求清空全部 ⇒ 这一批的其他改动一律作废
            memoryMapper.delete(Wrappers.lambdaQuery(LongTermMemoryDO.class)
                    .eq(LongTermMemoryDO::getUserId, userId));
            return true;
        }
        for (String id : edit.deleteIds()) {
            requireHit(memoryMapper.invalidate(userId, Long.parseLong(id)), "删除 " + id);
        }
        for (LongTermMemoryEdit.Update update : edit.updates()) {
            requireHit(memoryMapper.updateContent(userId, Long.parseLong(update.id()), update.content(),
                            update.category() == null ? null : update.category().name(),
                            LongTermMemoryItem.SOURCE_BACKGROUND, update.sourceMessageId(), update.expressedAt()),
                    "修改 " + update.id());
        }
        for (LongTermMemoryEdit.Addition addition : edit.additions()) {
            LongTermMemoryDO row = new LongTermMemoryDO();
            row.setUserId(userId);
            row.setContent(addition.content());
            row.setCategory(addition.category() == null ? null : addition.category().name());
            row.setSourceType(LongTermMemoryItem.SOURCE_BACKGROUND);
            row.setSourceMessageId(addition.sourceMessageId());
            row.setExpressedAt(addition.expressedAt());
            requireHit(memoryMapper.insert(row), "新增");
        }
        return true;
    }

    private static void requireHit(int actual, String what) {
        if (actual != 1) {
            throw new IllegalStateException("长期记忆" + what + "影响行数 " + actual + "，预期 1");
        }
    }

    @Override
    public boolean invalidate(String userId, String id) {
        if (userId == null || id == null) {
            return false;
        }
        return memoryMapper.invalidate(userId, Long.parseLong(id)) == 1;
    }

    /** 当前有效记忆（测试用）。 */
    public List<String> contentsOf(String userId) {
        List<String> contents = new ArrayList<>();
        for (LongTermMemoryItem item : listActiveItems(userId)) {
            contents.add(item.content());
        }
        return contents;
    }

    /** 表达时间（工具方法）。 */
    static LocalDateTime now() {
        return LocalDateTime.now();
    }
}
