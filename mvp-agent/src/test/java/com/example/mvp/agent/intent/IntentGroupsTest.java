package com.example.mvp.agent.intent;

import com.example.mvp.agent.tool.ToolGroups;
import com.example.mvp.agent.tool.ToolScopeGroups;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 71：意图 → 工具组 映射。
 */
class IntentGroupsTest {

    @Test
    @DisplayName("站71-01：每个业务意图都映射到非空工具组，且基础组恒在最前")
    void everyBusinessIntentMapsToGroups() {
        for (String intent : IntentGroups.ALL) {
            List<String> scope = IntentGroups.scopeOf(intent);
            if (IntentGroups.OTHER.equals(intent)) {
                assertTrue(scope.isEmpty(),
                        "★ other 必须为空 —— 调用方靠空列表回落关键词规则：" + intent);
                continue;
            }
            assertFalse(scope.isEmpty(), "意图必须有工具组：" + intent);
            assertEquals(ToolGroups.BASE, scope.get(0),
                    "★ 基础组必须恒在最前（否则模型看不见知识检索与转人工）：" + scope);
        }
    }

    @Test
    @DisplayName("站71-02：★ 映射出的组必须真实存在（映射到一个不存在的组 ⇒ 工具面被收窄成空）")
    void mappedGroupsMustExist() {
        for (String intent : IntentGroups.ALL) {
            for (String group : IntentGroups.scopeOf(intent)) {
                assertTrue(ToolScopeGroups.ALL.contains(group),
                        "★ 映射到了不存在的工具组：" + intent + " → " + group);
            }
        }
    }

    @Test
    @DisplayName("站71-03：意图值大小写与空白容错（模型回 \"REFUND\" 也要认）")
    void intentValueIsNormalized() {
        assertEquals(IntentGroups.scopeOf(IntentGroups.REFUND), IntentGroups.scopeOf("REFUND"));
        assertEquals(IntentGroups.scopeOf(IntentGroups.REFUND), IntentGroups.scopeOf("  refund "));
        assertTrue(IntentGroups.isKnown("Order"));
        assertFalse(IntentGroups.isKnown("unknown-xyz"));
        assertFalse(IntentGroups.isKnown(null));
    }

    @Test
    @DisplayName("站71-04：未知意图 ⇒ 空列表（回落规则），不是「猜一个组」")
    void unknownIntentYieldsEmptyScope() {
        assertTrue(IntentGroups.scopeOf("unknown-xyz").isEmpty());
        assertTrue(IntentGroups.scopeOf(null).isEmpty());
        assertTrue(IntentGroups.scopeOf(IntentGroups.OTHER).isEmpty());
    }

    @Test
    @DisplayName("★ 站71-18：工具组不得重复（consult 映射到基础组时不能再插一个 base）")
    void scopeHasNoDuplicates() {
        for (String intent : IntentGroups.ALL) {
            List<String> scope = IntentGroups.scopeOf(intent);
            assertEquals(scope.size(), new java.util.LinkedHashSet<>(scope).size(),
                    "★ 组列表有重复（真机日志里出现过 [base, base]）：" + intent + " → " + scope);
        }
    }

    @Test
    @DisplayName("站71-05：★ 每个意图都恰好命中一个业务组（多组会让工具面失控变大）")
    void eachIntentHitsExactlyOneBusinessGroup() {
        for (String intent : IntentGroups.ALL) {
            if (IntentGroups.OTHER.equals(intent)) {
                continue;
            }
            List<String> business = IntentGroups.businessGroupsOf(intent);
            assertEquals(1, business.size(),
                    "★ 一个意图只应对应一个业务组（基础组另算）：" + intent + " → " + business);
        }
    }
}
