package com.example.mvp.agent.tool;

import com.example.mvp.dao.entity.KnowledgePO;
import com.example.mvp.exception.AbstractException;
import com.example.mvp.service.KnowledgeService;
import com.example.mvp.service.rag.PolicySearch;
import com.example.mvp.service.rag.RagChunk;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

import java.util.List;

/**
 * ★ 站 19：<b>政策</b>工具 —— <b>向量召回为主、关键词直查为辅</b>。
 *
 * <p><b>为什么这个工具必须存在</b>：模型<b>不可能自己知道</b>本平台的退款到账时间、
 * 退货时限、运费险与换货条件 —— 训练数据里没有，猜就是编造。
 * 站 14 实测过：在没有这个工具时，模型会对着用户说「确认后我再为您查询并<b>办理</b>退款」。</p>
 *
 * <h3>★ 站 19：检索从「关键词直查」升级成「向量召回 + 关键词兜底」</h3>
 * <p>站 14 的直查是 {@code LIKE '%关键词%'} ⇒ 用户问「退款的钱多久能到账」，
 * 整句去做 LIKE 是<b>匹配不上</b>的（模型得自己抽关键词才命中）。</p>
 * <ul>
 *   <li><b>主路：向量召回</b> —— 用户问题的语义直接进 embedding，
 *       召回的是「意思相近」的政策（框架的 PgVectorStore + 本地 bge-m3）；</li>
 *   <li><b>辅路：关键词直查</b> —— 站 14 那条路留着。两种情况它有用：
 *       ① 向量服务不可用（降级）；② 用户问的是<b>精确名词</b>
 *       （如「运费险」这种词，向量会把它稀释掉，LIKE 反而更准）。</li>
 * </ul>
 *
 * <h3>⚠️ {@code category} 只作用于【关键词直查】那一路</h3>
 * <p>向量召回<b>不做分类过滤</b> —— 语义检索自己就能分出主题，
 * 而按 payload 过滤会踩 HNSW 的老坑（带过滤的召回会出现「召回悬崖」，
 * 要解得靠 {@code hnsw.iterative_scan = relaxed_order}）。
 * ⇒ {@code category} 现在只用于：① 没有 query 时作为向量检索的检索词；
 * ② 关键词直查时按分类过滤 / 近似匹配时限定范围。</p>
 *
 * <h3>⚠️ 返回必须带来源</h3>
 * <p>政策原文 + 来源文件 + 分类 + 相似度 ⇒ 模型答复时能说「依据平台规则…」，
 * 而不是凭空断言。<b>相似度也要给</b>：模型据此判断这条政策到底贴不贴题。</p>
 *
 * <h3>⚠️ 三条语义边界</h3>
 * <ol>
 *   <li><b>没命中就说没命中</b> —— 两路都没结果 ⇒ 明确告诉模型「未检索到」，
 *       让它别凭印象答规则（规则类问题最忌讳编造）；</li>
 *   <li><b>检索不可用 ≠ 没有这条政策</b> —— 向量服务挂了要说「暂时查不了」，
 *       不能说成「平台没这条规则」（那是把故障说成事实）；</li>
 *   <li><b>query 与 category 至少给一个</b> —— 都不给就不是检索，是「把库倒出来」。</li>
 * </ol>
 */
public class KnowledgeTools {

    private final KnowledgeService knowledgeService;
    /** ★ 站 19：向量召回（可为 null ⇒ 只剩关键词直查）。 */
    private final PolicySearch policySearch;

    public KnowledgeTools(KnowledgeService knowledgeService, PolicySearch policySearch) {
        this.knowledgeService = knowledgeService;
        this.policySearch = policySearch;
    }

    /**
     * ★ 站 19：<b>只有关键词直查</b>的构造（向量检索没装 / 被关掉时的形态）。
     *
     * <p>与 {@code mvp.rag.enabled=false} 时的运行形态一致：
     * 工具照样能用，只是检索退化成站 14 的那条 LIKE 路。</p>
     */
    public KnowledgeTools(KnowledgeService knowledgeService) {
        this(knowledgeService, null);
    }

    /**
     * 检索平台售后政策。
     *
     * @param query    用户问题里的关键词或短语（用于语义检索；也可直接给整句）
     * @param category 分类（可空；可选值 退款/退货/物流/换货）
     * @param topK     最多返回几条（可空；默认 3，上限 5）
     * @return 带来源的政策原文
     */
    @Tool(
            name = "search_policy",
            description = "检索平台售后政策原文（退款到账时间、退货时限、运费险、换货条件等规则类问题）。"
                    + "当用户问「多久到账」「几天能退」「运费谁出」「能不能换」这类规则问题时调用。"
                    + "query 填【用户的原问题或完整短语】（如「退款的钱多久能到账」）；"
                    + "category 可选值 退款 / 退货 / 物流 / 换货，与 query 至少给一个。"
                    + "返回带来源（来源文件）与相似度的政策原文；查不到时返回「未检索到」，"
                    + "此时应建议用户联系人工，不要凭印象回答规则。")
    public String searchPolicy(
            @ToolParam(name = "query", description = "用户原问题或完整短语，如「退款的钱多久能到账」；与 category 至少给一个",
                    required = false)
            String query,
            @ToolParam(name = "category", description = "政策分类，可选值 退款/退货/物流/换货；可空",
                    required = false)
            String category,
            @ToolParam(name = "topK", description = "最多返回几条，可空；默认 3，上限 5", required = false)
            Integer topK) {
        // ⚠️ 刻意【不】注入 RuntimeContext：政策是全局的（对所有用户一致），
        //    工具签名里没有身份参数，模型也就无从「替用户选身份」。
        return doSearch(query, category, topK);
    }

    /** 实际检索逻辑（与工具签名解耦，方便单测直接调用）。 */
    String doSearch(String query, String category, Integer topK) {
        String safeQuery;
        String safeCategory;
        int safeTopK;
        try {
            safeQuery = query == null || query.isBlank() ? null : query.trim();
            safeCategory = ToolParamValidator.optionalCategory(category);
            safeTopK = ToolParamValidator.clampLimit(topK, 3, 1, 5);
        } catch (AbstractException e) {
            return "参数不合法：" + e.getMessage();
        }

        // ★「二选一必填」框架表达不了（schema 只有 required 列表）⇒ 只能在这一层硬校验
        if (safeQuery == null && safeCategory == null) {
            return "参数不合法：query 与 category 至少要提供一个"
                    + "（query 填用户的原问题或完整短语，如「退款的钱多久能到账」；"
                    + "category 可选值 退款 / 退货 / 物流 / 换货）";
        }

        // ── 主路：向量召回 ─────────────────────────────────────────────
        String degraded = null;
        if (policySearch != null) {
            try {
                List<RagChunk> chunks = policySearch.search(
                        safeQuery == null ? safeCategory : safeQuery, safeTopK);
                if (!chunks.isEmpty()) {
                    return formatChunks(chunks);
                }
                // 没命中 ⇒ 继续走辅路（混合检索：精确名词会被向量稀释，LIKE 更准）
            } catch (RuntimeException e) {
                // ⚠️ 检索不可用（向量库/embedding 服务故障）——
                //    说「暂时查不了」并降级，【不】说成「平台没这条政策」（把故障说成事实是最坏的错）。
                degraded = "（向量检索暂时不可用：" + e.getMessage() + "，已退回关键词直查）";
            }
        }

        // ── 辅路：关键词直查（站 14 的那条路）──────────────────────────
        if (knowledgeService == null) {
            return "当前未接入知识库，无法查询平台政策。请建议用户联系人工客服确认。";
        }
        try {
            List<KnowledgePO> hits = knowledgeService.searchPolicy(safeQuery, safeCategory, safeTopK);
            if (hits.isEmpty()) {
                // ⚠️ 查不到就说查不到 —— 规则类问题最忌讳凭印象回答
                return (degraded == null ? "" : degraded)
                        + "未检索到相关政策。"
                        + "请不要凭印象回答规则问题，建议用户联系人工客服确认。";
            }
            return (degraded == null ? "" : degraded + "\n") + formatPolicies(hits);
        } catch (AbstractException e) {
            return "查询失败：" + e.getMessage();
        }
    }

    /** 向量召回结果的格式化（带来源与相似度）。 */
    private static String formatChunks(List<RagChunk> chunks) {
        StringBuilder sb = new StringBuilder();
        sb.append("检索到 ").append(chunks.size()).append(" 条平台政策：\n");
        for (RagChunk chunk : chunks) {
            sb.append("- 【").append(chunk.title()).append("】").append(chunk.text());
            sb.append("（来源：").append(blankTo(chunk.source(), "平台规则"));
            if (!chunk.category().isBlank()) {
                sb.append("，分类：").append(chunk.category());
            }
            if (chunk.score() != null) {
                sb.append(String.format("，相似度 %.2f", chunk.score()));
            }
            sb.append("）\n");
        }
        return sb.toString().trim();
    }

    /** 关键词直查结果的格式化（与向量路径同一形状，模型读起来一致）。 */
    private static String formatPolicies(List<KnowledgePO> hits) {
        StringBuilder sb = new StringBuilder();
        sb.append("检索到 ").append(hits.size()).append(" 条平台政策：\n");
        for (KnowledgePO hit : hits) {
            sb.append("- 【").append(hit.getTitle()).append("】").append(hit.getContent());
            sb.append("（来源：").append(blankTo(hit.getSource(), "平台规则"));
            if (hit.getCategory() != null) {
                sb.append("，分类：").append(hit.getCategory());
            }
            sb.append("）\n");
        }
        return sb.toString().trim();
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
