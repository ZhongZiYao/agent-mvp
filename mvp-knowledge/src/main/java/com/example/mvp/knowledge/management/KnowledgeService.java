package com.example.mvp.knowledge.management;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.knowledge.mapper.KnowledgeMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.example.mvp.knowledge.retrieval.BigramMatcher;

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
     * ★ 站 21：2-gram 近似匹配的门槛已从「命中个数」改成 <b>IDF 加权得分</b>
     *   （通用词「申请」一个 gram 能命中 9 条政策 ⇒ 不能只数个数），
     *   门槛值与实现都在 {@link BigramMatcher}（生产与评测共用的单一真相）。
     */

    private final KnowledgeQuery query;

    @Autowired
    public KnowledgeService(KnowledgeMapper mapper) {
        this(new KnowledgeQuery() {
            @Override
            public List<KnowledgePO> search(String keyword, String category, int limit) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "知识库服务不可用（数据库未配置）");
                }
                // ★ 站 100：停用的块【不进召回】（向量路同理：停用的块不写进向量表）
                LambdaQueryWrapper<KnowledgePO> wrapper = new LambdaQueryWrapper<KnowledgePO>()
                        .eq(KnowledgePO::getEnabled, 1)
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
                // ★ 站 100：停用的块不算「可用知识」（与检索路同口径）
                return mapper.selectList(new LambdaQueryWrapper<KnowledgePO>()
                        .eq(KnowledgePO::getEnabled, 1)
                        .orderByAsc(KnowledgePO::getId));
            }
        });
    }

    /** 单测用：直接给一个查询实现。 */
    public KnowledgeService(KnowledgeQuery query) {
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
     * ★ 站 19/21：<b>降级补召</b> —— 委托给 {@link BigramMatcher}。
     *
     * <p><b>为什么单独抽出去</b>：生产（这里）与评测程序（{@code verify/RagEvalRealCheck}）
     * <b>调同一份代码</b> ⇒ 评测量到的就是生产跑的那份逻辑，
     * 不会出现「评测里门槛是 2、生产里是 3，两边还各自以为一致」。</p>
     *
     * <p>【站 19 踩到的坑】整句问法在 {@code LIKE '%关键词%'} 下永远匹配不上
     * （中文没有空格，政策正文里不会出现「退款的钱多久能到账」这一整句）
     * ⇒ 降级过去就会「政策明明在，却说未检索到」。</p>
     *
     * <p>【站 21 踩到的坑】单纯数「命中几个 2-gram」也不够：
     * 通用词「申请」一个 gram 就能命中 9 条政策 ⇒ 会把一堆不相干的政策当政策答出去。
     * ⇒ 现在按 <b>IDF 加权</b>（BM25 的核心思想）：通用词权重低、专有词权重高。</p>
     */
    /**
     * ★ 站 25：<b>这条旧降级路必须与 RAG 的关键词路用同一套阈值</b>。
     *
     * <p>否则会出现「工具走 {@code PolicySearch}（≥2 gram）、而直接调
     * {@code KnowledgeService#search}（1 gram）」的分裂 ——
     * 同一条问句在两条路上拒答行为不一样。<b>两处共用同一份代码是站 21 的纪律</b>，
     * 阈值也要共用。</p>
     */
    private List<KnowledgePO> approximateByBigrams(String question, String category, int limit) {
        List<KnowledgePO> all = this.query.list();
        if (all.isEmpty()) {
            return List.of();
        }
        double minScore = ragProperties == null
                ? BigramMatcher.MIN_SCORE : ragProperties.resolvedKeywordMinScore();
        int minGrams = ragProperties == null
                ? BigramMatcher.MIN_GRAMS : ragProperties.resolvedKeywordMinGrams();
        return BigramMatcher.match(question, all, category, limit, minScore, minGrams);
    }

    /** RAG 参数（可选注入：没有 RAG 装配时退回 BigramMatcher 的默认值）。 */
    private com.example.mvp.core.config.RagProperties ragProperties;

    /** ★ 站 25：把 RAG 的阈值同步给旧降级路（可选依赖，缺失也不影响启动）。 */
    @Autowired(required = false)
    public void setRagProperties(com.example.mvp.core.config.RagProperties ragProperties) {
        this.ragProperties = ragProperties;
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
