package com.example.mvp.admin.service;

import com.example.mvp.identity.audit.ConfigChangeBizType;
import com.example.mvp.identity.audit.ConfigChangeLogService;
import com.example.mvp.identity.audit.ConfigChangeOperation;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.admin.mapper.AdminConfigMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.support.RowViews;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 108：<b>示例问题</b>与<b>查询词映射</b>的维护。
 *
 * <h3>★ 两者都是「全局配置」</h3>
 * <p>示例问题 = 可维护的常见问法清单；查询词映射 = 同义说法 ⇒ 同一个检索词。
 * ⇒ 都是运营要能改的东西 ⇒ 进库 + 管理面 + 变更审计。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AdminConfigService {

    private final AdminConfigMapper mapper;

    /** ★ 变更审计（可选）。 */
    private ConfigChangeLogService changeLog;

    public AdminConfigService(AdminConfigMapper mapper) {
        this.mapper = mapper;
    }

    /** 注入变更审计（可选）。 */
    @Autowired(required = false)
    public void setChangeLog(ConfigChangeLogService changeLog) {
        this.changeLog = changeLog;
    }

    // ── 示例问题 ────────────────────────────────────────────────────────

    /** 全部示例问题。 */
    public List<Map<String, Object>> listSampleQuestions() {
        return RowViews.camelizeAll(mapper.listSampleQuestions());
    }

    /** 新建或更新一条示例问题。 */
    public void saveSampleQuestion(String question, String category, Boolean enabled, String operator) {
        if (question == null || question.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "示例问题不能为空");
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("question", question.trim());
        row.put("category", category);
        row.put("enabled", enabled == null || enabled ? 1 : 0);
        row.put("updatedBy", operator);
        mapper.upsertSampleQuestion(row);
        audit(operator, "sample_question", question.trim(), "保存示例问题：" + question.trim());
    }

    /** 删一条示例问题。 */
    public void deleteSampleQuestion(String question, String operator) {
        mapper.deleteSampleQuestion(question);
        audit(operator, "sample_question", question, "删示例问题：" + question);
    }

    // ── 查询词映射 ──────────────────────────────────────────────────────

    /** 全部映射（★ 按优先级排序）。 */
    public List<Map<String, Object>> listQueryMappings() {
        return RowViews.camelizeAll(mapper.listQueryMappings());
    }

    /** 新建或更新一条映射（★ 有 id ⇒ 更新，没有 ⇒ 新增）。 */
    public void saveQueryMapping(Long id, String sourceTerm, String targetTerm, String matchType,
                                 Integer priority, Boolean enabled, String remark, String operator) {
        if (sourceTerm == null || sourceTerm.isBlank() || targetTerm == null || targetTerm.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "来源词与目标词都不能为空");
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("sourceTerm", sourceTerm.trim());
        row.put("targetTerm", targetTerm.trim());
        row.put("matchType", matchType == null || matchType.isBlank() ? "exact" : matchType.trim());
        row.put("priority", priority == null ? 100 : priority);
        row.put("enabled", enabled == null || enabled ? 1 : 0);
        row.put("remark", remark);
        row.put("updatedBy", operator);
        if (id == null) {
            mapper.insertQueryMapping(row);
        } else {
            mapper.updateQueryMapping(row);
        }
        audit(operator, "query_term_mapping", sourceTerm.trim(),
                "保存查询词映射：" + sourceTerm.trim() + " → " + targetTerm.trim());
    }

    /** 删一条映射。 */
    public void deleteQueryMapping(Long id, String operator) {
        mapper.deleteQueryMapping(id);
        audit(operator, "query_term_mapping", String.valueOf(id), "删查询词映射 #" + id);
    }

    private void audit(String operator, String type, String id, String summary) {
        if (changeLog != null) {
            changeLog.record(operator, ConfigChangeBizType.SETTING, ConfigChangeOperation.UPDATE,
                    type, id, summary, null);
        }
    }
}
