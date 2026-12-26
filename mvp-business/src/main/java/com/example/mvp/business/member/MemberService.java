package com.example.mvp.business.member;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.business.entity.MemberDO;
import com.example.mvp.identity.entity.UserAccountPO;
import com.example.mvp.business.mapper.MemberMapper;
import com.example.mvp.identity.mapper.UserAccountMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import com.example.mvp.core.context.CurrentUserContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.Set;

/**
 * 会员与账号服务（站 51，对齐生产级客服系统的 {@code MemberTools} / {@code MemberBackend}）。
 *
 * <h3>三条纪律</h3>
 * <ol>
 *   <li><b>只查不改</b>：本服务只读 {@code cs_member} 与 {@code cs_user}，
 *       不写任何一行 —— 会员档案的变更走会员中心，不走客服 Agent。</li>
 *   <li><b>数据范围按 userId 过滤</b>：{@code userId} 只来自已鉴权身份，
 *       查不到就如实说「没有会员档案」，不报错、不编造余额。</li>
 *   <li><b>口径不外溢</b>：积分规则、兑换条件、升级条件<b>都不在本系统</b>，
 *       所以返回文案只给「余额 / 即将到期 / 当前等级 / 权益清单」，
 *       并明确写清「以商城页面为准」「升级条件尚未核实」。</li>
 * </ol>
 *
 * <p><b>为什么 {@code cs_user} 要单独读一次</b>：账户状态（ACTIVE / DISABLED）
 * 决定「登不上」该怎么指引 —— 禁用账户再教他点验证码登录是纯浪费。
 * 但账号表是<b>身份表</b>，被 DAO 层用户范围拦截器列在白名单里
 * （查身份不能按身份过滤），所以这里<b>显式按 user_id 查</b>。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class MemberService {

    /** 账户问题类型（与工具入参一一对应）。 */
    public static final Set<String> ISSUE_TYPES = Set.of("LOGIN", "ACCOUNT", "PASSWORD");

    /** 权益清单的分隔符（与 {@code cs_member.benefits} 的种子写法一致）。 */
    private static final String BENEFIT_SEPARATOR = "；";

    /** 会员查询端口 —— 生产走 MyBatis-Plus，单测给假实现。 */
    public interface MemberQuery {

        /**
         * 按用户标识查会员档案。
         *
         * @param userId 用户标识（数据范围）
         * @return 会员档案；没有建档时为空
         */
        Optional<MemberDO> findByUserId(String userId);
    }

    /** 账号查询端口 —— 只读 {@code cs_user} 的状态字段。 */
    public interface AccountQuery {

        /**
         * 按用户标识查账号。
         *
         * @param userId 用户标识
         * @return 账号；账号表里没有这一行时为空
         */
        Optional<UserAccountPO> findByUserId(String userId);
    }

    private final MemberQuery memberQuery;
    private final AccountQuery accountQuery;

    @Autowired
    public MemberService(MemberMapper memberMapper, UserAccountMapper userAccountMapper) {
        this(userId -> {
            if (memberMapper == null) {
                throw new ServiceException(ErrorCode.INTERNAL_ERROR, "会员服务不可用（数据库未配置）");
            }
            // ⚠️ 在「本次操作认定的身份」下查：cs_member 会被 DAO 层用户范围拦截器补
            //    AND user_id = 当前线程身份 —— 显式带上同一个 userId，两层口径才一致
            //    （否则可能出现「service 按 A 查、DAO 按 B 查」的静默查不到）。
            return CurrentUserContext.callWith(userId, () -> Optional.ofNullable(memberMapper.selectOne(
                    new LambdaQueryWrapper<MemberDO>().eq(MemberDO::getUserId, userId))));
        }, userId -> {
            if (userAccountMapper == null) {
                throw new ServiceException(ErrorCode.INTERNAL_ERROR, "会员服务不可用（数据库未配置）");
            }
            // cs_user 在 DAO 拦截器的白名单里（身份表不按身份过滤），这里显式按 user_id 查。
            return Optional.ofNullable(userAccountMapper.selectOne(
                    new LambdaQueryWrapper<UserAccountPO>().eq(UserAccountPO::getUserId, userId)));
        });
    }

    /** 单测用：直接给两个查询实现。 */
    public MemberService(MemberQuery memberQuery, AccountQuery accountQuery) {
        this.memberQuery = memberQuery;
        this.accountQuery = accountQuery;
    }

    /**
     * 积分余额与即将到期积分。
     *
     * @param userId 当前用户（来自已鉴权身份）
     * @return 给模型看的事实描述
     * @throws ServiceException 没有会员档案（不编造余额）
     */
    public String pointsSummary(String userId) {
        MemberDO member = requireMember(userId);
        long points = member.getPoints() == null ? 0L : member.getPoints();
        long expiring = member.getExpiringPoints() == null ? 0L : member.getExpiringPoints();
        StringBuilder sb = new StringBuilder();
        sb.append("积分余额 ").append(points).append(" 分");
        if (expiring > 0) {
            sb.append("；其中 ").append(expiring).append(" 分即将到期");
        }
        // ⚠️ 规则不在本系统 —— 兑换条件、抵扣比例、到期处置都得以商城页面为准。
        //    不写这句，模型就会顺手编一句「可抵扣 12.8 元」。
        sb.append("。⚠️ 积分规则与兑换条件以商城页面为准，本工具不承诺任何兑换结果，")
                .append("也不承诺到期积分如何处置。");
        return sb.toString();
    }

    /**
     * 会员等级与权益清单。
     *
     * @param userId 当前用户（来自已鉴权身份）
     * @return 给模型看的事实描述
     * @throws ServiceException 没有会员档案
     */
    public String levelSummary(String userId) {
        MemberDO member = requireMember(userId);
        StringBuilder sb = new StringBuilder();
        sb.append("会员等级：").append(member.getLevel() == null ? "未标注" : member.getLevel());
        String benefits = member.getBenefits();
        if (benefits != null && !benefits.isBlank()) {
            sb.append("；权益：").append(benefits.replace(BENEFIT_SEPARATOR, "、"));
        } else {
            sb.append("；权益清单暂未登记");
        }
        // ⚠️ 升级条件本系统【没有核实】—— 不写这句，模型会照着商城经验编一个门槛。
        sb.append("。⚠️ 等级升级条件尚未核实，请勿向用户承诺何时升级、能升到哪一级。");
        return sb.toString();
    }

    /**
     * 账户 / 登录类问题的处置指引。
     *
     * <p><b>本方法只给指引，不改任何数据</b>：不重置密码、不解封账号、不代用户操作。
     * 涉及风控一律转人工 —— 这不是保守，是这类问题没有自助解法的现实。</p>
     *
     * @param issueType   问题类型：LOGIN / ACCOUNT / PASSWORD
     * @param description 用户原话（可空，只用于让指引更贴题）
     * @param userId      当前用户（来自已鉴权身份）
     * @return 给模型看的处置指引
     * @throws ClientException 问题类型非法
     */
    public String accountGuidance(String issueType, String description, String userId) {
        String type = normalizeIssueType(issueType);
        Optional<UserAccountPO> account = userId == null || userId.isBlank()
                ? Optional.empty() : accountQuery.findByUserId(userId);

        StringBuilder sb = new StringBuilder();
        sb.append("账户问题类型：").append(type);
        if (description != null && !description.isBlank()) {
            sb.append("；用户原话：").append(truncate(description, 200));
        }
        sb.append('。');
        // ⚠️ 账户实际状态放在最前面：三类问题的处置都取决于它是 ACTIVE 还是被禁用 ——
        //    对着被禁用的账户教「点验证码登录」是纯浪费用户时间。
        sb.append("处置指引：").append(accountState(account)).append('；');

        switch (type) {
            case "LOGIN" -> sb.append(loginGuidance());
            case "PASSWORD" -> sb.append(passwordGuidance());
            default -> sb.append(accountGuidanceText());
        }
        return sb.toString();
    }

    /** 登录类：只给可自助执行的步骤。 */
    private String loginGuidance() {
        return "① 确认使用注册手机号或登录名登录；② 优先用登录页的「验证码登录」；"
                + "③ 仍然失败再走「忘记密码」重置流程。"
                + "⚠️ 本工具不会重置密码、不会解封账号、不会代你操作账号；"
                + "若页面提示风控或连续多次失败，请转人工核验。";
    }

    /** 密码类：只给自助路径，且明确「客服不该知道你的密码」。 */
    private String passwordGuidance() {
        return "在登录页点「忘记密码」，按注册手机号走重置流程。"
                + "⚠️ 本工具不会重置密码、不会生成新密码、也不会把密码告诉你；"
                + "若账户被禁用，重置密码也登不上，请转人工核验。";
    }

    /** 账号异常：基本都落到风控，自助没有解法 —— 直说转人工。 */
    private String accountGuidanceText() {
        return "「账号异常」通常是风控拦截或资料不一致，"
                + "请准备好注册手机号与最近一次登录信息，转人工核验。"
                + "⚠️ 本工具不会解封账号、不会修改账户资料、不会代你操作；涉及风控一律转人工。";
    }

    /** 账户状态短语 —— 只说表里有的事实，查不到就说查不到。 */
    private String accountState(Optional<UserAccountPO> account) {
        if (account.isEmpty()) {
            return "账户表里没有查到当前用户的记录，无法核对账户实际状态";
        }
        String status = account.get().getStatus();
        if (status == null || status.isBlank()) {
            return "账户状态未登记";
        }
        if ("ACTIVE".equals(status)) {
            return "账户状态正常（ACTIVE）";
        }
        // ⚠️ 非 ACTIVE 一律往「转人工」上引：禁用 / 锁定 / 风控标记都不是自助能解的。
        return "账户状态为 " + status + "（非正常，自助无法恢复，请转人工核验）";
    }

    /** 取会员档案 —— 查不到就是「没有会员档案」，不编造余额。 */
    private MemberDO requireMember(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "会员查询缺少用户标识（身份上下文未建立）");
        }
        // ⚠️ 用 ServiceException 而不是 ClientException：
        //    「没有会员档案」既不是参数错（用户没错），也不是基础设施故障 ——
        //    它是一个业务状态。与 RefundRequestService 的「资格不过」同一口径。
        return memberQuery.findByUserId(userId)
                .orElseThrow(() -> new ServiceException(ErrorCode.INTERNAL_ERROR,
                        "未查到会员档案（该用户可能尚未开通会员）"));
    }

    /** 问题类型归一 —— 非法取值要说清可选值，让模型能自纠。 */
    private String normalizeIssueType(String raw) {
        String v = raw == null ? "" : raw.trim().toUpperCase(java.util.Locale.ROOT);
        if (v.isEmpty()) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "issueType 不能为空。可选值：LOGIN（登录）/ ACCOUNT（账号异常）/ PASSWORD（密码）");
        }
        if (!ISSUE_TYPES.contains(v)) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "issueType 取值非法：「" + raw + "」。可选值："
                            + String.join(" / ", ISSUE_TYPES));
        }
        return v;
    }

    private static String truncate(String text, int maxLen) {
        return text.length() > maxLen ? text.substring(0, maxLen) + "…" : text;
    }
}
