package com.example.mvp.identity.audit;

/**
 * ★ 站 97：<b>变更对象类别</b>（对齐参考实现的 {@code BizChangeBizType}）。
 *
 * <p>★ 为什么用枚举而不是自由文本：看板要按类别聚合（「知识改了 N 次 / 提示词改了 M 次」），
 * 自由文本会让聚合口径随写的人漂移。</p>
 */
public enum ConfigChangeBizType {

    /** 知识库（文档 / 块 / 索引）。 */
    KNOWLEDGE("知识库"),
    /** 提示词与意图片段。 */
    PROMPT("提示词"),
    /** 工具面（分组、开关）。 */
    TOOL("工具面"),
    /** 模型配置与路由。 */
    MODEL("模型"),
    /** 系统设置（超时、阈值等）。 */
    SETTING("系统设置"),
    /** ★ 站 98：账号与角色（★ 提权必须有账可查）。 */
    ACCOUNT("账号与角色"),
    /** ★ 站 100：知识块（人工纠错）。 */
    KNOWLEDGE_CHUNK("知识块"),
    /** ★ 站 106：意图规则。 */
    INTENT_RULE("意图规则");

    private final String label;

    ConfigChangeBizType(String label) {
        this.label = label;
    }

    /** 中文标签（给人看）。 */
    public String label() {
        return label;
    }
}
