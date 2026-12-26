package com.example.mvp.agent.prompt;

import com.example.mvp.agent.entity.PromptSlotDO;
import com.example.mvp.agent.mapper.PromptSlotMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 104：<b>提示词槽位</b>的取值与降级。
 *
 * <h3>★ 钉的是「读不到就用内置值」这条降级纪律</h3>
 * <p>提示词读不到配置 ⇒ <b>绝不能变成空串</b> ⇒ 空提示词 = 模型开始胡说八道
 * ⇒ 这是这一站最不能出错的一条。</p>
 */
class PromptSlotServiceTest {

    private PromptSlotMapper mapper;
    private PromptSlotService service;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(PromptSlotMapper.class);
        service = new PromptSlotService(mapper);
    }

    @Test
    @DisplayName("★ 站104-01：有覆盖 ⇒ 用覆盖值")
    void overrideWins() {
        PromptSlotDO row = new PromptSlotDO();
        row.setSlotKey(PromptSlotService.SLOT_SYSTEM_CORE);
        row.setContent("你是被改过的提示词");
        Mockito.when(mapper.findByKey(PromptSlotService.SLOT_SYSTEM_CORE)).thenReturn(row);

        assertEquals("你是被改过的提示词",
                service.slot(PromptSlotService.SLOT_SYSTEM_CORE, "内置"));
    }

    @Test
    @DisplayName("★ 站104-02：没有覆盖 ⇒ 用内置值")
    void builtinUsedWhenNoOverride() {
        Mockito.when(mapper.findByKey(PromptSlotService.SLOT_SYSTEM_CORE)).thenReturn(null);

        assertEquals("内置", service.slot(PromptSlotService.SLOT_SYSTEM_CORE, "内置"));
    }

    @Test
    @DisplayName("★ 站104-03：★ 数据库读不到 ⇒ 仍然用内置值（★ 提示词绝不能变空）")
    void builtinUsedWhenReadFails() {
        Mockito.when(mapper.findByKey(Mockito.anyString()))
                .thenThrow(new RuntimeException("db down"));

        assertEquals("内置", service.slot(PromptSlotService.SLOT_SYSTEM_CORE, "内置"));
    }

    @Test
    @DisplayName("★ 站104-04：列表要给出「内置值 / 当前值 / 是否被改过」")
    void listShowsBuiltinCurrentAndOverridden() {
        PromptSlotDO row = new PromptSlotDO();
        row.setSlotKey(PromptSlotService.SLOT_POLICY_OVERRIDE);
        row.setContent("大促期间退款时效 15 天");
        Mockito.when(mapper.listAll()).thenReturn(java.util.List.of(row));

        java.util.List<java.util.Map<String, Object>> rows = service.list();

        java.util.Map<String, Object> override = rows.stream()
                .filter(item -> PromptSlotService.SLOT_POLICY_OVERRIDE.equals(item.get("slotKey")))
                .findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, override.get("overridden"));
        assertEquals("大促期间退款时效 15 天", override.get("content"));
        assertTrue(String.valueOf(override.get("builtin")).isEmpty());
    }

    @Test
    @DisplayName("★ 站104-05：★ 保存空内容 = 恢复默认（删掉覆盖行）")
    void savingEmptyContentResets() {
        service.save(PromptSlotService.SLOT_SYSTEM_CORE, "   ", "u-1");

        Mockito.verify(mapper).deleteById(PromptSlotService.SLOT_SYSTEM_CORE);
        Mockito.verify(mapper, Mockito.never()).upsert(Mockito.any(PromptSlotDO.class));
    }

    @Test
    @DisplayName("★ 站112-12：★ 激活智能体有前缀 ⇒ 读【前缀 + 基础键】那一份")
    void prefixScopesTheSlotKey() {
        com.example.mvp.agent.entity.AgentDO active = new com.example.mvp.agent.entity.AgentDO();
        active.setId("ag-1");
        active.setPromptPrefix("refund.");
        com.example.mvp.agent.mapper.AgentMapper agents =
                Mockito.mock(com.example.mvp.agent.mapper.AgentMapper.class);
        Mockito.when(agents.findActive()).thenReturn(active);
        service.setAgentService(new com.example.mvp.agent.agent.AgentService(agents));

        com.example.mvp.agent.entity.PromptSlotDO row = new com.example.mvp.agent.entity.PromptSlotDO();
        row.setSlotKey("refund.system.core");
        row.setContent("退款口径的人设");
        Mockito.when(mapper.findByKey("refund.system.core")).thenReturn(row);
        Mockito.when(mapper.findByKey("system.core")).thenReturn(null);

        assertEquals("退款口径的人设",
                service.slot(PromptSlotService.SLOT_SYSTEM_CORE, "内置"));
    }

    @Test
    @DisplayName("★ 站112-13：★ 没有激活智能体 ⇒ 读默认那一份（★ 迁移后行为不变）")
    void defaultPrefixUsedWhenNoActiveAgent() {
        assertEquals("", service.activePrefix());
        com.example.mvp.agent.entity.PromptSlotDO row = new com.example.mvp.agent.entity.PromptSlotDO();
        row.setSlotKey(PromptSlotService.SLOT_SYSTEM_CORE);
        row.setContent("默认人设");
        Mockito.when(mapper.findByKey(PromptSlotService.SLOT_SYSTEM_CORE)).thenReturn(row);
        assertEquals("默认人设", service.slot(PromptSlotService.SLOT_SYSTEM_CORE, "内置"));
    }
}
