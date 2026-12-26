package com.example.mvp.agent.agent;

import com.example.mvp.agent.entity.AgentDO;
import com.example.mvp.agent.mapper.AgentMapper;
import com.example.mvp.core.exception.ClientException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 112（批次 B）：<b>智能体</b>的规则。
 *
 * <p>★ 钉的是三件最容易出错的事：① 前缀必须唯一（否则两个智能体共用一套槽位）；
 * ② 激活中的智能体不能删（删了 ⇒ 新会话突然没有生效的人设）；
 * ③ 读不到激活项时前缀为空 ⇒ <b>行为与加这张表之前完全一致</b>。</p>
 */
class AgentServiceTest {

    private AgentMapper mapper;
    private AgentService service;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(AgentMapper.class);
        service = new AgentService(mapper);
    }

    private static AgentDO agent(String id, String prefix, int active) {
        AgentDO row = new AgentDO();
        row.setId(id);
        row.setName("智能体-" + id);
        row.setPromptPrefix(prefix);
        row.setActive(active);
        return row;
    }

    @Test
    @DisplayName("★ 站112-01：新建时前缀规范化（★ 非空必须以 '.' 结尾，避免与基础键粘连）")
    void prefixIsNormalizedOnCreate() {
        Mockito.when(mapper.findByPrefix(Mockito.anyString())).thenReturn(null);
        AgentDO created = service.create("退款助手", "退款口径", "refund", "admin");
        assertEquals("refund.", created.getPromptPrefix());
        assertTrue(created.getId().startsWith("ag-"));
    }

    @Test
    @DisplayName("★ 站112-02：前缀被占用 ⇒ 拒绝（★ 否则两个智能体共用一套槽位）")
    void duplicatePrefixRejected() {
        Mockito.when(mapper.findByPrefix("refund.")).thenReturn(agent("ag-1", "refund.", 0));
        assertThrows(ClientException.class, () -> service.create("另一个", null, "refund.", "admin"));
    }

    @Test
    @DisplayName("★ 站112-03：前缀含非法字符 ⇒ 拒绝")
    void illegalPrefixRejected() {
        assertThrows(ClientException.class, () -> service.create("x", null, "退款", "admin"));
    }

    @Test
    @DisplayName("★ 站112-04：名称为空 ⇒ 拒绝")
    void emptyNameRejected() {
        assertThrows(ClientException.class, () -> service.create("  ", null, "", "admin"));
    }

    @Test
    @DisplayName("★ 站112-05：★ 激活中的智能体不能删（★ 删了 ⇒ 新会话没有人设）")
    void activeAgentCannotBeDeleted() {
        Mockito.when(mapper.findById("ag-1")).thenReturn(agent("ag-1", "", 1));
        assertThrows(ClientException.class, () -> service.delete("ag-1"));
    }

    @Test
    @DisplayName("★ 站112-06：非激活的可以删")
    void inactiveAgentCanBeDeleted() {
        Mockito.when(mapper.findById("ag-2")).thenReturn(agent("ag-2", "x.", 0));
        service.delete("ag-2");
        Mockito.verify(mapper).deleteAgent("ag-2");
    }

    @Test
    @DisplayName("★ 站112-07：激活 ⇒ 先把别的置 0，再激活自己（★ 同一时刻至多一个）")
    void activateDeactivatesOthers() {
        Mockito.when(mapper.findById("ag-3")).thenReturn(agent("ag-3", "x.", 0));
        service.activate("ag-3");
        Mockito.verify(mapper).deactivateOthers("ag-3");
        Mockito.verify(mapper).activate("ag-3");
    }

    @Test
    @DisplayName("★ 站112-08：★ 读不到激活项 ⇒ 前缀为空（★ 行为与加这张表之前完全一致）")
    void prefixFallsBackToEmpty() {
        Mockito.when(mapper.findActive()).thenReturn(null);
        assertEquals("", service.activePrefix());
    }

    @Test
    @DisplayName("★ 站112-09：数据库读不到 ⇒ 前缀为空（★ 降级不抛）")
    void prefixFallsBackWhenReadFails() {
        Mockito.when(mapper.findActive()).thenThrow(new RuntimeException("db down"));
        assertEquals("", service.activePrefix());
    }

    @Test
    @DisplayName("★ 站112-10：激活项存在 ⇒ 用它的前缀")
    void prefixComesFromActiveAgent() {
        Mockito.when(mapper.findActive()).thenReturn(agent("ag-4", "refund.", 1));
        assertEquals("refund.", service.activePrefix());
    }

    @Test
    @DisplayName("★ 站112-11：取不到智能体 ⇒ 抛「不存在」（★ 管理端要明确错误，不是空对象）")
    void missingAgentRaises() {
        Mockito.when(mapper.findById("nope")).thenReturn(null);
        assertThrows(ClientException.class, () -> service.require("nope"));
        assertNull(service.find("nope"));
    }
}
