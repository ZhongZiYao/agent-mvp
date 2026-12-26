package com.example.mvp.identity.security;

import com.example.mvp.identity.audit.ConfigChangeBizType;
import com.example.mvp.identity.audit.ConfigChangeLogService;
import com.example.mvp.identity.audit.ConfigChangeOperation;
import com.example.mvp.identity.config.AdminBootstrapProperties;
import com.example.mvp.identity.entity.UserAccountPO;
import com.example.mvp.identity.entity.UserAdminVO;
import com.example.mvp.identity.mapper.UserAccountMapper;
import com.example.mvp.core.exception.ClientException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 98：<b>账号与角色</b>的规则。
 *
 * <h3>★ 钉的是「谁能进管理端」这条链上的四个判断</h3>
 * <ol>
 *   <li><b>自举</b>：库里一个管理员都没有 ⇒ 首个注册的账号自动是管理员
 *       （并发下靠一条 SQL 保证只有一个）；</li>
 *   <li><b>名单提权</b>：配置名单里的登录名 ⇒ 登录时自动被提为管理员
 *       （这是「库里已经有管理员」时唯一不依赖改库的口子）；</li>
 *   <li><b>不许把最后一个管理员降级 / 删掉</b>
 *       （否则管理端再也进不去，而且没法从里面救回来）；</li>
 *   <li><b>管理台返回里没有密码哈希</b>（管理台是全量视角的入口）。</li>
 * </ol>
 */
class AdminUserAccountTest {

    private static final String RAW_PASSWORD = "pw123456";

    private UserAccountMapper mapper;
    private UserAccountService service;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(UserAccountMapper.class);
        // ★ demoSeederProvider 传 null：注册时不需要播种演示订单
        service = new UserAccountService(mapper, null);
    }

    /** 造一个账号（密码哈希是真实 BCrypt，登录才验得过）。 */
    private static UserAccountPO account(String username, String role) {
        UserAccountPO po = new UserAccountPO();
        po.setUserId("u-" + username);
        po.setUsername(username);
        po.setPasswordHash(new BCryptPasswordEncoder().encode(RAW_PASSWORD));
        po.setNickname(username);
        po.setSessionEpoch(0L);
        po.setStatus("ACTIVE");
        po.setRole(role);
        return po;
    }

    @Test
    @DisplayName("★ 站98-01：库里没有管理员时，首个注册的账号自举成 ADMIN")
    void firstAccountBootstrapsAsAdmin() {
        Mockito.when(mapper.bootstrapAdmin(Mockito.anyString())).thenReturn(1);

        UserAccountPO created = service.register("alice", RAW_PASSWORD, "Alice");

        assertEquals(UserRole.ADMIN, created.getRole());
        Mockito.verify(mapper).bootstrapAdmin(created.getUserId());
    }

    @Test
    @DisplayName("★ 站98-02：★ 库里已有管理员时，注册的新账号【不会】被自举（否则会出现两个初始管理员）")
    void existingAdminBlocksBootstrap() {
        Mockito.when(mapper.bootstrapAdmin(Mockito.anyString())).thenReturn(0);

        UserAccountPO created = service.register("bob", RAW_PASSWORD, "Bob");

        assertEquals(UserRole.USER, created.getRole());
    }

    @Test
    @DisplayName("★ 站98-03：★ 名单里的登录名登录时自动被提为 ADMIN（库里已有管理员时的唯一口子）")
    void bootstrapListPromotesOnLogin() {
        AdminBootstrapProperties props = new AdminBootstrapProperties();
        props.setBootstrapUsernames("alice, root");
        service.setAdminBootstrap(props);

        UserAccountPO existing = account("alice", UserRole.USER);
        Mockito.when(mapper.selectOne(Mockito.any())).thenReturn(existing);
        Mockito.when(mapper.updateRole(Mockito.anyString(), Mockito.anyString())).thenReturn(1);

        UserAccountPO out = service.authenticate("alice", RAW_PASSWORD);

        assertEquals(UserRole.ADMIN, out.getRole());
        Mockito.verify(mapper).updateRole(existing.getUserId(), UserRole.ADMIN);
    }

    @Test
    @DisplayName("★ 站98-04：★ 提权必须进变更审计（谁被提成了管理员要能查到）")
    void promotionIsAudited() {
        AdminBootstrapProperties props = new AdminBootstrapProperties();
        props.setBootstrapUsernames("alice");
        service.setAdminBootstrap(props);

        ConfigChangeLogService changeLog = Mockito.mock(ConfigChangeLogService.class);
        service.setChangeLog(changeLog);

        Mockito.when(mapper.selectOne(Mockito.any())).thenReturn(account("alice", UserRole.USER));
        Mockito.when(mapper.updateRole(Mockito.anyString(), Mockito.anyString())).thenReturn(1);

        service.authenticate("alice", RAW_PASSWORD);

        ArgumentCaptor<ConfigChangeBizType> bizType = ArgumentCaptor.forClass(ConfigChangeBizType.class);
        ArgumentCaptor<ConfigChangeOperation> operation = ArgumentCaptor.forClass(ConfigChangeOperation.class);
        Mockito.verify(changeLog).record(Mockito.anyString(), bizType.capture(), operation.capture(),
                Mockito.anyString(), Mockito.anyString(), Mockito.anyString(), Mockito.anyString());
        assertEquals(ConfigChangeBizType.ACCOUNT, bizType.getValue());
        assertEquals(ConfigChangeOperation.UPDATE, operation.getValue());
    }

    @Test
    @DisplayName("★ 站98-05：名单为空 ⇒ 谁都不提权（默认不给任何人额外权限）")
    void emptyBootstrapListPromotesNobody() {
        service.setAdminBootstrap(new AdminBootstrapProperties());

        Mockito.when(mapper.selectOne(Mockito.any())).thenReturn(account("carol", UserRole.USER));

        UserAccountPO out = service.authenticate("carol", RAW_PASSWORD);

        assertEquals(UserRole.USER, out.getRole());
        Mockito.verify(mapper, Mockito.never()).updateRole(Mockito.anyString(), Mockito.anyString());
    }

    @Test
    @DisplayName("★ 站98-06：★ 不许把最后一个管理员降级（降掉就再也进不去管理端）")
    void cannotDemoteLastAdmin() {
        Mockito.when(mapper.selectOne(Mockito.any())).thenReturn(account("root", UserRole.ADMIN));
        Mockito.when(mapper.countAdminRole()).thenReturn(1L);

        ClientException error = assertThrows(ClientException.class,
                () -> service.changeRole("u-root", UserRole.USER, "op"));

        assertTrue(error.getMessage().contains("管理员"));
        Mockito.verify(mapper, Mockito.never()).updateRole(Mockito.anyString(), Mockito.anyString());
    }

    @Test
    @DisplayName("★ 站98-07：还有别的管理员时，降级是允许的")
    void canDemoteWhenAnotherAdminRemains() {
        Mockito.when(mapper.selectOne(Mockito.any())).thenReturn(account("root", UserRole.ADMIN));
        Mockito.when(mapper.countAdminRole()).thenReturn(2L);
        Mockito.when(mapper.updateRole(Mockito.anyString(), Mockito.anyString())).thenReturn(1);

        UserAccountPO out = service.changeRole("u-root", UserRole.USER, "op");

        assertEquals(UserRole.USER, out.getRole());
        Mockito.verify(mapper).updateRole("u-root", UserRole.USER);
    }

    @Test
    @DisplayName("★ 站98-08：★ 不许删自己的账号（手滑就没了）")
    void cannotDeleteSelf() {
        Mockito.when(mapper.selectOne(Mockito.any())).thenReturn(account("root", UserRole.ADMIN));
        // ★ 关键：库里【还有别的管理员】⇒「最后一个管理员」那条规则拦不住这次删除
        //   ⇒ 拦住的必须只有「不许删自己」这一条。
        //   ⚠️ 变异测试实测：这里原本没 stub countAdminRole（默认 0 ⇒ 命中「最后一个管理员」规则）
        //   ⇒ 用例照样绿，但把「不许删自己」那条检查删掉它也绿 ⇒ 假绿。
        Mockito.when(mapper.countAdminRole()).thenReturn(2L);

        ClientException error = assertThrows(ClientException.class,
                () -> service.deleteAccount("u-root", "u-root"));

        assertTrue(error.getMessage().contains("自己"), "拒绝原因要写明「不许删自己」");
        Mockito.verify(mapper, Mockito.never()).deleteByUserId(Mockito.anyString());
    }

    @Test
    @DisplayName("★ 站98-12：★ 不许删最后一个管理员（哪怕删的不是你自己）")
    void cannotDeleteLastAdmin() {
        Mockito.when(mapper.selectOne(Mockito.any())).thenReturn(account("root", UserRole.ADMIN));
        Mockito.when(mapper.countAdminRole()).thenReturn(1L);

        ClientException error = assertThrows(ClientException.class,
                () -> service.deleteAccount("u-root", "u-other"));

        assertTrue(error.getMessage().contains("管理员"));
        Mockito.verify(mapper, Mockito.never()).deleteByUserId(Mockito.anyString());
    }

    @Test
    @DisplayName("★ 站98-09：★ 管理台的返回里【没有密码哈希】（管理台是全量视角的入口）")
    void accountPageHasNoPasswordHash() {
        UserAdminVO vo = new UserAdminVO();
        vo.setUserId("u-alice");
        vo.setUsername("alice");
        vo.setRole(UserRole.USER);
        Mockito.when(mapper.pageAdmins(Mockito.anyInt(), Mockito.anyInt(), Mockito.any()))
                .thenReturn(List.of(vo));
        Mockito.when(mapper.countAdmins(Mockito.any())).thenReturn(1L);

        Map<String, Object> page = service.pageAccounts(20, 0, null);

        Set<String> fields = Arrays.stream(UserAdminVO.class.getDeclaredFields())
                .map(Field::getName)
                .collect(Collectors.toSet());
        assertFalse(fields.contains("passwordHash"), "账号视图里不允许有密码哈希字段");
        assertFalse(fields.contains("password"), "账号视图里不允许有密码字段");
        assertFalse(page.keySet().contains("passwordHash"));
        assertFalse(page.keySet().contains("password"));
    }

    @Test
    @DisplayName("★ 站98-10：★ 管理台建号时角色由管理员显式指定，不被自举抢走")
    void adminCreatedAccountKeepsExplicitRole() {
        // ★ 若这里走了 register 的自举路径，bootstrapAdmin 会被调用 ⇒ 新号会被抢成 ADMIN
        Mockito.when(mapper.bootstrapAdmin(Mockito.anyString())).thenReturn(1);

        UserAccountPO created = service.createByAdmin("dave", RAW_PASSWORD, "Dave",
                UserRole.USER, "u-root");

        assertEquals(UserRole.USER, created.getRole());
        Mockito.verify(mapper, Mockito.never()).bootstrapAdmin(Mockito.anyString());
        ArgumentCaptor<UserAccountPO> inserted = ArgumentCaptor.forClass(UserAccountPO.class);
        Mockito.verify(mapper).insert(inserted.capture());
        assertEquals(UserRole.USER, inserted.getValue().getRole());
    }

    @Test
    @DisplayName("★ 站98-11：非法角色被拒绝（不能造出第三种角色）")
    void invalidRoleRejected() {
        assertThrows(ClientException.class,
                () -> service.createByAdmin("erin", RAW_PASSWORD, "Erin", "ROOT", "u-root"));
        Mockito.verify(mapper, Mockito.never()).insert(Mockito.any(UserAccountPO.class));
    }
}
