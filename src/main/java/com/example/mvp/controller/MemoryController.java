package com.example.mvp.controller;

import com.example.mvp.agent.middleware.RedactionMiddleware;
import com.example.mvp.config.LongTermMemoryProperties;
import com.example.mvp.common.ErrorCode;
import com.example.mvp.common.Result;
import com.example.mvp.exception.ClientException;
import com.example.mvp.memory.LongTermMemoryItem;
import com.example.mvp.memory.LongTermMemoryRepository;
import com.example.mvp.security.AuthInterceptor;
import com.example.mvp.security.CurrentUserContext;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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

    public MemoryController(LongTermMemoryRepository repository, LongTermMemoryProperties properties) {
        this.repository = repository;
        this.properties = properties;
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
