package com.example.mvp.admin.ops;

import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.identity.security.RequireAdmin;
import com.example.mvp.admin.service.AdminConfigService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 108：<b>示例问题</b>与<b>查询词映射</b>的管理端点（全部 {@code @RequireAdmin}）。
 */
@RestController
@RequestMapping("/api/admin/config")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AdminConfigController {

    private final AdminConfigService config;

    public AdminConfigController(AdminConfigService config) {
        this.config = config;
    }

    /** 示例问题列表。 */
    @GetMapping("/sample-questions")
    public Result<Map<String, Object>> sampleQuestions() {
        List<Map<String, Object>> rows = config.listSampleQuestions();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("口径", "★ 可维护的常见问法清单（给评测与新人参考）");
        return Result.success(out);
    }

    /** 保存示例问题。 */
    @PostMapping("/sample-questions")
    public Result<Map<String, Object>> saveSampleQuestion(@RequestBody SampleQuestionRequest request,
                                                         HttpServletRequest httpRequest) {
        config.saveSampleQuestion(request.question(), request.category(), request.enabled(),
                AuthInterceptor.currentUserId(httpRequest));
        return Result.success(Map.of("ok", true));
    }

    /** 删示例问题。 */
    @DeleteMapping("/sample-questions/{question}")
    public Result<Map<String, Object>> deleteSampleQuestion(@PathVariable String question,
                                                            HttpServletRequest httpRequest) {
        config.deleteSampleQuestion(question, AuthInterceptor.currentUserId(httpRequest));
        return Result.success(Map.of("ok", true));
    }

    /** 查询词映射列表。 */
    @GetMapping("/query-mappings")
    public Result<Map<String, Object>> queryMappings() {
        List<Map<String, Object>> rows = config.listQueryMappings();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("口径", "★ 同义说法 ⇒ 同一个检索词；★ priority 小的先命中");
        return Result.success(out);
    }

    /** 保存查询词映射（★ 有 id ⇒ 更新，没有 ⇒ 新增）。 */
    @PostMapping("/query-mappings")
    public Result<Map<String, Object>> saveQueryMapping(@RequestBody QueryMappingRequest request,
                                                        HttpServletRequest httpRequest) {
        config.saveQueryMapping(request.id(), request.sourceTerm(), request.targetTerm(),
                request.matchType(), request.priority(), request.enabled(), request.remark(),
                AuthInterceptor.currentUserId(httpRequest));
        return Result.success(Map.of("ok", true));
    }

    /** 删查询词映射。 */
    @DeleteMapping("/query-mappings/{id}")
    public Result<Map<String, Object>> deleteQueryMapping(@PathVariable Long id,
                                                           HttpServletRequest httpRequest) {
        config.deleteQueryMapping(id, AuthInterceptor.currentUserId(httpRequest));
        return Result.success(Map.of("ok", true));
    }

    /** 示例问题请求体。 */
    public record SampleQuestionRequest(String question, String category, Boolean enabled) {
    }

    /** 查询词映射请求体。 */
    public record QueryMappingRequest(Long id, String sourceTerm, String targetTerm, String matchType,
                                      Integer priority, Boolean enabled, String remark) {
    }
}
