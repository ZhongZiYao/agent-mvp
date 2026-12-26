package com.example.mvp.agent.intent;

import com.example.mvp.identity.audit.ConfigChangeBizType;
import com.example.mvp.identity.audit.ConfigChangeLogService;
import com.example.mvp.identity.audit.ConfigChangeOperation;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.agent.entity.IntentRuleDO;
import com.example.mvp.agent.mapper.IntentRuleMapper;
import com.example.mvp.core.exception.ClientException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 106：<b>意图规则</b>的维护。
 *
 * <h3>★ 状态说明（别误解）</h3>
 * <p>规则表已可维护（增删改查 + 审计），但 <b>尚未接进意图判定链路</b>：
 * 现在的判定仍是「代码里的规则 + LLM 分类器」。
 * ⇒ 改这张表<b>不会立刻改变对话行为</b>（页面与文档都写明了）。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class IntentRuleService {

    private final IntentRuleMapper mapper;

    /** ★ 变更审计（可选）。 */
    private ConfigChangeLogService changeLog;

    public IntentRuleService(IntentRuleMapper mapper) {
        this.mapper = mapper;
    }

    /** 注入变更审计（可选）。 */
    @Autowired(required = false)
    public void setChangeLog(ConfigChangeLogService changeLog) {
        this.changeLog = changeLog;
    }

    /** 全部规则。 */
    public List<Map<String, Object>> list() {
        List<IntentRuleDO> rows = mapper.listAll();
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (IntentRuleDO row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("intent", row.getIntent());
            item.put("keywords", row.getKeywords());
            item.put("category", row.getCategory());
            item.put("enabled", row.getEnabled());
            item.put("updatedBy", row.getUpdatedBy());
            item.put("updateTime", row.getUpdateTime());
            out.add(item);
        }
        return out;
    }

    /** 新建或更新一条规则。 */
    public void save(String intent, String keywords, String category, boolean enabled, String operator) {
        if (intent == null || intent.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "意图名不能为空");
        }
        IntentRuleDO row = new IntentRuleDO();
        row.setIntent(intent.trim());
        row.setKeywords(keywords);
        row.setCategory(category);
        row.setEnabled(enabled ? 1 : 0);
        row.setUpdatedBy(operator);
        mapper.upsert(row);
        if (changeLog != null) {
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("keywords", keywords);
            after.put("category", category);
            after.put("enabled", enabled ? 1 : 0);
            changeLog.recordWithDiff(operator, ConfigChangeBizType.INTENT_RULE,
                    ConfigChangeOperation.UPDATE, "intent_rule", intent.trim(),
                    "改意图规则：" + intent.trim(), "★ 规则表已维护，尚未接进判定链路", null, after);
        }
    }

    /** 删除一条规则。 */
    public void delete(String intent, String operator) {
        mapper.deleteById(intent);
        if (changeLog != null) {
            changeLog.record(operator, ConfigChangeBizType.INTENT_RULE, ConfigChangeOperation.DELETE,
                    "intent_rule", intent, "删意图规则：" + intent, "★ 尚未接进判定链路");
        }
    }
}
