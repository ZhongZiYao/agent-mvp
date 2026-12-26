package com.example.mvp.agent.skill;

import com.example.mvp.agent.mapper.ToolGroupConfigMapper;
import com.example.mvp.agent.tool.ToolGroups;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 113（批次 C）：<b>技能（工具组）配置</b>。
 *
 * <h3>★ 它接进了生效链路（这一站最要紧的一件）</h3>
 * <p>工具组以前是写死的常量 ⇒ 「停用退款工具」要改代码 + 发版。
 * 现在：</p>
 * <ol>
 *   <li>{@link #enabledGroups()} ⇒ <b>停用的组不进默认激活面</b>；</li>
 *   <li>{@code ToolScopeMiddleware} 在路由结果里<b>剔除停用的组</b>
 *       ⇒ 模型既看不到它的 schema，也调不到它。</li>
 * </ol>
 *
 * <h3>★ 降级纪律</h3>
 * <p>读不到配置（表不存在 / 数据库不可用 / 一行都没有）⇒ <b>全部组按启用、默认激活组按代码里的常量</b>
 * ⇒ 行为与「加这张表之前」完全一致 ⇒ 配置是增益，不是依赖。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class ToolGroupConfigService {

    private final ToolGroupConfigMapper mapper;
    private final ObjectMapper json = new ObjectMapper();

    public ToolGroupConfigService(ToolGroupConfigMapper mapper) {
        this.mapper = mapper;
    }

    /** 全部配置（★ 读不到就当空 ⇒ 降级到代码里的默认）。 */
    public Map<String, ToolGroupConfigDO> configs() {
        Map<String, ToolGroupConfigDO> out = new LinkedHashMap<>();
        try {
            for (ToolGroupConfigDO row : mapper.listAll()) {
                out.put(row.getGroupName(), row);
            }
        } catch (Exception e) {
            // 读不到 ⇒ 空 ⇒ 下面的降级分支接管
        }
        return out;
    }

    /** 这个组是不是启用着（★ 没有配置 ⇒ 算启用）。 */
    public boolean isEnabled(String group) {
        if (group == null) {
            return true;
        }
        ToolGroupConfigDO row = configs().get(group);
        if (row == null || row.getEnabled() == null) {
            return true;
        }
        return row.getEnabled() == 1;
    }

    /** 启用着的组（★ 降级 ⇒ 全部组）。 */
    public List<String> enabledGroups() {
        Map<String, ToolGroupConfigDO> configs = configs();
        if (configs.isEmpty()) {
            return ToolGroups.ALL;
        }
        List<String> out = new ArrayList<>();
        for (String group : ToolGroups.ALL) {
            ToolGroupConfigDO row = configs.get(group);
            if (row == null || row.getEnabled() == null || row.getEnabled() == 1) {
                out.add(group);
            }
        }
        return out.isEmpty() ? ToolGroups.ALL : out;
    }

    /** 默认激活的组（★ 降级 ⇒ 代码里的常量）。 */
    public List<String> defaultActiveGroups() {
        Map<String, ToolGroupConfigDO> configs = configs();
        if (configs.isEmpty()) {
            return ToolGroups.DEFAULT_ACTIVE;
        }
        List<String> out = new ArrayList<>();
        for (String group : ToolGroups.ALL) {
            ToolGroupConfigDO row = configs.get(group);
            if (row != null && row.getDefaultActive() != null && row.getDefaultActive() == 1
                    && (row.getEnabled() == null || row.getEnabled() == 1)) {
                out.add(group);
            }
        }
        return out.isEmpty() ? ToolGroups.DEFAULT_ACTIVE : out;
    }

    /** 某个组绑定的意图（★ 没有配置 ⇒ 空）。 */
    public List<String> boundIntents(String group) {
        ToolGroupConfigDO row = configs().get(group);
        return row == null ? List.of() : parseArray(row.getBoundIntents());
    }

    /** 某个组的工具清单（★ 没有配置 ⇒ 空）。 */
    public List<String> toolsOf(String group) {
        ToolGroupConfigDO row = configs().get(group);
        return row == null ? List.of() : parseArray(row.getTools());
    }

    /** 保存配置（★ 不存在的组会补一行）。 */
    public void save(String group, String label, boolean enabled, boolean defaultActive,
                     List<String> boundIntents, List<String> tools, String operator) {
        ToolGroupConfigDO row = new ToolGroupConfigDO();
        row.setGroupName(group);
        row.setLabel(label == null || label.isBlank() ? group : label.trim());
        row.setEnabled(enabled ? 1 : 0);
        row.setDefaultActive(defaultActive ? 1 : 0);
        row.setBoundIntents(toJson(boundIntents));
        row.setTools(toJson(tools));
        row.setUpdatedBy(operator);
        mapper.upsertConfig(row);
    }

    /** 管理端视图：每个组一行（★ 配置缺失的组也列出来，便于运营看清全貌）。 */
    public List<Map<String, Object>> listForAdmin() {
        Map<String, ToolGroupConfigDO> configs = configs();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String group : ToolGroups.ALL) {
            ToolGroupConfigDO row = configs.get(group);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("group", group);
            item.put("label", row == null ? group : row.getLabel());
            item.put("enabled", row == null || row.getEnabled() == null || row.getEnabled() == 1);
            item.put("defaultActive", row != null && row.getDefaultActive() != null
                    && row.getDefaultActive() == 1);
            item.put("boundIntents", row == null ? List.of() : parseArray(row.getBoundIntents()));
            item.put("tools", row == null ? List.of() : parseArray(row.getTools()));
            item.put("updatedBy", row == null ? null : row.getUpdatedBy());
            item.put("updateTime", row == null ? null : row.getUpdateTime());
            item.put("configured", row != null);
            rows.add(item);
        }
        return rows;
    }

    /** 解析 jsonb 数组文本（★ 解析不了就当空数组）。 */
    private List<String> parseArray(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(text, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 序列化成 jsonb 文本。 */
    private String toJson(List<String> values) {
        try {
            return json.writeValueAsString(values == null ? List.of() : values);
        } catch (Exception e) {
            return "[]";
        }
    }
}
