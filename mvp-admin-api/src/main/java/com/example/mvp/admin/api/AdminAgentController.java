package com.example.mvp.admin.api;

import com.example.mvp.agent.agent.AgentService;
import com.example.mvp.agent.entity.AgentDO;
import com.example.mvp.agent.prompt.PromptSlotService;
import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.identity.security.RequireAdmin;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 112（批次 B）：<b>智能体管理</b>端点。
 *
 * <h3>★ 为什么必须 ADMIN</h3>
 * <p>智能体决定「系统以什么身份、什么口吻说话」⇒ 改它等于改整个系统的行为，
 * 和提示词槽位一样敏感（比知识库写侧更敏感）。</p>
 *
 * <h3>★ 槽位为什么挂在智能体下面</h3>
 * <p>槽位键 = 前缀 + 基础键 ⇒ 每个智能体有自己的两个槽位
 * （{@code system.core} / {@code system.policy.override}），
 * 默认智能体前缀为空 ⇒ 沿用既有那两行 ⇒ <b>老数据不用搬、行为不变</b>。</p>
 */
@RestController
@RequestMapping("/api/admin/agents")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AdminAgentController {

    private final AgentService agents;
    private final PromptSlotService slots;

    public AdminAgentController(AgentService agents, PromptSlotService slots) {
        this.agents = agents;
        this.slots = slots;
    }

    /** 列出全部智能体（★ 激活的在最前）。 */
    @GetMapping
    public Result<Map<String, Object>> list() {
        List<Map<String, Object>> rows = new ArrayList<>();
        AgentDO active = agents.active();
        for (AgentDO agent : agents.list()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", agent.getId());
            row.put("name", agent.getName());
            row.put("description", agent.getDescription());
            row.put("promptPrefix", agent.getPromptPrefix());
            row.put("active", agent.getActive() != null && agent.getActive() == 1);
            row.put("createdBy", agent.getCreatedBy());
            row.put("createTime", agent.getCreateTime());
            row.put("updateTime", agent.getUpdateTime());
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("activeId", active == null ? null : active.getId());
        out.put("口径", "★ 同一时刻至多一个「激活」；激活后【新建会话】立即用它的槽位；"
                + "★ 槽位键 = 前缀 + 基础键（默认智能体前缀为空 ⇒ 用 system.core / system.policy.override）");
        return Result.success(out);
    }

    /** 新建智能体。 */
    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody AgentRequest request,
                                               jakarta.servlet.http.HttpServletRequest httpRequest) {
        AgentDO agent = agents.create(request.name(), request.description(), request.promptPrefix(),
                AuthInterceptor.currentUserId(httpRequest));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", agent.getId());
        out.put("name", agent.getName());
        out.put("promptPrefix", agent.getPromptPrefix());
        out.put("active", false);
        return Result.success(out);
    }

    /** 改名称与描述（★ 前缀不可改）。 */
    @PutMapping("/{id}")
    public Result<Map<String, Object>> update(@PathVariable String id, @RequestBody AgentRequest request) {
        AgentDO agent = agents.update(id, request.name(), request.description());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", agent.getId());
        out.put("name", agent.getName());
        out.put("description", agent.getDescription());
        return Result.success(out);
    }

    /** 删一个（★ 激活中的不能删）。 */
    @DeleteMapping("/{id}")
    public Result<Map<String, Object>> delete(@PathVariable String id) {
        agents.delete(id);
        return Result.success(Map.of("id", id, "ok", true));
    }

    /** 激活一个（★ 其余自动置 0；新会话立即生效）。 */
    @PostMapping("/{id}/activate")
    public Result<Map<String, Object>> activate(@PathVariable String id) {
        AgentDO agent = agents.activate(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", agent.getId());
        out.put("active", true);
        out.put("口径", "★ 激活后【新建会话】立即用这套人设；已有会话不受影响");
        return Result.success(out);
    }

    /** 某个智能体的槽位（★ 内置值 + 当前值 + 是否被改过）。 */
    @GetMapping("/{id}/prompts")
    public Result<Map<String, Object>> prompts(@PathVariable String id) {
        AgentDO agent = agents.require(id);
        List<Map<String, Object>> rows = slots.list(agent.getPromptPrefix());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("agentId", agent.getId());
        out.put("agentName", agent.getName());
        out.put("promptPrefix", agent.getPromptPrefix());
        out.put("口径", "★ 「内置值」是代码里的那份；「当前值」= 有覆盖用覆盖、没有用内置；"
                + "★ 改动对【新建会话】立即生效");
        return Result.success(out);
    }

    /** 保存某个智能体的槽位（★ 空内容 = 回到内置值）。 */
    @PutMapping("/{id}/prompts/{slotKey}")
    public Result<Map<String, Object>> savePrompt(@PathVariable String id,
                                                  @PathVariable String slotKey,
                                                  @RequestBody SlotRequest request,
                                                  jakarta.servlet.http.HttpServletRequest httpRequest) {
        AgentDO agent = agents.require(id);
        slots.save(agent.getPromptPrefix(), baseKeyOf(slotKey), request.content(),
                AuthInterceptor.currentUserId(httpRequest));
        return Result.success(Map.of("slotKey", slotKey, "ok", true));
    }

    /** 恢复某个智能体的槽位默认值。 */
    @PostMapping("/{id}/prompts/{slotKey}/reset")
    public Result<Map<String, Object>> resetPrompt(@PathVariable String id, @PathVariable String slotKey) {
        AgentDO agent = agents.require(id);
        slots.reset(agent.getPromptPrefix(), baseKeyOf(slotKey));
        return Result.success(Map.of("slotKey", slotKey, "ok", true));
    }

    /**
     * 从「带前缀的槽位键」里取回基础键。
     *
     * <p>★ 为什么要这一层：前端传的是<b>完整键</b>（{@code refund.system.core}），
     * 而服务层的接口按「前缀 + 基础键」设计 ⇒ 这里把基础键还原出来，
     * 免得前端算前缀、服务层又算一遍（两处真相必然漂）。</p>
     */
    private static String baseKeyOf(String slotKey) {
        String key = slotKey == null ? "" : slotKey.trim();
        if (key.endsWith(PromptSlotService.SLOT_SYSTEM_CORE)) {
            return PromptSlotService.SLOT_SYSTEM_CORE;
        }
        if (key.endsWith(PromptSlotService.SLOT_POLICY_OVERRIDE)) {
            return PromptSlotService.SLOT_POLICY_OVERRIDE;
        }
        return key;
    }

    /** 新建 / 改智能体的请求体。 */
    public record AgentRequest(String name, String description, String promptPrefix) {
    }

    /** 槽位内容请求体。 */
    public record SlotRequest(String content) {
    }
}
