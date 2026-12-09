package com.example.mvp.knowledge.service;

import com.example.mvp.dao.entity.KnowledgePO;
import com.example.mvp.dao.mapper.KnowledgeMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * ★ 站 28：<b>规则行的替换写入</b>（单独一个 Bean —— 为了让事务代理生效）。
 *
 * <h3>为什么单独拆一个 Bean</h3>
 * <p>{@code @Transactional} 靠 <b>Spring 代理</b>生效 ⇒ <b>同类内部调用不走代理</b>，
 * 注解会静默失效 ⇒ 「删旧 + 写新」就不在同一事务里
 * ⇒ 中途失败会留下<b>半套规则</b>（旧的删了、新的没写全）。</p>
 *
 * <p>★ 先删后写（不是 upsert）：规则行带序号（{@code <docId>-r0/-r1…}）⇒
 * 文档改短了之后，旧的 {@code -r3/-r4} 必须被删掉，
 * 否则会留下「文档里已经不存在的规则」照样被召回。</p>
 */
@Service
public class KnowledgeRuleWriter {

    private final KnowledgeMapper knowledgeMapper;

    public KnowledgeRuleWriter(KnowledgeMapper knowledgeMapper) {
        this.knowledgeMapper = knowledgeMapper;
    }

    /**
     * 用新规则替换某个文档的旧规则（<b>同一事务</b>）。
     *
     * @param docId 文档 id
     * @param rules 新规则行
     */
    @Transactional
    public void replace(String docId, List<KnowledgePO> rules) {
        knowledgeMapper.delete(new LambdaQueryWrapper<KnowledgePO>()
                .likeRight(KnowledgePO::getDocId, docId + "-"));
        for (KnowledgePO rule : rules) {
            knowledgeMapper.insert(rule);
        }
    }

    /** 删掉某个文档的全部规则行。 */
    @Transactional
    public void delete(String docId) {
        knowledgeMapper.delete(new LambdaQueryWrapper<KnowledgePO>()
                .likeRight(KnowledgePO::getDocId, docId + "-"));
    }
}
