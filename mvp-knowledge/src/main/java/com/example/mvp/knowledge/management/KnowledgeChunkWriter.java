package com.example.mvp.knowledge.management;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.knowledge.mapper.KnowledgeMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * ★ 站 30：<b>块行的替换写入</b>（单独一个 Bean —— 为了让事务代理生效）。
 *
 * <h3>为什么单独拆一个 Bean</h3>
 * <p>{@code @Transactional} 靠 <b>Spring 代理</b>生效 ⇒ <b>同类内部调用不走代理</b>，
 * 注解会静默失效 ⇒ 「删旧 + 写新」就不在同一事务里
 * ⇒ 中途失败会留下<b>半套块</b>（旧的删了、新的没写全）。</p>
 *
 * <h3>★ 与站 28 的「规则行」差别</h3>
 * <p>站 28：块带序号，doc_id 形如 {@code <docId>-r0/-r1…} ⇒ 删除要用前缀匹配。
 * 站 30：<b>一个文档 = 若干块，doc_id 就是文档 id</b>，块之间靠 {@code chunk_index} 区分
 * ⇒ 删除用<b>等值</b>匹配（更准，也更安全：不会误删别的文档的块）。</p>
 *
 * <p>★ 种子语料（51 条手工政策）用的是另一套 doc_id（{@code kb-*}）⇒ 两者互不干扰。</p>
 */
/**
 * ★ 站 109 真机验证发现并修复的【重构前就存在】的配置地雷：
 * 它的条件原先是 {@code mvp.knowledge.enabled}，而依赖它的
 * {@code KnowledgeGapService} 的条件是 {@code mvp.datasource.enabled}
 * ⇒ 「开了数据库、没开知识管理面」时后者在、前者不在 ⇒ <b>启动直接炸</b>：
 * “required a bean of type 'KnowledgeChunkWriter' that could not be found”。
 * <p>⇒ 改成跟着数据库走：它本身只是 {@code cs_knowledge} 的写入器，
 * 而这张表由 Flyway 建、与「知识管理面开关」无关。
 * ⇒ 这个改动只<b>多出一个 bean</b>，不改变任何已经在工作的配置的行为。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class KnowledgeChunkWriter {

    private final KnowledgeMapper knowledgeMapper;

    public KnowledgeChunkWriter(KnowledgeMapper knowledgeMapper) {
        this.knowledgeMapper = knowledgeMapper;
    }

    /**
     * 用新块替换某个文档的旧块（<b>同一事务</b>）。
     *
     * @param docId 文档 id
     * @param blocks 新块行（chunk_index 从 0 起）
     */
    @Transactional
    public void replace(String docId, List<KnowledgePO> blocks) {
        knowledgeMapper.delete(new LambdaQueryWrapper<KnowledgePO>()
                .eq(KnowledgePO::getDocId, docId));
        int index = 0;
        for (KnowledgePO block : blocks) {
            if (block.getChunkIndex() == null) {
                block.setChunkIndex(index);
            }
            index++;
            knowledgeMapper.insert(block);
        }
    }

    /** 删掉某个文档的全部块行。 */
    @Transactional
    public void delete(String docId) {
        knowledgeMapper.delete(new LambdaQueryWrapper<KnowledgePO>()
                .eq(KnowledgePO::getDocId, docId));
    }
}
