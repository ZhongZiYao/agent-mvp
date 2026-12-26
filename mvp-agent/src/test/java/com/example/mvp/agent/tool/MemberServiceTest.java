package com.example.mvp.agent.tool;

import com.example.mvp.agent.tool.AfterSaleTools;
import com.example.mvp.agent.tool.MemberTools;
import com.example.mvp.business.entity.MemberDO;
import com.example.mvp.business.member.MemberService;
import com.example.mvp.identity.entity.UserAccountPO;
import com.example.mvp.core.exception.AbstractException;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 51：会员与账号域的<b>口径测试</b>。
 *
 * <p>本类盯住三件事：</p>
 * <ol>
 *   <li><b>只给事实</b>：余额、到期积分、等级、权益 —— 一个数都不多给；</li>
 *   <li><b>查不到就说查不到</b>：没有会员档案时不编一个 0 余额出来；</li>
 *   <li><b>不承诺</b>：积分规则、升级条件、账户处置的口径写死在文案里。</li>
 * </ol>
 */
class MemberServiceTest {

    private static final String USER = "u-demo";

    /** 编造的时效承诺一律不许出现（工具描述与返回文案都查）。 */
    private static final List<String> FORBIDDEN = List.of(
            "预计明天", "24小时内", "马上发货", "立即发货", "保证到账", "当天发货", "今日发出");

    private static MemberDO member() {
        MemberDO m = new MemberDO();
        m.setUserId(USER);
        m.setLevel("GOLD");
        m.setPoints(1280L);
        m.setExpiringPoints(200L);
        m.setBenefits("免运费；专属客服通道；生日双倍积分");
        return m;
    }

    private static UserAccountPO account(String status) {
        UserAccountPO a = new UserAccountPO();
        a.setUserId(USER);
        a.setStatus(status);
        return a;
    }

    /** 构造服务：查不到时返回空（与生产同一口径 —— 不给「默认会员」兜底）。 */
    private static MemberService service(MemberDO member, UserAccountPO account) {
        return new MemberService(
                userId -> member != null && USER.equals(userId) ? Optional.of(member) : Optional.empty(),
                userId -> account != null && USER.equals(userId) ? Optional.of(account) : Optional.empty());
    }

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId(USER).sessionId("s-1").build();
    }

    @Test
    @DisplayName("站51-1：积分只给余额与到期数，不替商城算兑换")
    void pointsReportBalanceOnly() {
        String text = service(member(), null).pointsSummary(USER);
        assertTrue(text.contains("1280"), "应报出积分余额：" + text);
        assertTrue(text.contains("200"), "应报出即将到期积分：" + text);
        assertTrue(text.contains("商城页面为准"), "必须把规则口径交给商城页面：" + text);
        assertFalse(text.contains("可抵扣"), "不得替商城算抵扣金额：" + text);
        assertFalse(text.contains("抵扣"), "不得出现未经核实的抵扣口径：" + text);
    }

    @Test
    @DisplayName("站51-2：等级给等级与权益，但不说升级门槛")
    void levelReportsLevelWithoutUpgradePromise() {
        String text = service(member(), null).levelSummary(USER);
        assertTrue(text.contains("GOLD"), "应报出等级：" + text);
        assertTrue(text.contains("免运费"), "应报出权益：" + text);
        assertTrue(text.contains("升级条件尚未核实"), "必须写明升级条件未核实：" + text);
        // ⚠️ 只查「门槛式承诺」这几个词，不断言含「升级」的整句 ——
        //    「请勿承诺何时升级」本身就是我们要写的提醒，不能被自己的断言打红。
        assertFalse(text.contains("再消费"), "不得编升级门槛：" + text);
        assertFalse(text.contains("消费满"), "不得编升级门槛：" + text);
        assertFalse(text.contains("即可升级"), "不得编升级门槛：" + text);
        assertFalse(text.contains("升级至"), "不得承诺升到哪一级：" + text);
    }

    @Test
    @DisplayName("站51-3：没有会员档案 ⇒ 如实说查不到，不编造余额")
    void missingMemberIsNotFabricated() {
        MemberService svc = service(null, null);
        assertThrows(AbstractException.class, () -> svc.pointsSummary(USER));
        // 工具层要把这条如实转述，而不是崩栈或给一个 0 余额
        String text = new MemberTools(svc).queryPoints(ctx());
        assertTrue(text.contains("未查到会员档案"), "应如实说没有档案：" + text);
        assertFalse(text.contains("0 分"), "不得编造余额：" + text);
    }

    @Test
    @DisplayName("站51-4：账户被禁用 ⇒ 指引转人工，不说已解封")
    void disabledAccountGoesToHuman() {
        String text = service(member(), account("DISABLED")).accountGuidance("LOGIN", "提示账号被锁定", USER);
        assertTrue(text.contains("转人工"), "禁用账户应转人工：" + text);
        assertTrue(text.contains("DISABLED"), "应报出账户实际状态：" + text);
        assertFalse(text.contains("已解封"), "不得声称已解封：" + text);
        assertFalse(text.contains("已重置"), "不得声称已重置密码：" + text);
    }

    @Test
    @DisplayName("站51-5：账户正常 ⇒ 给可自助的步骤，但仍不代客操作")
    void activeAccountGetsSelfServiceSteps() {
        String text = service(member(), account("ACTIVE")).accountGuidance("LOGIN", "登不上去", USER);
        assertTrue(text.contains("验证码登录"), "应给可自助的步骤：" + text);
        assertTrue(text.contains("忘记密码"), "应给重置入口：" + text);
        assertFalse(text.contains("已重置密码"), "不得声称已重置密码：" + text);
        assertFalse(text.contains("已解封"), "不得声称已解封：" + text);
    }

    @Test
    @DisplayName("站51-6：账户表里查无此行 ⇒ 说查不到，而不是说账户异常")
    void unknownAccountIsReportedAsUnknown() {
        String text = service(member(), null).accountGuidance("ACCOUNT", "账号异常", USER);
        assertTrue(text.contains("没有查到"), "应如实说查不到账户记录：" + text);
        assertFalse(text.contains("账户状态正常"), "查不到就不许给状态结论：" + text);
    }

    @Test
    @DisplayName("站51-7：非法 issueType ⇒ 说清可选值，让模型能自纠")
    void invalidIssueTypeIsSelfCorrectable() {
        AbstractException e = assertThrows(AbstractException.class,
                () -> service(member(), null).accountGuidance("WHAT", null, USER));
        assertTrue(e.getMessage().contains("LOGIN"), "错误信息应列出可选值：" + e.getMessage());
    }

    @Test
    @DisplayName("站51-8：工具描述带触发语、不承诺时效；无服务时如实降级")
    void toolDescriptionsAndDegradation() {
        Map<String, String> descriptions = toolDescriptions(MemberTools.class);
        assertEquals(3, descriptions.size(), "会员域应有 3 个工具：" + descriptions.keySet());
        for (Map.Entry<String, String> entry : descriptions.entrySet()) {
            String desc = entry.getValue();
            assertTrue(desc.contains("当"),
                    "工具 " + entry.getKey() + " 的描述缺「当…时调用」的触发语：" + desc);
            for (String bad : FORBIDDEN) {
                assertFalse(desc.contains(bad),
                        "工具 " + entry.getKey() + " 的描述出现编造的时效承诺「" + bad + "」：" + desc);
            }
        }
        // 服务不可用（数据库未配置）⇒ 如实降级，不编数据
        String degraded = new MemberTools(null).queryPoints(ctx());
        assertTrue(degraded.contains("未接入"), "应如实说明未接入数据源：" + degraded);
        // 身份缺失 ⇒ 拒绝查询（fail-closed）
        String noIdentity = new MemberTools(service(member(), null))
                .queryPoints(RuntimeContext.builder().sessionId("s-1").build());
        assertTrue(noIdentity.contains("身份"), "身份缺失应拒绝查询：" + noIdentity);
    }

    /** 反射收集工具的 {@code @Tool} 描述 —— 描述是给模型看的「契约」，要能被测到。 */
    private static Map<String, String> toolDescriptions(Class<?> clazz) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Method method : clazz.getDeclaredMethods()) {
            Tool tool = method.getAnnotation(Tool.class);
            if (tool == null) {
                continue;
            }
            String name = tool.name() == null || tool.name().isBlank() ? method.getName() : tool.name();
            out.put(name, tool.description());
        }
        return out;
    }
}
