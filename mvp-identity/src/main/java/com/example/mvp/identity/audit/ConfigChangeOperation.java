package com.example.mvp.identity.audit;

/**
 * ★ 站 97：<b>操作类型</b>（对齐参考实现的 {@code BizChangeOperationType}）。
 *
 * <p>★ 为什么把 {@code REINDEX} 单列：重建索引<b>不改原文</b>，只改派生索引
 * ⇒ 它与「上传 / 删除」在归因上不是一回事（原文没变，但检索结果变了）⇒ 必须能分开看。</p>
 */
public enum ConfigChangeOperation {

    /** 新增。 */
    CREATE("新增"),
    /** 修改。 */
    UPDATE("修改"),
    /** 删除。 */
    DELETE("删除"),
    /** 重建派生索引（原文未变）。 */
    REINDEX("重建索引"),
    /** 发布。 */
    PUBLISH("发布"),
    /** 启用。 */
    ENABLE("启用"),
    /** 停用。 */
    DISABLE("停用");

    private final String label;

    ConfigChangeOperation(String label) {
        this.label = label;
    }

    /** 中文标签（给人看）。 */
    public String label() {
        return label;
    }
}
