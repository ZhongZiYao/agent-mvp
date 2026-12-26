package com.example.mvp.agent.tool;

import com.example.mvp.agent.entity.SkillDO;
import com.example.mvp.agent.skill.SkillService;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * ★ 站 114（批次 C）：<b>加载技能手册</b>的工具。
 *
 * <h3>★ 它是「技能」这个功能的入口</h3>
 * <p>模型每轮都看得到<b>技能清单</b>（名称 + 适用场景，在系统提示词里），
 * 但<b>正文不在上下文里</b> ⇒ 要用哪本手册，模型得<b>主动调这个工具</b>。</p>
 *
 * <p>★ 返回值里带一个固定前缀（{@code 已加载技能「code」}）——
 * 遮蔽中间件靠它从<b>上下文消息</b>里认出「哪些手册已经加载过」
 * ⇒ 手册被上下文压缩带走时，工具也跟着重新锁上（手册与工具同进同出）。</p>
 */
public class LoadSkillTool {

    /** 工具名（★ 保留名：别的工具不能占用这个名字）。 */
    public static final String TOOL_NAME = "load_skill";

    /** 返回文本里的标记（★ 遮蔽中间件靠它识别「这本手册已加载」）。 */
    public static final String LOADED_MARKER = "已加载技能「";

    private final SkillService skills;

    public LoadSkillTool(SkillService skills) {
        this.skills = skills;
    }

    /**
     * 加载技能手册。
     *
     * @param skillCode 技能标识（如 {@code refund_flow}）
     */
    @Tool(
            name = TOOL_NAME,
            description = "加载技能手册：按技能标识取回这类任务的处理手册（什么时候用 / 办事步骤 / 注意）。"
                    + "★ 手册只在本次加载时进上下文；手册里勾选的工具加载后才解锁。")
    public String loadSkill(
            @ToolParam(name = "skill_code", description = "技能标识（如 refund_flow）", required = true)
            String skillCode) {
        SkillDO skill = skills.findByCode(skillCode);
        if (skill == null) {
            return "技能不存在：" + skillCode;
        }
        if (skill.getEnabled() == null || skill.getEnabled() != 1) {
            return "技能已停用：" + skillCode;
        }
        return LOADED_MARKER + skill.getSkillCode() + "」。以下是这类任务的处理手册：\n\n"
                + (skill.getContent() == null ? "" : skill.getContent());
    }
}
