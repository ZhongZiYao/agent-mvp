package com.example.mvp.agent.intent;

import com.example.mvp.agent.entity.IntentRuleDO;
import com.example.mvp.agent.mapper.IntentRuleMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * ★ 站 106：<b>意图规则</b>的维护规则。
 */
class IntentRuleServiceTest {

    private IntentRuleMapper mapper;
    private IntentRuleService service;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(IntentRuleMapper.class);
        service = new IntentRuleService(mapper);
    }

    @Test
    @DisplayName("★ 站106-01：★ 保存要落到 upsert（新增与更新是同一条路径）")
    void saveUsesUpsert() {
        service.save(" refund ", "退款,退货", "refund", true, "u-1");

        ArgumentCaptor<IntentRuleDO> row = ArgumentCaptor.forClass(IntentRuleDO.class);
        Mockito.verify(mapper).upsert(row.capture());
        assertEquals("refund", row.getValue().getIntent(), "意图名要归一化（去空白）");
        assertEquals(1, row.getValue().getEnabled());
    }

    @Test
    @DisplayName("★ 站106-02：意图名不能为空")
    void blankIntentRejected() {
        assertThrows(RuntimeException.class, () -> service.save("  ", "k", "c", true, "u-1"));
        Mockito.verify(mapper, Mockito.never()).upsert(Mockito.any(IntentRuleDO.class));
    }

    @Test
    @DisplayName("★ 站106-03：★ 列表要给「启用状态」与「谁改的」")
    void listCarriesStatusAndEditor() {
        IntentRuleDO row = new IntentRuleDO();
        row.setIntent("refund");
        row.setKeywords("退款");
        row.setEnabled(0);
        row.setUpdatedBy("u-1");
        Mockito.when(mapper.listAll()).thenReturn(List.of(row));

        var rows = service.list();

        assertEquals(1, rows.size());
        assertEquals(0, rows.get(0).get("enabled"));
        assertEquals("u-1", rows.get(0).get("updatedBy"));
    }
}
