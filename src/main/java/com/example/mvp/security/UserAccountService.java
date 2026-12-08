package com.example.mvp.security;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.common.ErrorCode;
import com.example.mvp.dao.entity.UserAccountPO;
import com.example.mvp.dao.mapper.UserAccountMapper;
import com.example.mvp.exception.ClientException;
import com.example.mvp.exception.ServiceException;
import com.example.mvp.service.demo.OrderDemoSeeder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/**
 * 用户账户服务 —— 注册 / 登录 / 令牌纪元。
 *
 * <p><b>⚠️ 与 {@code OrderService} 同样按 {@code mvp.datasource.enabled} 门控</b>：
 * 没有数据库时本 Bean 不注册，鉴权拦截器拿不到它 ⇒ 应用仍能以「无鉴权 demo」形态启动。
 * <b>两种启动形态都要能跑</b>（站 7 定的纪律）。</b></p>
 *
 * <h3>三条安全纪律</h3>
 * <ol>
 *   <li><b>密码只存 BCrypt 哈希</b>，字段名就叫 {@code passwordHash} ——
 *       让「明文」这个词在代码里不存在；</li>
 *   <li><b>登录失败不区分「用户不存在」与「密码错」</b> ——
 *       都返回同一句「用户名或密码错误」，否则能被用来<b>枚举用户名</b>；</li>
 *   <li><b>错误码用 {@code UNAUTHORIZED}</b> 而不是 {@code INVALID_PARAM} ——
 *       前端要靠它区分「该跳登录页」与「表单填错了」。</li>
 * </ol>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class UserAccountService {

    private final UserAccountMapper userAccountMapper;

    /**
     * ★ 站 11：演示订单播种器 —— <b>可选依赖</b>。
     *
     * <p>用 {@code ObjectProvider} 而不是直接注入：它只在
     * {@code mvp.datasource.enabled=true} 时才注册，
     * 直接注入会让「不装数据库也能跑」的形态启动失败。</p>
     */
    private final ObjectProvider<OrderDemoSeeder> demoSeederProvider;

    /** BCrypt：自带盐、慢哈希（抗暴力破解），强度默认 10。 */
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public UserAccountService(UserAccountMapper userAccountMapper,
                              ObjectProvider<OrderDemoSeeder> demoSeederProvider) {
        this.userAccountMapper = userAccountMapper;
        this.demoSeederProvider = demoSeederProvider;
    }

    /**
     * 注册。
     *
     * @param username 登录名
     * @param password 明文密码（<b>只在这一刻存在</b>，立刻哈希）
     * @param nickname 昵称（可空）
     * @return 新建的账户
     * @throws ClientException 用户名已被占用
     */
    public UserAccountPO register(String username, String password, String nickname) {
        String name = normalizeUsername(username);
        validatePassword(password);

        if (findByUsername(name).isPresent()) {
            throw new ClientException(ErrorCode.USERNAME_TAKEN, "用户名已被占用：" + name);
        }

        UserAccountPO account = new UserAccountPO();
        account.setUserId("u-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        account.setUsername(name);
        account.setPasswordHash(passwordEncoder.encode(password));
        account.setNickname(nickname == null || nickname.isBlank() ? name : nickname.trim());
        account.setSessionEpoch(0L);
        account.setStatus("ACTIVE");
        userAccountMapper.insert(account);

        // ★ 站 11：给新用户播种几条【他自己的】演示订单 ——
        //   订单工具现在按 (order_no, user_id) 过滤，没有自己的单就没法验证隔离。
        //   播种失败不影响注册（seeder 内部只记 WARN）。
        OrderDemoSeeder seeder = demoSeederProvider == null
                ? null : demoSeederProvider.getIfAvailable();
        if (seeder != null) {
            seeder.seedFor(account.getUserId());
        }
        return account;
    }

    /**
     * 校验用户名与密码。
     *
     * @return 校验通过的账户
     * @throws ClientException 用户名不存在或密码错（<b>两者返回同一句话</b>，防枚举）
     */
    public UserAccountPO authenticate(String username, String password) {
        String name = normalizeUsername(username);
        UserAccountPO account = findByUsername(name).orElse(null);

        // ⚠️ 用户不存在时也要跑一次 BCrypt —— 否则「用户不存在」比「密码错」快很多，
        //    攻击者能用响应时间差枚举用户名。
        //    这是「防时序攻击」的标准做法。
        boolean ok;
        if (account == null) {
            passwordEncoder.encode(password == null ? "" : password);
            ok = false;
        } else {
            ok = passwordEncoder.matches(password == null ? "" : password, account.getPasswordHash());
        }

        if (!ok || account == null) {
            throw new ClientException(ErrorCode.UNAUTHORIZED, "用户名或密码错误");
        }
        if (!"ACTIVE".equals(account.getStatus())) {
            throw new ClientException(ErrorCode.UNAUTHORIZED, "账户已被禁用");
        }
        return account;
    }

    /**
     * 按 userId 查账户 —— <b>验签时用</b>（比对 epoch）。
     */
    public Optional<UserAccountPO> findByUserId(String userId) {
        if (userId == null || userId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(userAccountMapper.selectOne(
                new LambdaQueryWrapper<UserAccountPO>().eq(UserAccountPO::getUserId, userId)));
    }

    /**
     * 令牌纪元是否仍然有效。
     *
     * <p>验签通过<b>不代表</b>令牌有效 —— 还要比对 epoch。
     * 「踢人」就是把库里的 epoch 加一，之后所有旧令牌在这里被拒。</p>
     */
    public boolean isEpochValid(String userId, long tokenEpoch) {
        return findByUserId(userId)
                .map(account -> account.getSessionEpoch() != null
                        && account.getSessionEpoch() == tokenEpoch)
                .orElse(false);
    }

    /**
     * 踢人：让该用户所有已签发的 JWT 立即失效。
     *
     * @return 被失效的令牌纪元
     */
    public long revokeSessions(String userId) {
        UserAccountPO account = findByUserId(userId)
                .orElseThrow(() -> new ClientException(ErrorCode.UNAUTHORIZED, "用户不存在"));
        long next = (account.getSessionEpoch() == null ? 0L : account.getSessionEpoch()) + 1;
        account.setSessionEpoch(next);
        userAccountMapper.updateById(account);
        return next;
    }

    /** 按登录名查。 */
    private Optional<UserAccountPO> findByUsername(String username) {
        return Optional.ofNullable(userAccountMapper.selectOne(
                new LambdaQueryWrapper<UserAccountPO>().eq(UserAccountPO::getUsername, username)));
    }

    /** 登录名归一化 + 长度校验。 */
    private String normalizeUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "用户名不能为空");
        }
        String name = username.trim();
        if (name.length() < 3 || name.length() > 32) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "用户名长度须为 3–32 个字符");
        }
        return name;
    }

    /** 密码强度校验。 */
    private void validatePassword(String password) {
        if (password == null || password.length() < 6) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "密码长度至少 6 位");
        }
        if (password.length() > 64) {
            // BCrypt 有 72 字节上限，超长会被静默截断 —— 直接拒绝更明确
            throw new ClientException(ErrorCode.INVALID_PARAM, "密码长度不能超过 64 位");
        }
    }

    /** 密码编码器（测试与装配用）。 */
    PasswordEncoder passwordEncoder() {
        return passwordEncoder;
    }

    /** 数据库不可用时的明确错误（装配期防御，正常不会走到）。 */
    static ServiceException unavailable() {
        return new ServiceException(ErrorCode.INTERNAL_ERROR, "账户服务不可用（数据库未配置）");
    }
}
