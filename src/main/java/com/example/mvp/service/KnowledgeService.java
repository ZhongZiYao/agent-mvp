package com.example.mvp.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.common.ErrorCode;
import com.example.mvp.dao.entity.KnowledgePO;
import com.example.mvp.dao.mapper.KnowledgeMapper;
import com.example.mvp.exception.ClientException;
import com.example.mvp.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ★ 站 14：知识库（政策）查询服务 —— 工具 {@code search_policy} 的业务实现。
 *
 * <p><b>走关键词/分类匹配，不是向量检索</b>：站 14 拍板的口径是
 * 「退款政策这类规则问题先用知识库表直查」（结果确定、可解释、零外部依赖）；
 * RAG 路线另议。</p>
 *
 * <p><b>为什么这张表不需要用户范围</b>：售后政策对所有用户一致、也没有 user_id 列，
 * 它在 {@code UserScopeLineHandler} 的白名单里。</p>
 *
 * <p><b>⚠️ LIMIT 的写法</b>：用 {@code .last("LIMIT " + n)}，而 {@code n} 在本类里
 * <b>先被夹到 1~5 的 int</b> 再拼接 —— 拼进去的是数字不是用户输入，不存在注入面。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class KnowledgeService {

    /** 查询端口 —— 生产走 MyBatis-Plus，单测给假实现。 */
    interface KnowledgeQuery {

        /**
         * 按关键词（标题或正文）+ 可选分类查政策片段。
         *
         * @param keyword  关键词；为空表示不过滤
         * @param category 分类；为空表示不限
         * @param limit    最多返回几条（1~5）
         */
        List<KnowledgePO> search(String keyword, String category, int limit);

        /**
         * ★ 站 19：列出全部政策片段 —— <b>向量入库时要用</b>（把整份语料灌进索引）。
         *
         * <p>做成 default 方法：站 11 那些 lambda 构造的测试实现不用跟着改
         * （与 {@code OrderService.OrderQuery#list} 同一个套路）。</p>
         */
        default List<KnowledgePO> list() {
            return List.of();
        }
    }

    /**
     * ★ 站 21：2-gram 近似匹配的<b>最低命中数</b>。
     *
     * <p>为什么是 2 而不是 1：【实测】问「我想申请信用卡额度提升」时，
     * 通用词「申请」这一个 2-gram 就命中了 9 条政策 ⇒ 门槛是 1 时
     * 降级路会把一堆不相干的政策当成答案交出去。</p>
     */
    private static final int MIN_BIGRAM_HITS = 2;

    private final KnowledgeQuery query;

    @Autowired
    public KnowledgeService(KnowledgeMapper mapper) {
        this(new KnowledgeQuery() {
            @Override
            public List<KnowledgePO> search(String keyword, String category, int limit) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "知识库服务不可用（数据库未配置）");
                }
                LambdaQueryWrapper<KnowledgePO> wrapper = new LambdaQueryWrapper<KnowledgePO>()
                        .orderByAsc(KnowledgePO::getId)
                        .last("LIMIT " + limit);
                if (keyword != null && !keyword.isBlank()) {
                    wrapper.and(w -> w.like(KnowledgePO::getTitle, keyword)
                            .or().like(KnowledgePO::getContent, keyword));
                }
                if (category != null && !category.isBlank()) {
                    wrapper.eq(KnowledgePO::getCategory, category);
                }
                return mapper.selectList(wrapper);
            }

            @Override
            public List<KnowledgePO> list() {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "知识库服务不可用（数据库未配置）");
                }
                return mapper.selectList(new LambdaQueryWrapper<KnowledgePO>()
                        .orderByAsc(KnowledgePO::getId));
            }
        });
    }

    /** 单测用：直接给一个查询实现。 */
    KnowledgeService(KnowledgeQuery query) {
        this.query = query;
    }

    /**
     * 查政策片段。
     *
     * @param keyword  关键词（可为空：为空时按分类列全部）
     * @param category 分类（可为空）
     * @param limit    最多几条（<b>会被夹到 1~5</b>）
     * @return 政策片段；<b>查不到时返回空列表</b>（由工具决定怎么跟用户说）
     * @throws ClientException 关键词与分类同时为空 —— 那不叫检索，叫「把库倒出来」
     */
    public List<KnowledgePO> searchPolicy(String keyword, String category, int limit) {
        String k = keyword == null ? null : keyword.trim();
        String c = category == null ? null : category.trim();
        if ((k == null || k.isEmpty()) && (c == null || c.isEmpty())) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "关键词与分类不能同时为空，请至少给一个（例如 关键词=退款 或 分类=退货）");
        }
        int safeLimit = Math.max(1, Math.min(limit, 5));
        List<KnowledgePO> hits = query.search(k, c, safeLimit);
        if (!hits.isEmpty()) {
            return hits;
        }
        // ★ 站 19：降级补召 —— 整句问法匹配不上时，用「2-gram 重合度」近似匹配。
        //
        //   【实测的短板】站 19 把工具参数改成了「用户的原问题或完整短语」，
        //   而关键词路的实现是 LIKE '%关键词%' ⇒ 中文整句（"退款的钱多久能到账"）
        //   **永远匹配不上**（中文没有空格，政策正文里不会出现这一整句）。
        //   ⇒ 向量服务不可用时降级到关键词路，就会「政策明明在，却说未检索到」。
        //
        //   修法：在语料侧打分而不是在问句侧抽词 ——
        //   把问句切成 2-gram，看每条政策命中了几个，取命中最多的那几条。
        //   这是关键词路的**近似匹配**，不是语义检索（语义那一路是向量）。
        if (k == null || k.isEmpty()) {
            return List.of();
        }
        return approximateByBigrams(k, c, safeLimit);
    }

    /**
     * ★ 站 19：<b>2-gram 重合度的近似匹配</b>（关键词路的降级补召）。
     *
     * <p>打分：问句的每个不重复 2-gram 在「标题 + 正文」里出现了几个 ⇒ 命中数。
     * 取命中数最高的那几条（并列都保留），再按分类过滤。</p>
     *
     * @param question 用户问句
     * @param category 分类（可空；非空则只在该分类里找）
     * @param limit    最多几条
     */
    private List<KnowledgePO> approximateByBigrams(String question, String category, int limit) {
        List<KnowledgePO> all = this.query.list();
        if (all.isEmpty()) {
            return List.of();
        }
        Set<String> grams = bigrams(question);
        if (grams.isEmpty()) {
            return List.of();
        }
        int best = 0;
        Map<KnowledgePO, Integer> scores = new LinkedHashMap<>();
        for (KnowledgePO po : all) {
            if (category != null && !category.isEmpty() && !category.equals(po.getCategory())) {
                continue;
            }
            String haystack = (po.getTitle() == null ? "" : po.getTitle())
                    + (po.getContent() == null ? "" : po.getContent());
            int hits = 0;
            for (String gram : grams) {
                if (haystack.contains(gram)) {
                    hits++;
                }
            }
            // ★ 站 21：命中数必须 ≥ MIN_BIGRAM_HITS。
            //   【实测踩到的坑】问「我想申请信用卡额度提升」（库里没有这条）时，
            //   通用词「申请」这个 2-gram 命中了 9 条政策 ⇒ 降级路会硬凑一堆不相干的政策，
            //   工具就会拿它们当政策答出去 ⇒ 「未检索到」那条路在降级时是破的。
            //   ⇒ 单个 2-gram 的命中太弱（通用词到处都是），至少要 2 个。
            if (hits >= MIN_BIGRAM_HITS) {
                scores.put(po, hits);
                best = Math.max(best, hits);
            }
        }
        if (best == 0) {
            return List.of();
        }
        List<KnowledgePO> result = new ArrayList<>();
        for (Map.Entry<KnowledgePO, Integer> entry : scores.entrySet()) {
            if (entry.getValue() == best) {
                result.add(entry.getKey());
                if (result.size() >= limit) {
                    break;
                }
            }
        }
        return result;
    }

    /** 问句的不重复 2-gram（中文没有词边界 ⇒ 用字面对bigram）。 */
    private static Set<String> bigrams(String text) {
        String normalized = text.replaceAll("[\\s，。？！、,.?!]", "");
        Set<String> grams = new LinkedHashSet<>();
        for (int i = 0; i + 2 <= normalized.length(); i++) {
            grams.add(normalized.substring(i, i + 2));
        }
        return grams;
    }

    /**
     * ★ 站 19：<b>列出全部政策片段</b> —— 向量入库时用（把整份语料灌进索引）。
     *
     * @return 全部片段（按 id 升序）
     */
    public List<KnowledgePO> listAll() {
        return query.list();
    }
}
