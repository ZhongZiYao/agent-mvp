package com.example.mvp.agent.skill;

import com.example.mvp.agent.mapper.ToolGroupConfigMapper;
import com.example.mvp.agent.tool.ToolGroups;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 113（批次 C）：<b>技能（工具组）配置</b>的规则。
 *
 * <p>★ 钉的是两件最容易错的事：① <b>读不到配置时必须降级到代码里的默认</b>
 * （配置是增益，不是依赖）；② <b>停用的组必须从可用集合里消失</b>
 * —— 这条是「技能管理真的生效」的全部意义。</p>
 */
class ToolGroupConfigServiceTest {

    private ToolGroupConfigMapper mapper;
    private ToolGroupConfigService service;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(ToolGroupConfigMapper.class);
        service = new ToolGroupConfigService(mapper);
    }

    private static ToolGroupConfigDO row(String group, int enabled, int defaultActive) {
        ToolGroupConfigDO row = new ToolGroupConfigDO();
        row.setGroupName(group);
        row.setLabel(group);
        row.setEnabled(enabled);
        row.setDefaultActive(defaultActive);
        row.setBoundIntents("[]");
        row.setTools("[]");
        return row;
    }

    @Test
    @DisplayName("★ 站113-01：★ 表里一行都没有 ⇒ 全部组启用、默认激活组按代码常量（行为与加表之前一致）")
    void emptyTableFallsBackToCodeDefaults() {
        Mockito.when(mapper.listAll()).thenReturn(List.of());

        assertEquals(ToolGroups.ALL, service.enabledGroups());
        assertEquals(ToolGroups.DEFAULT_ACTIVE, service.defaultActiveGroups());
        assertTrue(service.isEnabled(ToolGroups.REFUND));
    }

    @Test
    @DisplayName("★ 站113-02：★ 数据库读不到 ⇒ 同样降级（★ 不能因为配置读不到就让技能全灭）")
    void readFailureFallsBackToCodeDefaults() {
        Mockito.when(mapper.listAll()).thenThrow(new RuntimeException("db down"));

        assertEquals(ToolGroups.ALL, service.enabledGroups());
        assertEquals(ToolGroups.DEFAULT_ACTIVE, service.defaultActiveGroups());
    }

    @Test
    @DisplayName("★ 站113-03：★ 停用的组从可用集合里消失")
    void disabledGroupIsRemoved() {
        Mockito.when(mapper.listAll()).thenReturn(List.of(
                row(ToolGroups.BASE, 1, 1),
                row(ToolGroups.ORDER, 1, 1),
                row(ToolGroups.REFUND, 0, 0),
                row(ToolGroups.AFTER_SALE, 1, 0),
                row(ToolGroups.COMPLAINT, 1, 0),
                row(ToolGroups.MEMBER, 1, 0),
                row(ToolGroups.PRODUCT, 1, 0)));

        assertFalse(service.enabledGroups().contains(ToolGroups.REFUND), "★ 停用的组不能留在可用集合里");
        assertFalse(service.isEnabled(ToolGroups.REFUND));
        assertTrue(service.isEnabled(ToolGroups.ORDER));
    }

    @Test
    @DisplayName("★ 站113-04：★ 停用的组即便写着「默认激活」也不激活")
    void disabledGroupIsNeverDefaultActive() {
        Mockito.when(mapper.listAll()).thenReturn(List.of(
                row(ToolGroups.BASE, 1, 1),
                row(ToolGroups.ORDER, 1, 1),
                row(ToolGroups.REFUND, 0, 1),
                row(ToolGroups.AFTER_SALE, 1, 0),
                row(ToolGroups.COMPLAINT, 1, 0),
                row(ToolGroups.MEMBER, 1, 0),
                row(ToolGroups.PRODUCT, 1, 0)));

        assertFalse(service.defaultActiveGroups().contains(ToolGroups.REFUND));
    }

    @Test
    @DisplayName("★ 站113-05：默认激活组来自配置")
    void defaultActiveComesFromConfig() {
        Mockito.when(mapper.listAll()).thenReturn(List.of(
                row(ToolGroups.BASE, 1, 1),
                row(ToolGroups.ORDER, 0, 0),
                row(ToolGroups.REFUND, 1, 0),
                row(ToolGroups.AFTER_SALE, 1, 1),
                row(ToolGroups.COMPLAINT, 1, 0),
                row(ToolGroups.MEMBER, 1, 0),
                row(ToolGroups.PRODUCT, 1, 0)));

        assertEquals(List.of(ToolGroups.BASE, ToolGroups.AFTER_SALE), service.defaultActiveGroups());
    }

    @Test
    @DisplayName("★ 站113-06：保存 ⇒ 走 upsert（表里没有这一组也能补上）")
    void saveUpserts() {
        service.save("refund", "退款", false, false, List.of("refund"), List.of("query_refund_status"), "admin");
        Mockito.verify(mapper).upsertConfig(Mockito.any());
    }
}
