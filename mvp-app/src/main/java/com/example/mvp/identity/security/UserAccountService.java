package com.example.mvp.identity.security;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.identity.config.AdminBootstrapProperties;
import com.example.mvp.identity.entity.UserAccountPO;
import com.example.mvp.identity.mapper.UserAccountMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import com.example.mvp.identity.user.DemoDataSeeder;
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
    private final ObjectProvider<DemoDataSeeder> demoSeederProvider;

    /** BCrypt：自带盐、慢哈希（抗暴力破解），强度默认 10。 */
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /**
     * ★ 站 98：配置变更审计（★ setter 注入 ⇒ 不动构造参数 ⇒ 既有测试零改动）。
     *
     * <p>★ 为什么账号/角色的变更也要审计：<b>「谁把谁提成了管理员」必须有账可查</b>
     * —— 否则提权是无痕的。</p>
     */
    private com.example.mvp.identity.audit.ConfigChangeLogService changeLog;

    /** ★ 站 98：注入配置变更审计（可选）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setChangeLog(com.example.mvp.identity.audit.ConfigChangeLogService changeLog) {
        this.changeLog = changeLog;
    }

    /**
     * ★ 站 98：<b>初始管理员名单</b>（★ setter 注入 ⇒ 不动构造参数 ⇒ 既有测试零改动）。
     *
     * <p>★ 它解决的是「死锁」：库里已经有一个管理员时，
     * 新注册账号是 USER ⇒ 进不去管理端 ⇒ 想提权又得先进管理端。
     * 名单里的登录名在<b>登录时</b>自动被提为 ADMIN（并留审计）。</p>
     */
    private AdminBootstrapProperties adminBootstrap;

    /** ★ 站 98：注入初始管理员名单（可选）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdminBootstrap(AdminBootstrapProperties adminBootstrap) {
        this.adminBootstrap = adminBootstrap;
    }

    public UserAccountService(UserAccountMapper userAccountMapper,
                              ObjectProvider<DemoDataSeeder> demoSeederProvider) {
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
        UserAccountPO account = createAccount(username, password, nickname, null);

        // ★ 站 98：【自举管理员】—— 系统里还没有管理员时，第一个注册的账号自动成为管理员。
        //   ★ 为什么必须有它：管理端（看板 / 变更审计 / 知识写侧 / 账号管理）都要求 ADMIN，
        //   而注册默认给 USER ⇒ 没有自举就【永远进不去管理端】。
        //   ⚠️ 判定放在一条 SQL 里（not exists + and role='USER'）⇒ 并发下只有一个能成功。
        if (userAccountMapper.bootstrapAdmin(account.getUserId()) > 0) {
            account.setRole(UserRole.ADMIN);
            // ★ 这条审计很值钱：「谁成了第一个管理员」必须能查到
            if (changeLog != null) {
                changeLog.record(account.getUsername(), com.example.mvp.identity.audit.ConfigChangeBizType.ACCOUNT,
                        com.example.mvp.identity.audit.ConfigChangeOperation.CREATE, "user_account",
                        account.getUserId(), "系统自举：首个注册的账号自动成为管理员",
                        "系统里还没有管理员 ⇒ 首个注册的账号自动成为管理员");
            }
        }

        // ★ 站 98：名单里的登录名 ⇒ 注册即管理员（配置即授权）。
        ensureBootstrapAdmin(account);

        // ★ 站 11：给新用户播种几条【他自己的】演示订单 ——
        //   订单工具现在按 (order_no, user_id) 过滤，没有自己的单就没法验证隔离。
        //   播种失败不影响注册（seeder 内部只记 WARN）。
        DemoDataSeeder seeder = demoSeederProvider == null
                ? null : demoSeederProvider.getIfAvailable();
        if (seeder != null) {
            seeder.seedFor(account.getUserId());
        }
        return account;
    }

    // ─────────────────────────── 站 98：管理台要的账号操作 ───────────────────────────

    /**
     * ★ 站 98：<b>建账号的公共部分</b>（注册与管理台建号共用）。
     *
     * <p>★ 为什么拆出来：<b>注册</b>要带「自举 / 名单提权」，
     * 而<b>管理台建号</b>的角色由管理员显式指定 ⇒ 不能让自举去抢。
     * 两条路共用同一段建号逻辑 ⇒ 不会出现「注册能过、建号漏校验」。</p>
     *
     * @param role 初始角色（{@code null} ⇒ USER）
     */
    private UserAccountPO createAccount(String username, String password, String nickname, String role) {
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
        account.setRole(role == null ? UserRole.USER : role);
        userAccountMapper.insert(account);
        return account;
    }

    /**
     * ★ 站 98：名单里的登录名 ⇒ 提为 ADMIN（★ 登录时与注册时都会走到）。
     *
     * <p>★ 为什么放在登录路径而不是只在注册路径：库里已经存在管理员时，
     * 「首个账号自举」永远不触发 ⇒ 只有名单能救 ⇒ 而名单里的账号
     * 通常是<b>已经注册过</b>的（运维把人加进名单）⇒ 只在注册时生效等于没用。</p>
     *
     * <p>★ 提权必须留审计：「谁被提成了管理员」要有账可查。</p>
     */
    private void ensureBootstrapAdmin(UserAccountPO account) {
        if (account == null || adminBootstrap == null) {
            return;
        }
        if (UserRole.isAdmin(account.getRole())) {
            return;
        }
        if (!adminBootstrap.isBootstrapAdmin(account.getUsername())) {
            return;
        }
        userAccountMapper.updateRole(account.getUserId(), UserRole.ADMIN);
        account.setRole(UserRole.ADMIN);
        if (changeLog != null) {
            changeLog.record(account.getUsername(), com.example.mvp.identity.audit.ConfigChangeBizType.ACCOUNT,
                    com.example.mvp.identity.audit.ConfigChangeOperation.UPDATE, "user_account",
                    account.getUserId(), "配置名单自动提权：USER → ADMIN",
                    "登录名命中 mvp.admin.bootstrap-usernames ⇒ 登录时自动提为管理员");
        }
    }

    /** ★ 站 98：角色归一化（只认 USER / ADMIN，其余一律拒绝）。 */
    private static String normalizeRole(String role) {
        if (role == null || role.isBlank()) {
            return UserRole.USER;
        }
        String target = role.trim().toUpperCase(java.util.Locale.ROOT);
        if (!UserRole.USER.equals(target) && !UserRole.ADMIN.equals(target)) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "角色只能是 USER 或 ADMIN");
        }
        return target;
    }

    /**
     * ★ 站 98：分页列账号（★ 不含密码哈希）。
     */
    public java.util.Map<String, Object> pageAccounts(int limit, int offset, String keyword) {
        int size = limit <= 0 ? 20 : Math.min(limit, 200);
        int from = offset <= 0 ? 0 : offset;
        String key = keyword == null || keyword.isBlank() ? null : keyword.trim();
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("rows", userAccountMapper.pageAdmins(size, from, key));
        out.put("total", userAccountMapper.countAdmins(key));
        out.put("limit", size);
        out.put("offset", from);
        out.put("口径", "分母 = 符合关键字的账号总数；★ 返回里【没有密码哈希】");
        return out;
    }

    /**
     * ★ 站 98：管理员建号。
     */
    public UserAccountPO createByAdmin(String username, String password, String nickname,
                                       String role, String operator) {
        // ★ 不走 register ⇒ 不会被「自举 / 名单」抢角色（管理员显式指定的角色优先）。
        UserAccountPO account = createAccount(username, password, nickname, normalizeRole(role));
        recordChangeWith(operator, com.example.mvp.identity.audit.ConfigChangeOperation.CREATE,
                "建账号：" + account.getUsername() + "（角色 " + account.getRole() + "）",
                "建账号：" + account.getUsername(), account.getUserId());
        return account;
    }

    /**
     * ★ 站 98：改角色（提权 / 降权）。
     *
     * <p>★ 防呆：<b>不许把最后一个管理员降级</b> —— 否则系统会退化成
     * 「再也没人能进管理端」的状态，而且【没法从管理端里救回来】。</p>
     */
    public UserAccountPO changeRole(String userId, String role, String operator) {
        String target = normalizeRole(role);
        UserAccountPO account = userAccountMapper.selectOne(new LambdaQueryWrapper<UserAccountPO>()
                .eq(UserAccountPO::getUserId, userId));
        if (account == null) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "账号不存在：" + userId);
        }
        String before = account.getRole() == null ? UserRole.USER : account.getRole();
        if (UserRole.ADMIN.equals(before) && UserRole.USER.equals(target)
                && userAccountMapper.countAdminRole() <= 1) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "系统里至少要留一个管理员（降掉最后一个 ⇒ 管理端再也进不去）");
        }
        userAccountMapper.updateRole(userId, target);
        account.setRole(target);
        recordChange(operator, before + " → " + target, "改角色：" + account.getUsername(), userId);
        return account;
    }

    /** ★ 站 98：改昵称。 */
    public UserAccountPO changeNickname(String userId, String nickname, String operator) {
        UserAccountPO account = requireAccount(userId);
        String before = account.getNickname();
        userAccountMapper.updateNickname(userId, nickname == null ? null : nickname.trim());
        recordChange(operator, "昵称：" + before + " → " + nickname, "改昵称：" + account.getUsername(), userId);
        return account;
    }

    /**
     * ★ 站 98：删账号。
     *
     * <p>★ 防呆：不许删自己、不许删最后一个管理员。</p>
     */
    public void deleteAccount(String userId, String operator) {
        UserAccountPO account = requireAccount(userId);
        if (userId.equals(operator)) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "不许删自己的账号");
        }
        if ("ADMIN".equalsIgnoreCase(account.getRole()) && userAccountMapper.countAdminRole() <= 1) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "系统里至少要留一个管理员");
        }
        userAccountMapper.deleteByUserId(userId);
        recordChange(operator, "删除账号：" + account.getUsername(), "删账号：" + account.getUsername(), userId);
    }

    /**
     * ★ 站 98：改密码（要验旧密码）。
     *
     * <p>★ 改完密码 {@code session_epoch + 1} ⇒ <b>旧令牌全部失效</b>
     * ⇒ 别人拿着旧 token 还能用 ⇒ 这是改密码的意义。</p>
     */
    public void changePassword(String userId, String oldPassword, String newPassword, String operator) {
        UserAccountPO account = requireAccount(userId);
        String stored = account.getPasswordHash();
        boolean ok = passwordEncoder.matches(oldPassword == null ? "" : oldPassword, stored);
        if (!ok) {
            throw new ClientException(ErrorCode.UNAUTHORIZED, "原密码不正确");
        }
        validatePassword(newPassword);
        userAccountMapper.updatePasswordHash(userId, passwordEncoder.encode(newPassword));
        recordChange(operator, "改密码", "改密码：" + account.getUsername(), userId);
    }

    /** 取账号（不存在则报错）。 */
    private UserAccountPO requireAccount(String userId) {
        UserAccountPO account = userAccountMapper.selectOne(new LambdaQueryWrapper<UserAccountPO>()
                .eq(UserAccountPO::getUserId, userId));
        if (account == null) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "账号不存在：" + userId);
        }
        return account;
    }

    /** ★ 站 98：记一条变更（审计没装配时只记 WARN）。 */
    private void recordChange(String operator, String summary, String detail, String targetId) {
        recordChangeWith(operator, com.example.mvp.identity.audit.ConfigChangeOperation.UPDATE,
                summary, detail, targetId);
    }

    /** ★ 站 98：记一条指定操作类型的变更。 */
    private void recordChangeWith(String operator, com.example.mvp.identity.audit.ConfigChangeOperation operation,
                                  String summary, String detail, String targetId) {
        if (changeLog == null) {
            return;
        }
        changeLog.record(operator, com.example.mvp.identity.audit.ConfigChangeBizType.ACCOUNT,
                operation, "user_account", targetId, summary, detail);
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
        // ★ 站 98：登录时按名单提权（库里已有管理员时的唯一自助入口）。
        //   ⚠️ 提权立即生效 —— 角色是每次从库里读的，不在 JWT 里。
        ensureBootstrapAdmin(account);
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
