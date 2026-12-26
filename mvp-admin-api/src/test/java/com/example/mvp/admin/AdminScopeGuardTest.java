package com.example.mvp.admin;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReaderFactory;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 数据隔离改造③：<b>行级豁免必须有登记表</b>。
 *
 * <h3>它防的是什么</h3>
 * <p>行级过滤默认给每条 SQL 补 {@code user_id = 当前用户}（默认安全），
 * 但「故意跨用户」的查询必须显式豁免。本项目目前有 <b>59 处</b>
 * {@code @InterceptorIgnore(tenantLine = "true")}。</p>
 * <p>⚠️ 逐方法标注的失败形态是<b>静默</b>的：漏一处不报错，查询照样跑通，
 * 只是悄悄少了别人的数据 ⇒ 运营会据此下结论「没人改过」。</p>
 *
 * <h3>★ 这条守卫怎么起作用</h3>
 * <p>任何带该注解的 Mapper 都必须登记在 {@link #REGISTRY} 里；
 * 登记了却没有用（注解被删了）也要红 —— 两边对账，
 * 让「新增一处越权豁免」必须经过一次显式的、有理由的登记。</p>
 */
class AdminScopeGuardTest {

    /**
     * 豁免登记表：Mapper 类名 → 豁免理由。
     *
     * <p>★ 登记规则：每一处豁免都要能回答「为什么这里要跨用户」。</p>
     */
    private static final Map<String, String> REGISTRY = new LinkedHashMap<>();

    static {
        // —— 管理台：要看全量（只有管理员能进，由控制器上的 @RequireAdmin 挡）——
        REGISTRY.put("com.example.mvp.admin.mapper.AdminConfigMapper", "管理台读示例问题与查询词映射（全局配置）");
        REGISTRY.put("com.example.mvp.admin.mapper.DashboardMapper", "管理台看板要跨用户的总量统计");
        REGISTRY.put("com.example.mvp.identity.mapper.ConfigChangeLogMapper", "变更审计要看「谁改了什么」的全量");
        REGISTRY.put("com.example.mvp.identity.mapper.AuditLogMapper", "操作审计要跨用户");
        REGISTRY.put("com.example.mvp.identity.mapper.BadcaseMapper", "坏 case 是运营资产，跨用户汇总");
        REGISTRY.put("com.example.mvp.identity.mapper.ChatSessionMapper", "管理台会话列表要跨用户");
        REGISTRY.put("com.example.mvp.identity.mapper.ChatMessageMapper", "管理台会话详情要跨用户");
        REGISTRY.put("com.example.mvp.identity.mapper.ChatSatisfactionMapper", "管理台满意度统计要跨用户");
        REGISTRY.put("com.example.mvp.core.mapper.TraceAdminMapper", "链路追踪是运维视图，跨用户");
        REGISTRY.put("com.example.mvp.core.mapper.TurnTraceMapper", "轮次追踪写入端：显式写列，不参与用户过滤");
        REGISTRY.put("com.example.mvp.core.mapper.ToolCallTraceMapper", "工具调用轨迹写入端：显式写列");
        REGISTRY.put("com.example.mvp.core.mapper.DeadLetterMapper", "死信是全局运维数据");
        // —— 人工审批队列：天然跨用户（审的是别人的单）——
        REGISTRY.put("com.example.mvp.business.mapper.RefundMapper", "退款人审队列天然跨用户");
        REGISTRY.put("com.example.mvp.business.mapper.AfterSaleRequestMapper", "售后人审队列天然跨用户");
        REGISTRY.put("com.example.mvp.business.mapper.InvoiceRequestMapper", "发票人审队列天然跨用户");
        // —— 全局运营数据（表本身没有 user_id 语义）——
        REGISTRY.put("com.example.mvp.knowledge.mapper.KnowledgeGapMapper", "知识缺口是全局的（同一个问题对所有用户都是缺口）");
        REGISTRY.put("com.example.mvp.knowledge.mapper.KnowledgeCandidateMapper", "候选规则是全局的");
        REGISTRY.put("com.example.mvp.knowledge.mapper.ChunkLogMapper", "切块日志是全局的");
        REGISTRY.put("com.example.mvp.agent.mapper.IntentRuleMapper", "意图规则是全局配置");
        REGISTRY.put("com.example.mvp.agent.mapper.PromptSlotMapper", "提示词槽位是全局配置");
        REGISTRY.put("com.example.mvp.agent.mapper.AgentMapper", "智能体是全局配置（不属于任何用户）");
        REGISTRY.put("com.example.mvp.agent.mapper.ToolGroupConfigMapper", "技能（工具组）配置是全局配置");
        REGISTRY.put("com.example.mvp.agent.mapper.SkillMapper", "技能手册是全局资产（不属于任何用户）");
    }

    @Test
    @DisplayName("★ 每一处行级豁免都必须登记在案（新增豁免要显式过一遍）")
    void everyInterceptorIgnoreIsRegistered() {
        Set<String> actual = mappersWithExemption();
        List<String> unregistered = new ArrayList<>();
        for (String mapper : actual) {
            if (!REGISTRY.containsKey(mapper)) {
                unregistered.add(mapper + " —— 没登记豁免理由");
            }
        }
        assertTrue(unregistered.isEmpty(),
                "★ 出现了未登记的行级豁免（它让这条查询悄悄看不到别人的数据）：\n  "
                        + String.join("\n  ", unregistered));

        List<String> stale = new ArrayList<>();
        for (String mapper : REGISTRY.keySet()) {
            if (!actual.contains(mapper)) {
                stale.add(mapper + " —— 登记了但已经没有豁免了");
            }
        }
        assertTrue(stale.isEmpty(),
                "★ 登记表与代码对不上（登记过期 ⇒ 评审时的理由已失效）：\n  " + String.join("\n  ", stale));
    }

    /**
     * 扫出所有带 {@code @InterceptorIgnore(tenantLine = "true")} 的 Mapper。
     *
     * <p>★ 为什么不用 {@code ClassPathScanningCandidateComponentProvider}：
     * 它默认只收【具体类】，而 Mapper 全是【接口】⇒ 一个都扫不到。
     * ⇒ 改成按 classpath 资源模式直接找各模块 mapper 目录下的 class 文件。</p>
     */
    private static Set<String> mappersWithExemption() {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        MetadataReaderFactory factory = new CachingMetadataReaderFactory(resolver);
        Set<String> out = new LinkedHashSet<>();
        try {
            Resource[] resources = resolver.getResources("classpath*:com/example/mvp/*/mapper/*.class");
            for (Resource resource : resources) {
                String className = factory.getMetadataReader(resource).getClassMetadata().getClassName();
                Class<?> type;
                try {
                    type = Class.forName(className);
                } catch (ClassNotFoundException e) {
                    throw new IllegalStateException("扫不到 Mapper：" + className, e);
                }
                if (!type.isAnnotationPresent(Mapper.class)) {
                    continue;
                }
                for (Method method : type.getDeclaredMethods()) {
                    InterceptorIgnore ignore = method.getAnnotation(InterceptorIgnore.class);
                    if (ignore != null && "true".equals(ignore.tenantLine())) {
                        out.add(type.getName());
                        break;
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("扫不到 Mapper 类", e);
        }
        return out;
    }
}
