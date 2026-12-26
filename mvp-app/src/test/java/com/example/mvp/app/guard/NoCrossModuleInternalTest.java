package com.example.mvp.app.guard;

import com.example.mvp.core.support.RepoPaths;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 架构守卫②：<b>跨模块摸对方的 Mapper 必须登记在案</b>。
 *
 * <h3>为什么不是「一律禁止」</h3>
 * <p>实测下来，跨模块读对方的表是<b>真实存在且合理</b>的：
 * 会员域要查账号表、知识缺口要用坏 case 统计、装配层要建会话存储
 * —— 这些是「读对方的数据」，不是「绕过对方的服务层乱写」。</p>
 * <p>⇒ 规则改成<b>登记制</b>：每一处跨模块的 mapper 引用都要写清理由；
 * 登记了却没有用也要红（两边对账）⇒ 新增一处必须显式过一遍。</p>
 */
class NoCrossModuleInternalTest {

    /** 跨模块 mapper 引用的登记表：<模块>:<Mapper 简单名> → 理由。 */
    private static final Map<String, String> REGISTRY = new LinkedHashMap<>();

    static {
        REGISTRY.put("identity:TurnTraceMapper", "客服端看自己的链路轨迹（trace 存储在 core）");
        REGISTRY.put("identity:ToolCallTraceMapper", "客服端看自己的工具调用轨迹");
        REGISTRY.put("knowledge:BadcaseMapper", "知识缺口的飞轮指标要用坏 case 统计");
        REGISTRY.put("business:UserAccountMapper", "会员域要查账号（账号表归身份域）");
        REGISTRY.put("agent:ChatSessionMapper", "装配层要建会话存储（会话存储归身份域）");
        REGISTRY.put("agent:ChatMessageMapper", "装配层要建消息存储");
        REGISTRY.put("agent:ChatCompactionMapper", "装配层要建会话压缩存储");
        REGISTRY.put("agent:TurnTraceMapper", "意图评测要读轮次轨迹（轨迹存储在 core）");
        REGISTRY.put("agent:ToolCallTraceMapper", "中间件用例要读工具调用轨迹");
        // —— 管理台：跨用户视图（由控制器上的 @RequireAdmin 挡）——
        REGISTRY.put("admin:TraceAdminMapper", "管理台链路追踪是跨用户的运维视图");
        REGISTRY.put("admin:ChatSessionMapper", "管理台会话列表是跨用户的");
        REGISTRY.put("admin:ChatMessageMapper", "管理台会话详情是跨用户的");
        REGISTRY.put("admin:AuditLogMapper", "管理台操作审计是跨用户的");
        // —— 演示数据播种：给新用户造订单/退款/物流（只在演示形态启用）——
        REGISTRY.put("app:OrderMapper", "演示数据播种要写订单");
        REGISTRY.put("app:RefundMapper", "演示数据播种要写退款");
        REGISTRY.put("app:LogisticsTraceMapper", "演示数据播种要写物流轨迹");
    }

    private static final Pattern IMPORT = Pattern.compile(
            "^import\\s+(?:static\\s+)?com\\.example\\.mvp\\.([\\w.]+)", Pattern.MULTILINE);

    @Test
    @DisplayName("★ 跨模块摸对方 Mapper 的每一处都必须在登记表里")
    void crossModuleMapperImportsAreRegistered() throws IOException {
        List<String> violations = new ArrayList<>();
        Set<String> actual = new LinkedHashSet<>();
        for (Path module : RepoPaths.moduleDirs()) {
            String own = RepoPaths.packagePrefix(module.getFileName().toString());
            for (String kind : List.of("main", "test")) {
                Path src = module.resolve("src").resolve(kind).resolve("java");
                if (!Files.isDirectory(src)) {
                    continue;
                }
                try (var stream = Files.walk(src)) {
                    for (Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                        Matcher m = IMPORT.matcher(Files.readString(file, StandardCharsets.UTF_8));
                        while (m.find()) {
                            String fqn = m.group(1);
                            String target = fqn.split("\\.")[0];
                            if (target.equals(own) || !fqn.contains(".mapper.")) {
                                continue;
                            }
                            String mapper = fqn.substring(fqn.lastIndexOf('.') + 1);
                            String key = own + ":" + mapper;
                            actual.add(key);
                            if (!REGISTRY.containsKey(key)) {
                                violations.add(own + " → " + fqn + " @ "
                                        + RepoPaths.repoRoot().relativize(file));
                            }
                        }
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "★ 跨模块摸到了对方的 Mapper 但没登记理由：\\n  " + String.join("\\n  ", violations));

        List<String> stale = new ArrayList<>();
        for (String key : REGISTRY.keySet()) {
            if (!actual.contains(key)) {
                stale.add(key + " —— 登记了但已经没有这处引用");
            }
        }
        assertTrue(stale.isEmpty(),
                "★ 登记表与代码对不上：\\n  " + String.join("\\n  ", stale));
    }
}
