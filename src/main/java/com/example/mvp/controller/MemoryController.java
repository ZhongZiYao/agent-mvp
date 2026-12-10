package com.example.mvp.controller;

import com.example.mvp.agent.middleware.RedactionMiddleware;
import com.example.mvp.config.LongTermMemoryProperties;
import com.example.mvp.common.ErrorCode;
import com.example.mvp.common.Result;
import com.example.mvp.exception.ClientException;
import com.example.mvp.memory.LongTermMemoryConsent;
import com.example.mvp.memory.LongTermMemoryItem;
import com.example.mvp.memory.LongTermMemoryRepository;
import com.example.mvp.security.AuthInterceptor;
import com.example.mvp.security.CurrentUserContext;
import com.example.mvp.service.chatlog.ChatMessageStore;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 32 阶段三：<b>长期记忆的用户可见可删</b>。
 *
 * <h3>★ 为什么记忆必须「用户可见可删」</h3>
 * <p>长期记忆是<b>从用户自己的话里抽出来的</b> ⇒ 它会长期影响这个用户之后的每一次对话。
 * 如果用户看不到它、也删不掉它，那它就是「系统偷偷记着用户说过的话」——
 * <b>这不是产品该有的形状</b>。</p>
 *
 * <p>⇒ 提供两个接口：列出「系统记得我的什么」、删除其中一条。</p>
 *
 * <h3>★ 归属判定</h3>
 * <p>身份取自 {@link AuthInterceptor#currentUserId}（JWT），
 * <b>不接受客户端传 userId</b> ⇒ 天然不能删别人的记忆。
 * 而 DAO 层的用户过滤（拦截器自动补 {@code AND user_id = 当前身份}）是第二道保险。</p>
 */
@RestController
public class MemoryController {

    private static final Logger log = LoggerFactory.getLogger(MemoryController.class);

    private final LongTermMemoryRepository repository;
    private final LongTermMemoryProperties properties;
    /** ★ 站 32 阶段六：取「当前水位」用（清空时推进游标 ⇒ 让在飞行的抽取批次作废）。 */
    private final ChatMessageStore messageStore;

    public MemoryController(LongTermMemoryRepository repository,
                             LongTermMemoryProperties properties,
                             ChatMessageStore messageStore) {
        this.repository = repository;
        this.properties = properties;
        this.messageStore = messageStore;
    }

    /**
     * 列出当前用户的长期记忆。
     */
    @GetMapping("/api/memories")
    public Result<List<MemoryItem>> list(HttpServletRequest request) {
        String userId = AuthInterceptor.currentUserId(request);
        if (!properties.resolvedEnabled()) {
            // ⚠️ 开关关着时【明确报「未启用」】，而不是返回空列表 ——
            //   空列表有两种含义（「没记过」/「功能没开」），用户分不清。
            throw new ClientException(ErrorCode.MEMORY_DISABLED, "长期记忆未启用");
        }
        List<MemoryItem> items = new ArrayList<>();
        try {
            for (LongTermMemoryItem item : CurrentUserContext.callWith(userId,
                    () -> repository.listActiveItems(userId))) {
                items.add(new MemoryItem(item.id(), item.content(),
                        item.category() == null ? "PREFERENCE" : item.category().name(),
                        item.category() == null ? "偏好" : item.category().label(),
                        item.sourceType(), item.sourceMessageId(),
                        item.expressedAt() == null ? null : item.expressedAt().toString(),
                        item.expressedAt() == null ? null : item.expressedAt().toString()));
            }
        } catch (RuntimeException e) {
            log.warn("[memory] 记忆列表读取失败，userId={}", userId, e);
            return Result.success(List.of());
        }
        return Result.success(items);
    }

    /**
     * 删除一条自己的记忆。
     */
    @DeleteMapping("/api/memories/{id}")
    public Result<Void> delete(@PathVariable("id") String id, HttpServletRequest request) {
        String userId = AuthInterceptor.currentUserId(request);
        if (!properties.resolvedEnabled()) {
            throw new ClientException(ErrorCode.MEMORY_DISABLED, "长期记忆未启用");
        }
        boolean removed = CurrentUserContext.callWith(userId, () -> repository.invalidate(userId, id));
        if (!removed) {
            // ⚠️ 不区分「不存在」与「不是你的」—— 与会话归属校验同一口径，不泄露存在性
            throw new ClientException(ErrorCode.MEMORY_NOT_FOUND, "记忆不存在或无权删除");
        }
        log.info("[memory] 用户删除了一条记忆，userId={}, id={}", userId, id);
        return Result.success();
    }

    /**
     * ★ 站 32 阶段四：<b>清空全部记忆</b>（用户说「把我记的关于我的东西全删了」）。
     *
     * <p>逐条删做不到这件事 —— 用户根本说不出自己被记了哪几条。</p>
     */
    @DeleteMapping("/api/memories")
    public Result<Integer> clearAll(HttpServletRequest request) {
        String userId = AuthInterceptor.currentUserId(request);
        if (!properties.resolvedEnabled()) {
            throw new ClientException(ErrorCode.MEMORY_DISABLED, "长期记忆未启用");
        }
        // ★ 站 32 阶段六：清空【并推进游标】——
        //   不推进的话，正在飞行的后台抽取提交时 CAS 照样通过 ⇒ 记忆被写回来。
        Long latest = messageStore.findLatestUserMessageId(userId);
        int removed = CurrentUserContext.callWith(userId, () -> repository.clearAllAndAdvanceCursor(
                userId, latest == null ? null : String.valueOf(latest)));
        log.info("[memory] 用户清空了全部长期记忆，userId={}，清掉 {} 条，游标推进到 {}",
                userId, removed, latest);
        return Result.success(removed);
    }

    /**
     * ★ 站 32 阶段四：<b>读记忆开关</b>。
     */
    @GetMapping("/api/memories/consent")
    public Result<ConsentView> consent(HttpServletRequest request) {
        String userId = AuthInterceptor.currentUserId(request);
        LongTermMemoryConsent consent = CurrentUserContext.callWith(userId,
                () -> repository.loadConsent(userId));
        boolean enabled = consent == null || consent.enabled();
        return Result.success(new ConsentView(enabled,
                consent == null ? null : consent.updatedAt() == null
                        ? null : consent.updatedAt().toString()));
    }

    /**
     * ★ 站 32 阶段四：<b>开关记忆</b>（关 = 停止写入与注入，但【不清空】已有数据）。
     *
     * <p>⚠️ 与「清空全部」是<b>两个动作</b>：
     * ① 关开关 = 暂停（数据留着，用户可以再打开）；
     * ② 清空 = 擦除（数据没了）。</p>
     */
    @PutMapping("/api/memories/consent")
    public Result<ConsentView> setConsent(@RequestBody ConsentRequest body,
                                           HttpServletRequest request) {
        String userId = AuthInterceptor.currentUserId(request);
        if (!properties.resolvedEnabled()) {
            throw new ClientException(ErrorCode.MEMORY_DISABLED, "长期记忆未启用");
        }
        boolean enabled = body != null && Boolean.TRUE.equals(body.enabled());
        CurrentUserContext.callWith(userId, () -> {
            repository.saveConsent(userId, enabled);
            return null;
        });
        log.info("[memory] 用户{}了长期记忆，userId={}", enabled ? "开启" : "关闭", userId);
        return Result.success(new ConsentView(enabled, null));
    }

    /** 开关视图。 */
    public record ConsentView(boolean enabled, String updatedAt) {
    }

    /** 开关入参。 */
    public record ConsentRequest(Boolean enabled) {
    }

    /**
     * 一条记忆（出参）。
     *
     * @param id             记忆 id
     * @param content        记忆正文
     * @param category       分类（IDENTITY / PREFERENCE / CONSTRAINT）
     * @param categoryLabel  分类中文名（身份 / 偏好 / 约束）
     * @param sourceType     来源类型
     * @param sourceMessageId 来源消息号
     * @param expressedAt    表达时间
     * @param createdAt      写入时间
     */
    public record MemoryItem(String id, String content, String category, String categoryLabel,
                             String sourceType, String sourceMessageId,
                             String expressedAt, String createdAt) {
    }
}
