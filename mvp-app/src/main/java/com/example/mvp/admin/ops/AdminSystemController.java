package com.example.mvp.admin.ops;

import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.RequireAdmin;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 105：<b>系统总览</b>（只读 + 脱敏）。
 *
 * <h3>★ 为什么要有这一页</h3>
 * <p>配置散在 yml / .env / 环境变量里 ⇒ 「现在这台机器到底跑的是什么配置」
 * 只能靠翻文件 ⇒ 排障第一步就卡住。这一页把它<b>聚合成一页</b>。</p>
 *
 * <h3>★ 脱敏纪律</h3>
 * <p><b>密钥只显示「配了 / 没配」，绝不显示片段</b>（哪怕是打码后的几位）
 * ⇒ 页面会被截图、会进聊天记录 ⇒ 片段也不该出现。</p>
 */
@RestController
@RequestMapping("/api/admin/system")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AdminSystemController {

    private final Environment environment;

    @Value("${server.port:8088}")
    private int port;

    public AdminSystemController(Environment environment) {
        this.environment = environment;
    }

    /** 系统总览（★ 敏感值脱敏）。 */
    @GetMapping("/overview")
    public Result<Map<String, Object>> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runtime", runtime());
        out.put("model", model());
        out.put("rag", rag());
        out.put("tools", tools());
        out.put("口径", "★ 只读总览；★ 密钥只显示「已配置 / 未配置」，不显示任何片段");
        return Result.success(out);
    }

    private Map<String, Object> runtime() {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("javaVersion", System.getProperty("java.version"));
        item.put("port", port);
        item.put("activeProfiles", List.of(environment.getActiveProfiles()));
        item.put("workingDir", System.getProperty("user.dir"));
        return item;
    }

    private Map<String, Object> model() {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("provider", environment.getProperty("mvp.model.provider"));
        item.put("model", environment.getProperty("mvp.model.model"));
        item.put("baseUrl", environment.getProperty("mvp.model.base-url"));
        // ★ 密钥：只说有没有，不给片段
        item.put("apiKey", keyState(environment.getProperty("mvp.model.api-key")));
        return item;
    }

    private Map<String, Object> rag() {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("enabled", environment.getProperty("mvp.rag.enabled", "false"));
        item.put("embeddingBaseUrl", environment.getProperty("mvp.rag.base-url"));
        item.put("embeddingModel", environment.getProperty("mvp.rag.model"));
        item.put("dimensions", environment.getProperty("mvp.rag.dimensions"));
        item.put("rerankProvider", environment.getProperty("mvp.rag.rerank.provider"));
        item.put("rerankModel", environment.getProperty("mvp.rag.rerank.model"));
        item.put("rerankApiKey", keyState(environment.getProperty("mvp.rag.rerank.api-key")));
        return item;
    }

    private Map<String, Object> tools() {
        Map<String, Object> item = new LinkedHashMap<>();
        List<Map<String, Object>> groups = new ArrayList<>();
        for (String group : com.example.mvp.agent.tool.ToolGroups.ALL) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("group", group);
            one.put("label", labelOf(group));
            one.put("defaultActive", com.example.mvp.agent.tool.ToolGroups.DEFAULT_ACTIVE.contains(group));
            groups.add(one);
        }
        item.put("groups", groups);
        item.put("defaultActive", com.example.mvp.agent.tool.ToolGroups.DEFAULT_ACTIVE);
        item.put("口径", "★ 分组与默认激活组来自代码（ToolGroups）；★ 本页只读，"
                + "运行期按意图收窄的细节在站 83 的 A/B 评测里");
        return item;
    }

    /** 密钥 ⇒ 只说配了没配。 */
    private static String keyState(String value) {
        return value == null || value.isBlank() ? "未配置" : "已配置";
    }

    private static String labelOf(String group) {
        return switch (group) {
            case "base" -> "基础";
            case "order" -> "订单";
            case "refund" -> "退款";
            case "after_sale" -> "售后";
            case "complaint" -> "投诉";
            case "member" -> "会员";
            case "product" -> "商品";
            default -> group;
        };
    }
}
