package com.example.mvp.knowledge.vo;

/**
 * ★ 站 35：<b>删除文档的结果</b> —— DB 侧与对象存储是<b>两笔账</b>，要分开报。
 *
 * <h3>为什么需要它</h3>
 * <p>删除一个文档要动两处：<b>DB</b>（文档行 / 块行 / 向量分块）与<b>对象存储</b>（原文件）。
 * 前者在事务里，要么全删要么全不删；后者<b>不在事务里</b>（对象存储没有事务），
 * 而且删在事务提交<b>之后</b>（★ 站 35：放在事务里会出现「文件删了但事务回滚 ⇒ 死文档」）。
 *
 * <p>⇒ 于是存在一种真实可能：<b>DB 删干净了，原文件没删掉</b>
 * （MinIO 抽风 / 进程被杀）。这时管理台如果还显示「已移除」，
 * 管理员就以为清干净了 ⇒ 对象存储只增不减。
 *
 * <p>⇒ 这个 VO 把那件事<b>如实带回前端</b>：{@code objectCleaned=false} + {@code warning}。
 * <b>不需要额外的清理按钮</b>（用户已定）—— 管理员看到告警，知道要找运维清哪个对象即可。</p>
 */
public class KnowledgeDeleteOutcome {

    private final String docId;

    /** 原文件是否已清理（false = 对象还在桶里，需要运维手工清）。 */
    private boolean objectCleaned = true;

    /** 没清理干净时的说明（可含对象 URL）。 */
    private String warning;

    public KnowledgeDeleteOutcome(String docId) {
        this.docId = docId;
    }

    public String getDocId() {
        return docId;
    }

    public boolean isObjectCleaned() {
        return objectCleaned;
    }

    public String getWarning() {
        return warning;
    }

    /**
     * 标记「原文件没删掉」。
     *
     * <p>★ 只由删除流程调用（事务提交后的回调）⇒ 同一个对象引用会被补写，
     * 而调用方拿到返回值时提交已经完成 ⇒ 拿到的就是补写后的状态。</p>
     */
    public void markObjectFailed(String warning) {
        this.objectCleaned = false;
        this.warning = warning;
    }
}
