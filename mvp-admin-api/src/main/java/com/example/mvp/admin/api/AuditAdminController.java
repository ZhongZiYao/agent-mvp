package com.example.mvp.admin.api;

import com.example.mvp.identity.audit.ConfigChangeLogService;
import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.RequireAdmin;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * ★ 站 97：<b>配置变更审计</b>的查询端点（对齐参考实现的 BizChangeLog 查询）。
 *
 * <p>★ 与 {@code cs_audit_log}（对话链路审计）是<b>两笔账</b>：
 * 这一笔答「<b>谁在什么时候改了什么</b>」⇒ 没有它，
 * 「上周改了啥导致线上变了」就查不了。</p>
 */
@RestController
@RequestMapping("/api/admin/changes")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AuditAdminController {

    private final ConfigChangeLogService service;

    public AuditAdminController(ConfigChangeLogService service) {
        this.service = service;
    }

    /**
     * 分页查变更。
     *
     * @param limit   每页条数（默认 20，上限 200）
     * @param offset  偏移
     * @param bizType 变更类别（可空）
     * @param userId  操作人（可空）
     */
    @GetMapping
    public Result<Map<String, Object>> page(@RequestParam(value = "limit", defaultValue = "20") int limit,
                                           @RequestParam(value = "offset", defaultValue = "0") int offset,
                                           @RequestParam(value = "bizType", required = false) String bizType,
                                           @RequestParam(value = "userId", required = false) String userId) {
        return Result.success(service.page(limit, offset, bizType, userId));
    }
}
