package com.example.mvp.agent.tool;

import com.example.mvp.core.exception.AbstractException;
import com.example.mvp.business.member.MemberService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * 会员与账号工具组（站 51，对齐生产级客服系统的 {@code MemberTools}）。
 *
 * <p><b>身份从 {@code RuntimeContext} 来，不从参数来</b>（与 {@code OrderTools} 同一纪律）：
 * 这三个工具<b>没有 userId 参数</b> —— 身份只能来自已鉴权上下文，
 * 让模型填 userId 等于让用户自己填。</p>
 *
 * <h3>⚠️ 三条「不承诺」纪律</h3>
 * <ul>
 *   <li><b>积分</b>：规则与兑换条件在商城页面，本工具只给余额与即将到期数；</li>
 *   <li><b>等级</b>：升级条件尚未核实，不承诺「再消费多少可升级」；</li>
 *   <li><b>账户</b>：不重置密码、不解封账号、不代用户操作 —— 涉及风控一律转人工。</li>
 * </ul>
 * <p>这三条既写在<b>描述</b>里（给模型看），也写在<b>返回文案</b>里（模型会照着复述）。
 * 只写一处不够：模型看到的是「描述 + 工具结果」两份东西。</p>
 */
public class MemberTools {

    private final MemberService memberService;

    /**
     * 构造。
     *
     * @param memberService 会员服务；<b>允许为 null</b> ——
     *                      表示「数据库未配置」，此时工具会明确说明而不是编造数据。
     */
    public MemberTools(MemberService memberService) {
        this.memberService = memberService;
    }

    /**
     * 查积分余额与即将到期积分（只读）。
     *
     * @param context 运行时上下文（框架注入）—— <b>userId 只能从这里取</b>
     * @return 积分事实描述
     */
    @Tool(
            name = "query_points",
            description = "查询当前用户的会员积分余额与即将到期积分（只读，不会修改任何数据）。"
                    + "当用户问「我有多少积分」「积分什么时候过期」「积分能抵多少钱」时调用。"
                    + "无参数 —— 身份取自当前会话，不要向用户索要 userId。"
                    + "返回积分余额与即将到期积分数。"
                    + "⚠️ 积分规则与兑换条件以商城页面为准，本工具不承诺任何兑换结果，"
                    + "也不承诺到期积分如何处置、能否延期。")
    public String queryPoints(RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，暂不能查询积分。请提示用户重新登录后再试。";
        }
        if (memberService == null) {
            return "当前未接入会员数据源，无法查询积分。请提示用户稍后再试，或转人工处理。";
        }
        try {
            return memberService.pointsSummary(userId);
        } catch (AbstractException e) {
            return "查询失败：" + e.getMessage();
        }
    }

    /**
     * 查会员等级与权益清单（只读）。
     *
     * @param context 运行时上下文（框架注入）
     * @return 等级与权益描述
     */
    @Tool(
            name = "query_member_level",
            description = "查询当前用户的会员等级与对应权益清单（只读，不会修改任何数据）。"
                    + "当用户问「我是什么会员等级」「会员有什么权益」「怎么升级会员」时调用。"
                    + "无参数 —— 身份取自当前会话，不要向用户索要 userId。"
                    + "返回当前等级与权益清单。"
                    + "⚠️ 等级升级条件尚未核实，请勿向用户承诺何时升级、能升到哪一级、还差多少消费额。")
    public String queryMemberLevel(RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，暂不能查询会员等级。请提示用户重新登录后再试。";
        }
        if (memberService == null) {
            return "当前未接入会员数据源，无法查询会员等级。请提示用户稍后再试，或转人工处理。";
        }
        try {
            return memberService.levelSummary(userId);
        } catch (AbstractException e) {
            return "查询失败：" + e.getMessage();
        }
    }

    /**
     * 账户 / 登录类问题的处置指引（只给指引，不改任何数据）。
     *
     * @param issueType   问题类型：LOGIN / ACCOUNT / PASSWORD
     * @param description 用户原话（可空）
     * @param context     运行时上下文（框架注入）
     * @return 处置指引
     */
    @Tool(
            name = "resolve_account_issue",
            description = "处理账户/登录类问题并给出处置指引（只给指引，不会修改任何数据）。"
                    + "当用户反馈「登不上」「登录不了」「账号异常」「忘记密码」「验证码收不到」时调用。"
                    + "issueType 必填，取值 LOGIN（登录问题）/ ACCOUNT（账号异常）/ PASSWORD（密码问题）；"
                    + "description 可选，填用户的原话，便于判断是哪一类。"
                    + "返回基于账户表实际状态的处置指引。"
                    + "⚠️ 本工具不会重置密码、不会解封账号、不会代用户操作；涉及风控一律转人工处理。"
                    + "⚠️ 指引里若出现「转人工」，请照此转，不要自行给出解封或重置的承诺。")
    public String resolveAccountIssue(
            @ToolParam(name = "issueType", description = "账户问题类型：LOGIN（登录）/ ACCOUNT（账号异常）/ PASSWORD（密码）")
            String issueType,
            @ToolParam(name = "description", description = "用户原话（可选），如「提示账号被锁定」", required = false)
            String description,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，暂不能处理账户问题。请提示用户重新登录后再试，或转人工处理。";
        }
        if (memberService == null) {
            return "当前未接入账户数据源，无法核对账户状态。请提示用户稍后再试，或转人工处理。";
        }
        try {
            return memberService.accountGuidance(issueType, description, userId);
        } catch (AbstractException e) {
            return "未处理：" + e.getMessage();
        }
    }
}
