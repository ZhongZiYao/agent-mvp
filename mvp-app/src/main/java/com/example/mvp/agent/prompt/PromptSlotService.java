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

    public PromptSlotService(PromptSlotMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 取槽位的最终值。
     *
     * @param key     槽位键
     * @param builtin 内置值（★ 数据库不可用或没有覆盖时用它）
     */
    public String slot(String key, String builtin) {
        try {
            PromptSlotDO row = mapper.findByKey(key);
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
            PromptSlotDO row = overridden.get(key);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("slotKey", key);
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
        if (content == null || content.isBlank()) {
            reset(key);
            return;
        }
        PromptSlotDO row = new PromptSlotDO();
        row.setSlotKey(key);
        row.setContent(content);
        row.setUpdatedBy(operator);
        mapper.upsert(row);
    }

    /** 恢复默认（★ 删掉覆盖行即可）。 */
    public void reset(String key) {
        mapper.deleteById(key);
    }

    /** 槽位的内置值（★ 代码里的那份）。 */
    private static String builtinOf(String key) {
        if (SLOT_SYSTEM_CORE.equals(key)) {
            return com.example.mvp.agent.MvpAgentFactory.builtinSystemPrompt();
        }
        return "";
    }
}
