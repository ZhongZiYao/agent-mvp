package com.example.mvp.agent.middleware;

import com.example.mvp.agent.entity.SkillDO;
import com.example.mvp.agent.skill.SkillService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 114（批次 C）：<b>技能工具的遮蔽（G − L）</b>。
 *
 * <p>★ 钉的是「加载手册前工具不可见、加载后解锁」这条语义 ——
 * 它是「技能」这个功能有没有用的全部判据。</p>
 */
class SkillMaskingTest {

    private static SkillDO skill(String code, String toolsJson) {
        SkillDO skill = new SkillDO();
        skill.setSkillCode(code);
        skill.setName(code);
        skill.setDescription("场景");
        skill.setToolIds(toolsJson);
        skill.setEnabled(1);
        return skill;
    }

    @Test
    @DisplayName("★ 站114-09：★ 没加载手册 ⇒ 技能勾的工具全部被遮蔽")
    void toolsAreMaskedBeforeLoading() {
        SkillService skills = Mockito.mock(SkillService.class);
        SkillDO skill = skill("refund_flow", "[\"query_refund_status\"]");
        Mockito.when(skills.toolIdsOf(skill)).thenReturn(List.of("query_refund_status"));

        Set<String> masked = SkillMaskingMiddleware.maskedTools(List.of(skill), Set.of(), skills);
        assertTrue(masked.contains("query_refund_status"), "★ 加载前必须遮蔽");
    }

    @Test
    @DisplayName("★ 站114-10：★ 加载了手册 ⇒ 它的工具解锁（不再遮蔽）")
    void toolsUnlockAfterLoading() {
        SkillService skills = Mockito.mock(SkillService.class);
        SkillDO skill = skill("refund_flow", "[\"query_refund_status\"]");
        Mockito.when(skills.toolIdsOf(skill)).thenReturn(List.of("query_refund_status"));

        Set<String> masked = SkillMaskingMiddleware.maskedTools(
                List.of(skill), Set.of("refund_flow"), skills);
        assertFalse(masked.contains("query_refund_status"), "★ 加载后必须解锁");
    }

    @Test
    @DisplayName("★ 站114-11：★ 只解锁【加载过的那本】手册的工具，别的手册仍然遮蔽")
    void onlyLoadedSkillUnlocks() {
        SkillService skills = Mockito.mock(SkillService.class);
        SkillDO refund = skill("refund_flow", "[\"query_refund_status\"]");
        SkillDO leave = skill("leave_apply", "[\"submit_leave\"]");
        Mockito.when(skills.toolIdsOf(refund)).thenReturn(List.of("query_refund_status"));
        Mockito.when(skills.toolIdsOf(leave)).thenReturn(List.of("submit_leave"));

        Set<String> masked = SkillMaskingMiddleware.maskedTools(
                List.of(refund, leave), Set.of("refund_flow"), skills);
        assertFalse(masked.contains("query_refund_status"));
        assertTrue(masked.contains("submit_leave"), "★ 没加载的手册的工具仍然要遮蔽");
    }
}
