package com.example.mvp.admin.ops;

import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.identity.security.RequireAdmin;
import com.example.mvp.agent.prompt.PromptSlotService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * ★ 站 104：<b>提示词槽位</b>的管理端点。
 *
 * <h3>★ 为什么这些端点必须 ADMIN</h3>
 * <p>提示词是<b>全局配置</b>，改它 = 改整个系统的说话方式
 * ⇒ 任何登录用户都能改 = 提示注入的放大器（比知识库写侧更敏感）。</p>
 */
@RestController
@RequestMapping("/api/admin/prompts")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AdminPromptController {

    private final PromptSlotService slots;

    public AdminPromptController(PromptSlotService slots) {
        this.slots = slots;
    }

    /** 列出全部槽位（★ 内置值 + 当前值 + 是否被改过）。 */
    @GetMapping
    public Result<Map<String, Object>> list() {
        List<Map<String, Object>> rows = slots.list();
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("rows", rows);
        out.put("口径", "★ 「内置值」是代码里的那份；「当前值」= 有覆盖用覆盖、没有用内置；"
                + "★ 改动对【新建会话】立即生效");
        return Result.success(out);
    }

    /** 保存覆盖（★ 空内容 = 回到内置值）。 */
    @PutMapping("/{slotKey}")
    public Result<Map<String, Object>> save(@PathVariable String slotKey,
                                            @RequestBody SlotRequest request,
                                            jakarta.servlet.http.HttpServletRequest httpRequest) {
        slots.save(slotKey, request.content(), AuthInterceptor.currentUserId(httpRequest));
        return Result.success(Map.of("slotKey", slotKey, "ok", true));
    }

    /** 恢复默认。 */
    @PostMapping("/{slotKey}/reset")
    public Result<Map<String, Object>> reset(@PathVariable String slotKey) {
        slots.reset(slotKey);
        return Result.success(Map.of("slotKey", slotKey, "ok", true));
    }

    /** 槽位内容请求体。 */
    public record SlotRequest(String content) {
    }
}
