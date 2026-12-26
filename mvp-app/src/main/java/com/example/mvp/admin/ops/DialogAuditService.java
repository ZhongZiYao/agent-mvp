package com.example.mvp.admin.ops;

import com.example.mvp.core.support.RowViews;
import com.example.mvp.identity.mapper.AuditLogMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 101：<b>对话链路审计</b>（管理员视角）。
 *
 * <p>★ 这是<b>与配置变更审计不同的两笔账</b>：
 * 这一笔答「<b>这一轮对话发生了什么</b>」（工具调用、模型回答、耗时…），
 * 配置变更审计答「<b>谁在什么时候改了什么</b>」
 * ⇒ 两者要能并排看：<b>「用户经历了什么」+「谁动过配置」</b>。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class DialogAuditService {

    /** 细节正文最多返回多少字。 */
    public static final int DETAIL_MAX_CHARS = 800;

    private final AuditLogMapper auditLogMapper;

    public DialogAuditService(AuditLogMapper auditLogMapper) {
        this.auditLogMapper = auditLogMapper;
    }

    /**
     * 分页查对话链路审计。
     *
     * @param action 动作类型过滤（可空）
     * @param keyword 关键字：trace / 会话 / 用户 / 细节（可空）
     */
    public Map<String, Object> page(int limit, int offset, String action, String keyword) {
        int size = limit <= 0 ? 20 : Math.min(limit, 200);
        int from = offset <= 0 ? 0 : offset;
        String act = action == null || action.isBlank() ? null : action.trim();
        String key = keyword == null || keyword.isBlank() ? null : keyword.trim();
        List<Map<String, Object>> rows = RowViews.camelizeAll(auditLogMapper.adminPage(size, from, act, key));
        for (Map<String, Object> row : rows) {
            Object detail = row.get("detail");
            String text = detail == null ? "" : String.valueOf(detail);
            boolean truncated = text.length() > DETAIL_MAX_CHARS;
            row.put("detail", truncated ? text.substring(0, DETAIL_MAX_CHARS) : text);
            row.put("truncated", truncated);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("total", auditLogMapper.countAdmin(act, key));
        out.put("limit", size);
        out.put("offset", from);
        out.put("口径", "分母 = 符合过滤条件的对话审计总条数；管理员看【全量】（已绕过用户范围过滤）");
        return out;
    }

    /** 已出现过的动作类型（★ 给筛选下拉用，别让用户猜字符串）。 */
    public List<String> actions() {
        return auditLogMapper.adminActions();
    }
}
