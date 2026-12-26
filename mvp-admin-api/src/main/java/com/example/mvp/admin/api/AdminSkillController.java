package com.example.mvp.admin.api;

import com.example.mvp.agent.entity.SkillDO;
import com.example.mvp.agent.skill.SkillService;
import com.example.mvp.agent.tool.ToolCatalog;
import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.identity.security.RequireAdmin;
import io.agentscope.core.tool.ToolGroup;
import io.agentscope.core.tool.Toolkit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ★ 站 114（批次 C 重做）：<b>技能（Skill）管理</b>端点。
 *
 * <h3>★ 技能是什么</h3>
 * <p>一份<b>写给模型看的办事手册</b>：名称 + 标识 + <b>适用场景</b> + <b>正文（Markdown）</b>
 * + 勾选「加载后解锁的工具」。</p>
 * <ul>
 *   <li><b>清单</b>（名称 + 适用场景）每轮在上下文里 ⇒ 模型知道该用哪本；</li>
 *   <li><b>正文</b>只在模型主动调 {@code load_skill} 时进上下文；</li>
 *   <li>勾选的<b>工具在加载前不露给模型</b>（加载后才解锁）。</li>
 * </ul>
 *
 * <h3>★ 为什么必须 ADMIN</h3>
 * <p>技能正文 = <b>模型的行为手册</b> ⇒ 改它等于改系统怎么做事
 * （比提示词槽位更敏感：它直接规定「先问什么、再调哪个工具」）。</p>
 */
@RestController
@RequestMapping("/api/admin/skills")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AdminSkillController {

    private final SkillService skills;

    public AdminSkillController(SkillService skills) {
        this.skills = skills;
    }

    /** 技能列表（★ 不带正文 —— 正文只在详情里给）。 */
    @GetMapping
    public Result<Map<String, Object>> list() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", skills.listForAdmin());
        out.put("口径", "★ 「适用场景」每轮随技能清单给模型 ⇒ 它决定模型会不会展开正文；"
                + "★ 勾选的工具在【加载手册前】不出现给模型");
        return Result.success(out);
    }

    /** 技能详情（★ 带正文）。 */
    @GetMapping("/{code}")
    public Result<Map<String, Object>> detail(@PathVariable String code) {
        SkillDO skill = skills.findByCode(code);
        if (skill == null) {
            return Result.success(Map.of("found", false));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("found", true);
        out.put("skillCode", skill.getSkillCode());
        out.put("name", skill.getName());
        out.put("description", skill.getDescription());
        out.put("content", skill.getContent() == null ? "" : skill.getContent());
        out.put("toolIds", skills.toolIdsOf(skill));
        out.put("sortOrder", skill.getSortOrder());
        out.put("enabled", skill.getEnabled() != null && skill.getEnabled() == 1);
        out.put("updatedBy", skill.getUpdatedBy());
        out.put("updateTime", skill.getUpdateTime());
        return Result.success(out);
    }

    /**
     * 工具选项（★ 技能页勾工具用）。
     *
     * <p>★ 用【真实的工具目录】而不是写死的清单 ⇒ 加工具后这里自动多一项，
     * 不会出现「勾了一个不存在的工具」。</p>
     */
    @GetMapping("/tool-options")
    public Result<List<Map<String, Object>>> toolOptions() {
        Toolkit toolkit = ToolCatalog.registerAllForTest();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String group : com.example.mvp.agent.tool.ToolGroups.ALL) {
            ToolGroup toolGroup = toolkit.getToolGroup(group);
            if (toolGroup == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("group", group);
            item.put("label", toolGroup.getDescription());
            item.put("tools", new ArrayList<>(toolGroup.getTools()));
            rows.add(item);
        }
        return Result.success(rows);
    }

    /** 新建技能。 */
    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody SkillRequest request,
                                             jakarta.servlet.http.HttpServletRequest httpRequest) {
        skills.validate(request.skillCode(), request.name(), request.description(), request.content(),
                request.toolIds(), knownTools());
        SkillDO skill = skills.create(request.skillCode(), request.name(), request.description(),
                request.content(), request.toolIds(), request.sortOrder(),
                request.enabled() == null || request.enabled(), AuthInterceptor.currentUserId(httpRequest));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("skillCode", skill.getSkillCode());
        return Result.success(out);
    }

    /** 改技能（★ 标识不可改 ⇒ 请求体里的 skillCode 只用于定位）。 */
    @PutMapping("/{code}")
    public Result<Map<String, Object>> update(@PathVariable String code,
                                              @RequestBody SkillRequest request,
                                              jakarta.servlet.http.HttpServletRequest httpRequest) {
        skills.validate(code, request.name(), request.description(), request.content(),
                request.toolIds(), knownTools());
        SkillDO skill = skills.update(code, request.name(), request.description(), request.content(),
                request.toolIds(), request.sortOrder(), request.enabled(),
                AuthInterceptor.currentUserId(httpRequest));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("skillCode", skill.getSkillCode());
        return Result.success(out);
    }

    /** 删技能。 */
    @DeleteMapping("/{code}")
    public Result<Map<String, Object>> delete(@PathVariable String code) {
        skills.delete(code);
        return Result.success(Map.of("skillCode", code, "ok", true));
    }

    /** 启用 / 停用。 */
    @PostMapping("/{code}/enabled")
    public Result<Map<String, Object>> setEnabled(@PathVariable String code,
                                                  @RequestParam boolean enabled) {
        SkillDO skill = skills.setEnabled(code, enabled);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("skillCode", skill.getSkillCode());
        out.put("enabled", enabled);
        return Result.success(out);
    }

    /** 已知工具名集合（★ 校验「勾的工具真的存在」用）。 */
    private Set<String> knownTools() {
        Set<String> names = new LinkedHashSet<>();
        Toolkit toolkit = ToolCatalog.registerAllForTest();
        for (String group : com.example.mvp.agent.tool.ToolGroups.ALL) {
            ToolGroup toolGroup = toolkit.getToolGroup(group);
            if (toolGroup != null) {
                names.addAll(toolGroup.getTools());
            }
        }
        return names;
    }

    /** 技能的保存请求体。 */
    public record SkillRequest(
            String skillCode,
            String name,
            String description,
            String content,
            List<String> toolIds,
            Integer sortOrder,
            Boolean enabled) {
    }
}
