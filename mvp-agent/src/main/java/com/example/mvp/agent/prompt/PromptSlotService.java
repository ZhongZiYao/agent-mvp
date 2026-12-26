package com.example.mvp.agent.prompt;

import com.example.mvp.agent.entity.PromptSlotDO;
import com.example.mvp.agent.mapper.PromptSlotMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 104：<b>提示词按槽位配置</b>。
 *
 * <h3>★ 为什么值得做</h3>
 * <p>提示词写死在代码里 ⇒ 改一句话要【改代码 + 发版 + 重启】
 * ⇒ 运营临时加一条约束（比如「大促期间退款时效 15 天」）要等一次发布。
 * ⇒ 槽位化之后：<b>管理台改完，新建会话立即生效</b>（不用发版）。</p>
 *
 * <h3>★ 两个槽位</h3>
 * <ul>
 *   <li>{@code system.core} —— 系统提示词本体（默认取代码里的内置值）；</li>
 *   <li>{@code system.policy.override} —— <b>运营追加约束</b>（默认空），
 *       追加在提示词末尾 ⇒ 不动主体也能加临时规则。</li>
 * </ul>
 *
 * <h3>★ 降级纪律</h3>
 * <p>数据库不可用 / 槽位没覆盖 ⇒ <b>一律用内置值</b>，绝不因为「配置读不到」就让提示词变空
 * ⇒ 空提示词 = 模型变成胡说八道。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class PromptSlotService {

    /** 槽位：系统提示词本体。 */
    public static final String SLOT_SYSTEM_CORE = "system.core";

    /** 槽位：运营追加约束（追加在提示词末尾）。 */
    public static final String SLOT_POLICY_OVERRIDE = "system.policy.override";

    private final PromptSlotMapper mapper;

    /**
     * ★ 站 112：<b>当前激活智能体的槽位前缀</b>（可选依赖）。
     *
     * <p>★ 用 setter 而不是构造参数：它是<b>增益型</b>的 ——
     * 没有它（新表还没迁移 / 数据库不可用）时前缀为空 ⇒
     * 行为与「加智能体之前」完全一致。</p>
     */
    private com.example.mvp.agent.agent.AgentService agentService;

    public PromptSlotService(PromptSlotMapper mapper) {
        this.mapper = mapper;
    }

    /** 注入智能体服务（★ 缺失时前缀为空，不影响原有行为）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAgentService(com.example.mvp.agent.agent.AgentService agentService) {
        this.agentService = agentService;
    }

    /**
     * 当前生效的槽位前缀。
     *
     * <p>★ 读不到 ⇒ 空串 ⇒ 沿用默认那两个全局槽位。</p>
     */
    public String activePrefix() {
        if (agentService == null) {
            return "";
        }
        try {
            return agentService.activePrefix();
        } catch (Exception e) {
            return "";
        }
    }

    /** 某个智能体的槽位键 = 前缀 + 基础键。 */
    public static String effectiveKey(String prefix, String baseKey) {
        return (prefix == null ? "" : prefix) + baseKey;
    }

    /**
     * 取槽位的最终值。
     *
     * @param key     槽位键
     * @param builtin 内置值（★ 数据库不可用或没有覆盖时用它）
     */
    public String slot(String key, String builtin) {
        return slot(activePrefix(), key, builtin);
    }

    /**
     * 取某个智能体的槽位最终值。
     *
     * @param prefix  槽位前缀（空 = 默认智能体）
     * @param key     基础槽位键（system.core / system.policy.override）
     * @param builtin 内置值（★ 数据库不可用或没有覆盖时用它）
     */
    public String slot(String prefix, String key, String builtin) {
        try {
            PromptSlotDO row = mapper.findByKey(effectiveKey(prefix, key));
            if (row == null || row.getContent() == null) {
                return builtin;
            }
            return row.getContent();
        } catch (Exception e) {
            // ★ 读不到就用内置值（提示词绝不能因为配置读不到而变空）
            return builtin;
        }
    }

    /**
     * 列出全部槽位（★ 内置值 + 当前值 + 是否被改过）。
     *
     * <p>★ 「内置值」也一并给出去 ⇒ 管理台能<b>并排看</b>「改了什么」，
     * 并能一键恢复默认。</p>
     */
    public List<Map<String, Object>> list() {
        return list(activePrefix());
    }

    /** 列出某个智能体的槽位（★ 内置值 + 当前值 + 是否被改过）。 */
    public List<Map<String, Object>> list(String prefix) {
        Map<String, PromptSlotDO> overridden = new LinkedHashMap<>();
        try {
            for (PromptSlotDO row : mapper.listAll()) {
                overridden.put(row.getSlotKey(), row);
            }
        } catch (Exception e) {
            // 读不到就当作「都没改过」
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (String key : List.of(SLOT_SYSTEM_CORE, SLOT_POLICY_OVERRIDE)) {
            String effective = effectiveKey(prefix, key);
            PromptSlotDO row = overridden.get(effective);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("slotKey", effective);
            item.put("baseKey", key);
            item.put("label", SLOT_SYSTEM_CORE.equals(key) ? "系统提示词本体" : "运营追加约束");
            item.put("builtin", builtinOf(key));
            item.put("content", row == null ? builtinOf(key) : row.getContent());
            item.put("overridden", row != null);
            item.put("updatedBy", row == null ? null : row.getUpdatedBy());
            item.put("updateTime", row == null ? null : row.getUpdateTime());
            out.add(item);
        }
        return out;
    }

    /** 保存覆盖（★ 空内容 = 删掉覆盖，回到内置值）。 */
    public void save(String key, String content, String operator) {
        save("", key, content, operator);
    }

    /** 保存某个智能体的槽位覆盖（★ 空内容 = 删掉覆盖，回到内置值）。 */
    public void save(String prefix, String key, String content, String operator) {
        if (content == null || content.isBlank()) {
            reset(prefix, key);
            return;
        }
        PromptSlotDO row = new PromptSlotDO();
        row.setSlotKey(effectiveKey(prefix, key));
        row.setContent(content);
        row.setUpdatedBy(operator);
        mapper.upsert(row);
    }

    /** 恢复默认（★ 删掉覆盖行即可）。 */
    public void reset(String key) {
        reset("", key);
    }

    /** 恢复某个智能体的槽位默认值（★ 删掉覆盖行即可）。 */
    public void reset(String prefix, String key) {
        mapper.deleteById(effectiveKey(prefix, key));
    }

    /** 槽位的内置值（★ 代码里的那份）。 */
    private static String builtinOf(String key) {
        if (SLOT_SYSTEM_CORE.equals(key)) {
            return com.example.mvp.agent.MvpAgentFactory.builtinSystemPrompt();
        }
        return "";
    }
}
