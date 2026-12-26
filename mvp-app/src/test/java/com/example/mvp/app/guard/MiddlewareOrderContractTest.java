package com.example.mvp.app.guard;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.MvpGovernanceAssembler;
import com.example.mvp.agent.MvpMiddlewareOrders;
import com.example.mvp.agent.MvpTestFixtures;
import com.example.mvp.agent.middleware.AuditTrailMiddleware;
import com.example.mvp.agent.middleware.FactGroundingMiddleware;
import com.example.mvp.agent.middleware.InjectionGuardMiddleware;
import com.example.mvp.agent.middleware.KnowledgeCitationMiddleware;
import com.example.mvp.agent.middleware.LoopGuardMiddleware;
import com.example.mvp.agent.middleware.RedactionMiddleware;
import com.example.mvp.agent.middleware.SensitiveWordMiddleware;
import com.example.mvp.agent.middleware.SelfCorrectionMiddleware;
import com.example.mvp.agent.middleware.ToolGuardMiddleware;
import com.example.mvp.agent.state.InMemoryAgentStateStore;

import com.example.mvp.agent.config.AgentProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.middleware.MiddlewareBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import com.example.mvp.core.support.RepoPaths;

/**
 * 站 3：<b>中间件顺序契约门禁</b>。
 *
 * <p><b>守的是什么</b>：框架的 {@code MiddlewareBase#order()} 默认返回 {@code 1}，
 * 相同数值时保持注册顺序。一个中间件如果没显式声明 order，
 * 它就落回默认值 1 —— 而这个 1 是<b>框架自带件的取值</b>，
 * 也就是「稳定落在最内层」那个位置。于是顺序就悄悄变了，
 * 而且<b>不会报任何错</b>。</p>
 *
 * <p><b>三条纪律</b>（照搬生产级客服系统的 {@code MiddlewareOrderContractTest}）：</p>
 * <ol>
 *   <li>每个中间件都必须<b>显式</b>声明 order，不许留默认值；</li>
 *   <li>取值不得重复（重复 = 退回按注册顺序 = 回到这套契约要解决的问题本身）；</li>
 *   <li>关键相对次序必须成立（排错了不报错，只会在某天以「未脱敏内容进了审计」的形式出现）。</li>
 * </ol>
 */
class MiddlewareOrderContractTest {

    @Test
    @DisplayName("站3-6：每个中间件都必须显式声明 order，不得留框架默认值")
    void everyMiddlewareDeclaresOrder() throws IOException {
        List<String> offenders = new ArrayList<>();
        int checked = 0;

        try (Stream<Path> stream = RepoPaths.moduleSourceRoots("main/java").stream()
                .flatMap(root -> {
                    try {
                        return Files.walk(root);
                    } catch (java.io.IOException e) {
                        return java.util.stream.Stream.empty();
                    }
                })) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                if (!source.contains("implements MiddlewareBase")) {
                    continue;
                }
                checked++;
                String name = file.getFileName().toString().replace(".java", "");
                if (!source.contains("public int order()")) {
                    offenders.add(name);
                }
            }
        }

        assertTrue(checked >= 4,
                "应至少扫描到 4 个中间件，实际 " + checked + " —— 扫描路径可能失效了");
        if (!offenders.isEmpty()) {
            fail("以下中间件没有声明 order()，会落到框架默认值 1：\n"
                    + String.join("\n", offenders)
                    + "\n修法：在 MvpMiddlewareOrders 里定一个值并说明它为什么在那一层，然后覆写 order()。");
        }
    }

    @Test
    @DisplayName("站3-7：顺序取值不得重复")
    void orderValuesAreDistinct() throws IllegalAccessException {
        Map<Integer, String> seen = new HashMap<>();
        List<String> conflicts = new ArrayList<>();

        for (Field f : MvpMiddlewareOrders.class.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) || f.getType() != int.class) {
                continue;
            }
            int value = (int) f.get(null);
            String previous = seen.put(value, f.getName());
            if (previous != null) {
                conflicts.add(previous + " 与 " + f.getName() + " 都取 " + value);
            }
        }

        assertTrue(seen.size() >= 3, "顺序常量数量异常，实际 " + seen.size());
        if (!conflicts.isEmpty()) {
            fail("顺序取值重复，这两者会退回按注册顺序：\n" + String.join("\n", conflicts));
        }
    }

    @Test
    @DisplayName("站3-8：关键相对次序成立 —— 审计比脱敏外，脱敏比拦截外")
    void criticalOrderingHolds() {
        assertTrue(MvpMiddlewareOrders.AUDIT > MvpMiddlewareOrders.REDACTION,
                "审计必须比脱敏更外 —— 排反了，审计留痕里记的是未脱敏的手机号");
        assertTrue(MvpMiddlewareOrders.REDACTION > MvpMiddlewareOrders.GUARD,
                "脱敏必须比输入拦截更外 —— 拦截件自己生成的兜底答复也要过脱敏");
        assertTrue(MvpMiddlewareOrders.AUDIT > MvpMiddlewareOrders.GUARD,
                "审计必须比输入拦截更外 —— 拦截发生时也要留痕");
    }

    @Test
    @DisplayName("站3-9：真实装配出来的生效链满足契约 —— 按 order 降序，且审计在脱敏之外")
    void effectiveChainSatisfiesContract() {        AgentProperties properties = MvpTestFixtures.props();
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(properties);
        MvpAgentFactory factory = new MvpAgentFactory(new MvpTestFixtures.CapturingModel(),
                properties, governance, new InMemoryAgentStateStore());

        ReActAgent agent = factory.create("u1", "u1-s");
        List<MiddlewareBase> effective = agent.getMiddlewares();

        // 第 0 项是框架硬塞的链首（GracefulShutdownMiddleware，order=1，不参与协商）
        // 从第 1 项起才谈得上按 order 降序
        for (int i = 2; i < effective.size(); i++) {
            assertTrue(effective.get(i - 1).order() >= effective.get(i).order(),
                    "生效链必须按 order 降序，实际链: " + effective);
        }

        int auditPos = positionOf(effective, AuditTrailMiddleware.class);
        int redactionPos = positionOf(effective, RedactionMiddleware.class);
        assertTrue(auditPos >= 0 && redactionPos >= 0, "审计与脱敏都应装上，实际链: " + effective);
        assertTrue(auditPos < redactionPos,
                "审计必须在脱敏【之外】（列表里更靠前 = 更外），实际: 审计@" + auditPos
                        + " 脱敏@" + redactionPos);
    }

    @Test
    @DisplayName("站16-01：框架自带件默认【不挂】——它会把 delta 缓冲到整轮结束（吃掉打字机效果）")
    void frameworkProvidedMiddlewareIsOffByDefault() {
        AgentProperties properties = MvpTestFixtures.props();
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(properties);
        MvpAgentFactory factory = new MvpAgentFactory(new MvpTestFixtures.CapturingModel(),
                properties, governance, new InMemoryAgentStateStore());

        ReActAgent agent = factory.create("u1", "u1-s");
        List<MiddlewareBase> effective = agent.getMiddlewares();

        assertTrue(positionOf(effective,
                        io.agentscope.core.middleware.FinalAnswerFilterMiddleware.class) < 0,
                "★ 默认不应挂 FinalAnswerFilterMiddleware（实测：它会让 3 个 delta 同时到达），实际链: " + effective);
    }

    @Test
    @DisplayName("站16-02：显式打开时，它仍然落在自建治理件之内（order=1）")
    void frameworkProvidedMiddlewareStaysInnermostWhenEnabled() {
        AgentProperties base = MvpTestFixtures.props();
        AgentProperties properties = new AgentProperties(
                base.maxIters(), base.maxRetries(), base.modelMaxAttempts(), base.modelTimeoutSeconds(),
                base.modelInitialBackoffMillis(), base.modelBackoffMultiplier(), base.useModelExecutionConfig(),
                base.conflictPolicy(), base.permissionMode(), base.deniedTools(), Boolean.TRUE);
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(properties);
        MvpAgentFactory factory = new MvpAgentFactory(new MvpTestFixtures.CapturingModel(),
                properties, governance, new InMemoryAgentStateStore());

        ReActAgent agent = factory.create("u1", "u1-s");
        List<MiddlewareBase> effective = agent.getMiddlewares();

        int finalAnswerPos = positionOf(effective,
                io.agentscope.core.middleware.FinalAnswerFilterMiddleware.class);
        int guardPos = positionOf(effective, InjectionGuardMiddleware.class);

        assertTrue(finalAnswerPos >= 0, "显式打开后框架自带件应装上，实际链: " + effective);
        assertTrue(finalAnswerPos > guardPos,
                "FinalAnswerFilterMiddleware 的 order 是框架默认值 1，比治理件小 ⇒ 必须更靠内，"
                        + "实际: 框架件@" + finalAnswerPos + " 治理件@" + guardPos);
    }

    @Test
    @DisplayName("站13-29：站13 的相对次序 —— 工具护栏比循环守卫更外，循环守卫比脱敏更内")
    void station13OrderingHolds() {
        assertTrue(MvpMiddlewareOrders.TOOL_GUARD > MvpMiddlewareOrders.LOOP_GUARD,
                "工具护栏必须比循环守卫更外 —— 改写发生在工具执行之前，"
                        + "循环守卫统计到的应该是【改写后】真正执行的那份参数");
        assertTrue(MvpMiddlewareOrders.LOOP_GUARD < MvpMiddlewareOrders.REDACTION,
                "循环守卫必须比脱敏更内 —— 脱敏按块缓冲、块结束才放行，"
                        + "去向说明必须补在块结束之前");
        assertTrue(MvpMiddlewareOrders.TOOL_GUARD < MvpMiddlewareOrders.REDACTION,
                "工具护栏比脱敏更内");
        assertTrue(MvpMiddlewareOrders.TOOL_GUARD < MvpMiddlewareOrders.GUARD,
                "工具护栏比输入拦截更内 —— 输入拦截管的是【用户原话】，工具护栏管的是【模型给的参数】");
    }

    @Test
    @DisplayName("站13-30：真实装配出来的生效链里，两个守卫都在，且位置符合契约")
    void guardsAreMountedInTheRightPlace() {
        AgentProperties properties = MvpTestFixtures.props();
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(properties);
        MvpAgentFactory factory = new MvpAgentFactory(new MvpTestFixtures.CapturingModel(),
                properties, governance, new InMemoryAgentStateStore());

        ReActAgent agent = factory.create("u1", "u1-s");
        List<MiddlewareBase> effective = agent.getMiddlewares();

        int toolGuardPos = positionOf(effective, ToolGuardMiddleware.class);
        int loopGuardPos = positionOf(effective, LoopGuardMiddleware.class);
        int redactionPos = positionOf(effective, RedactionMiddleware.class);

        assertTrue(toolGuardPos >= 0, "工具护栏必须装上（否则模型拿着的危险参数直接进工具），实际链: " + effective);
        assertTrue(loopGuardPos >= 0, "循环守卫必须装上（否则智能体绕圈没人知道），实际链: " + effective);
        assertTrue(toolGuardPos < loopGuardPos,
                "工具护栏必须在循环守卫【之外】（列表里更靠前 = 更外），实际: 护栏@" + toolGuardPos
                        + " 守卫@" + loopGuardPos);
        assertTrue(loopGuardPos > redactionPos,
                "循环守卫必须在脱敏【之内】（说明要补进文本块、赶在块结束之前），实际: 守卫@" + loopGuardPos
                        + " 脱敏@" + redactionPos);
    }

    @Test
    @DisplayName("站14-22：站 14 的相对次序 —— 接地校验比脱敏更内、比输入拦截更外")
    void station14OrderingHolds() {
        assertTrue(MvpMiddlewareOrders.FACT_GROUNDING < MvpMiddlewareOrders.REDACTION,
                "接地校验必须比脱敏更内 —— 出站时它先改金额、脱敏后掩，两件事作用在同一段文本上");
        assertTrue(MvpMiddlewareOrders.FACT_GROUNDING > MvpMiddlewareOrders.GUARD,
                "接地校验必须比输入拦截更外 —— 它管的是【模型写的数字】，输入拦截管的是【用户原话】");
    }

    @Test
    @DisplayName("站14-23：真实装配出来的生效链里，接地校验已挂上且位置符合契约")
    void factGroundingIsMountedInTheRightPlace() {
        AgentProperties properties = MvpTestFixtures.props();
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(properties);
        MvpAgentFactory factory = new MvpAgentFactory(new MvpTestFixtures.CapturingModel(),
                properties, governance, new InMemoryAgentStateStore());

        ReActAgent agent = factory.create("u1", "u1-s");
        List<MiddlewareBase> effective = agent.getMiddlewares();

        int groundingPos = positionOf(effective, FactGroundingMiddleware.class);
        int redactionPos = positionOf(effective, RedactionMiddleware.class);
        int guardPos = positionOf(effective, InjectionGuardMiddleware.class);

        assertTrue(groundingPos >= 0, "接地校验必须装上（否则模型抄错的金额直接出网），实际链: " + effective);
        assertTrue(groundingPos > redactionPos,
                "接地校验必须在脱敏【之内】（列表里更靠后 = 更内），实际: 接地@" + groundingPos
                        + " 脱敏@" + redactionPos);
        assertTrue(groundingPos < guardPos,
                "接地校验必须在输入拦截【之外】，实际: 接地@" + groundingPos + " 拦截@" + guardPos);
    }

    @Test
    @DisplayName("站55-40：站 55 的相对次序 —— 内容风控比脱敏更外、比审计更内")
    void station55OrderingHolds() {
        assertTrue(MvpMiddlewareOrders.SENSITIVE_WORD > MvpMiddlewareOrders.REDACTION,
                "内容风控必须比脱敏更外 —— 它检查的是用户真正看到的那段文本（已经过脱敏），"
                        + "而且治理件自己追加的内容（如引用标注块）也在检查范围内");
        assertTrue(MvpMiddlewareOrders.SENSITIVE_WORD < MvpMiddlewareOrders.AUDIT,
                "内容风控必须比审计更内 —— 审计留痕里记的应是拦下之后的版本，"
                        + "排反了留痕里就躺着一段违规原文");
    }

    @Test
    @DisplayName("站55-41：真实装配出来的生效链里，内容风控已挂上且位置符合契约")
    void sensitiveWordIsMountedInTheRightPlace() {
        AgentProperties properties = MvpTestFixtures.props();
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(properties);
        MvpAgentFactory factory = new MvpAgentFactory(new MvpTestFixtures.CapturingModel(),
                properties, governance, new InMemoryAgentStateStore());

        ReActAgent agent = factory.create("u1", "u1-s");
        List<MiddlewareBase> effective = agent.getMiddlewares();

        int sensitivePos = positionOf(effective, SensitiveWordMiddleware.class);
        int redactionPos = positionOf(effective, RedactionMiddleware.class);
        int auditPos = positionOf(effective, AuditTrailMiddleware.class);

        assertTrue(sensitivePos >= 0, "内容风控必须装上（否则违规内容直接出网），实际链: " + effective);
        assertTrue(sensitivePos < redactionPos,
                "内容风控必须在脱敏【之外】（列表里更靠前 = 更外），实际: 风控@" + sensitivePos
                        + " 脱敏@" + redactionPos);
        assertTrue(sensitivePos > auditPos,
                "内容风控必须在审计【之内】，实际: 风控@" + sensitivePos + " 审计@" + auditPos);
    }

    @Test
    @DisplayName("站57-40：站 57 的相对次序 —— 自我纠错比脱敏更内、比引用标注更内")
    void station57OrderingHolds() {
        assertTrue(MvpMiddlewareOrders.SELF_CORRECTION < MvpMiddlewareOrders.REDACTION,
                "自我纠错必须比脱敏更内 —— 它追加的纠正说明也要被脱敏处理一遍");
        assertTrue(MvpMiddlewareOrders.SELF_CORRECTION < MvpMiddlewareOrders.KNOWLEDGE_CITATION,
                "自我纠错必须比引用标注更内 —— 出站时它先补纠正、引用标注后加来源块，"
                        + "⇒ 纠正说明排在参考来源之前（纠正贴着模型原话，来源是页脚）");
    }

    @Test
    @DisplayName("站57-41：真实装配出来的生效链里，自我纠错已挂上且位置符合契约")
    void selfCorrectionIsMountedInTheRightPlace() {
        AgentProperties properties = MvpTestFixtures.props();
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(properties);
        MvpAgentFactory factory = new MvpAgentFactory(new MvpTestFixtures.CapturingModel(),
                properties, governance, new InMemoryAgentStateStore());

        ReActAgent agent = factory.create("u1", "u1-s");
        List<MiddlewareBase> effective = agent.getMiddlewares();

        int selfPos = positionOf(effective, SelfCorrectionMiddleware.class);
        int redactionPos = positionOf(effective, RedactionMiddleware.class);
        int citationPos = positionOf(effective, KnowledgeCitationMiddleware.class);

        assertTrue(selfPos >= 0, "自我纠错必须装上（否则模型编出来的完成态直接出网），实际链: " + effective);
        assertTrue(selfPos > redactionPos,
                "自我纠错必须在脱敏【之内】（列表里更靠后 = 更内），实际: 纠错@" + selfPos
                        + " 脱敏@" + redactionPos);
        assertTrue(selfPos > citationPos,
                "自我纠错必须在引用标注【之内】，实际: 纠错@" + selfPos + " 引用@" + citationPos);
    }

    /** 某个类型的中间件在生效链里的位置；找不到返回 -1。 */
    private static int positionOf(List<MiddlewareBase> chain, Class<?> type) {
        for (int i = 0; i < chain.size(); i++) {
            if (type.isInstance(chain.get(i))) {
                return i;
            }
        }
        return -1;
    }

    /** 源码根：★ 拆成多模块后，中间件分布在各模块 ⇒ 扫【全部模块】的源码根。 */
    private Path sourceRoot(String moduleRelative) {
        Path direct = Paths.get(moduleRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        return RepoPaths.at("mvp-agent", "src", "main", "java");
    }
}
