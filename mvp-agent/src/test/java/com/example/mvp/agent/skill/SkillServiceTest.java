package com.example.mvp.agent.skill;

import com.example.mvp.agent.entity.SkillDO;
import com.example.mvp.agent.mapper.SkillMapper;
import com.example.mvp.core.exception.ClientException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 114（批次 C）：<b>技能（Skill）</b>的校验与读取。
 *
 * <p>★ 钉的是三件最容易错的事：① <b>适用场景必填</b>（模型靠它判断要不要加载手册）；
 * ② <b>标识格式</b>与「创建后不可改」；③ <b>勾了不存在的工具要当场报错</b>
 * （等到运行时才发现，运营会以为配置生效了）。</p>
 */
class SkillServiceTest {

    private SkillMapper mapper;
    private SkillService service;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(SkillMapper.class);
        service = new SkillService(mapper);
    }

    @Test
    @DisplayName("★ 站114-01：★ 适用场景为空 ⇒ 拒绝（★ 模型靠它判断要不要展开正文）")
    void descriptionIsRequired() {
        assertThrows(ClientException.class, () -> service.validate(
                "leave_apply", "请假办理", "   ", "正文", List.of(), Set.of()));
    }

    @Test
    @DisplayName("★ 站114-02：★ 正文为空 ⇒ 拒绝")
    void contentIsRequired() {
        assertThrows(ClientException.class, () -> service.validate(
                "leave_apply", "请假办理", "员工要请假时用", "", List.of(), Set.of()));
    }

    @Test
    @DisplayName("★ 站114-03：★ 标识格式不对 ⇒ 拒绝（小写字母开头 + 字母数字下划线）")
    void codeFormatIsChecked() {
        assertThrows(ClientException.class, () -> service.validate(
                "LeaveApply", "请假办理", "场景", "正文", List.of(), Set.of()));
    }

    @Test
    @DisplayName("★ 站114-04：★ 勾了不存在的工具 ⇒ 拒绝（★ 当场报错，不留到运行时）")
    void unknownToolIsRejected() {
        assertThrows(ClientException.class, () -> service.validate(
                "leave_apply", "请假办理", "场景", "正文", List.of("not_a_tool"), Set.of("submit_leave")));
    }

    @Test
    @DisplayName("★ 站114-05：校验通过 ⇒ 不抛异常")
    void validSkillPasses() {
        service.validate("leave_apply", "请假办理", "员工要提交请假申请时用",
                "## 什么时候用\n……", List.of("submit_leave"), Set.of("submit_leave"));
    }

    @Test
    @DisplayName("★ 站114-06：★ 读不到库 ⇒ 启用列表为空（★ 没有技能就什么都不遮蔽）")
    void readFailureYieldsNoSkills() {
        Mockito.when(mapper.listEnabled()).thenThrow(new RuntimeException("db down"));
        assertTrue(service.listEnabled().isEmpty());
    }

    @Test
    @DisplayName("★ 站114-07：启用列表按排序返回")
    void enabledSkillsAreOrdered() {
        SkillDO a = new SkillDO();
        a.setSkillCode("a_skill");
        a.setEnabled(1);
        SkillDO b = new SkillDO();
        b.setSkillCode("b_skill");
        b.setEnabled(1);
        Mockito.when(mapper.listEnabled()).thenReturn(List.of(a, b));
        assertEquals(List.of("a_skill", "b_skill"),
                service.listEnabled().stream().map(SkillDO::getSkillCode).toList());
    }

    @Test
    @DisplayName("★ 站114-08：技能组名固定为 skill_<code>（★ 工具组名不能和业务组撞）")
    void groupNameIsDerivedFromCode() {
        assertEquals("skill_leave_apply", SkillService.groupNameOf("leave_apply"));
    }
}
