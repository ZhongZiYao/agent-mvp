package com.example.mvp.agent.tool;

import com.example.mvp.core.exception.AbstractException;
import com.example.mvp.knowledge.retrieval.PolicySearch;
import com.example.mvp.knowledge.retrieval.RagChunk;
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

    /** ★ 站 19/22：检索层（向量路 + 关键词路，RRF 融合；可为 null ⇒ 没有政策能力）。 */
    private final PolicySearch policySearch;
    /**
     * ★ 站 27：<b>最终条数</b>（漏斗第三段）—— 模型给的 {@code topK} 会被夹到它。
     *
     * <p>★ 之前夹的是 {@code [1, 5]} ⇒ 模型能要 5 条，
     * 而漏斗的最终段只有 3 条 ⇒ <b>「要得多反而拿得少」</b>。</p>
     */
    private final int contextTopK;

    /**
     * ★ 站 32：<b>单条命中块注入上下文的字符上限</b>（≤0 = 不限制）。
     *
     * <p>★ 为什么要有这个：检索命中的是<b>整块正文</b>，一条块动辄 800~1500 字
     * ⇒ topK=3 就是 4000+ 字进上下文 ⇒ 模型要写「综述式长答复」
     * ⇒ <b>撞输出上限被截断</b>（实测：答复断在半句话，用户以为是系统坏了）。</p>
     *
     * <p>★ 截断的取舍：<b>保头截尾</b> —— 每条块的前 800 字通常已经含
     * 「标题 + 政策首句」（那正是答复要引用的原文），后面的小节细节可以丢；
     * 而且截断处会显式标注「已截断」，<b>让模型知道还有全文</b>（否则它会以为只有这些）。</p>
     */
    private final int injectionMaxChars;

    public KnowledgeTools(PolicySearch policySearch) {
        this(policySearch, 3);
    }

    public KnowledgeTools(PolicySearch policySearch, int contextTopK) {
        this(policySearch, contextTopK, 0);
    }

    public KnowledgeTools(PolicySearch policySearch, int contextTopK, int injectionMaxChars) {
        this.policySearch = policySearch;
        this.contextTopK = contextTopK <= 0 ? 3 : contextTopK;
        this.injectionMaxChars = injectionMaxChars;
    }



    /**
     * 检索平台售后政策。
     *
     * @param query    用户问题里的关键词或短语（用于语义检索；也可直接给整句）
     * @param category 分类（可空；可选值 退款/退货/物流/换货）
     * @param topK     最多返回几条（可空；默认与上限都是「最终条数」）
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
            // ★ 站 27：描述里【不写死条数】—— contextTopK 是可配的，写死会与配置漂移
            @ToolParam(name = "topK", description = "最多返回几条，可空；不填则用系统配置的条数（上限同此）", required = false)
            Integer topK) {
        // ⚠️ 刻意【不】注入 RuntimeContext：政策是全局的（对所有用户一致），
        //    工具签名里没有身份参数，模型也就无从「替用户选身份」。
        String out = doSearch(query, category, topK);
        // ★ 站 70：★ 没命中 ⇒ 记一条【知识缺口】（全局，不按用户分桶）
        //   ⇒ 采集失败【绝不影响】检索结果（工具照常返回）⇒ try/catch 包住。
        if (gapService != null && out != null && out.contains("未检索到")) {
            try {
                gapService.recordMiss(query, category, "NOT_HIT", null, null);
            } catch (RuntimeException e) {
                // ★ 采集是【副产品】⇒ 失败只记日志，不能让用户等不到答案
            }
        }
        return out;
    }

    /**
     * ★ 站 70：知识缺口采集器（可选）。
     *
     * <p>检索【没命中】⇒ 记一条缺口 ⇒ 人工复评 ⇒ 候选规则 ⇒ 发布（差距表 B8 的闭环）。</p>
     */
    private com.example.mvp.knowledge.gap.KnowledgeGapService gapService;

    /** ★ 站 70：注入知识缺口服务（可选；单测里不注入也能跑）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setGapService(com.example.mvp.knowledge.gap.KnowledgeGapService gapService) {
        this.gapService = gapService;
    }

    /** 实际检索逻辑（与工具签名解耦，方便单测直接调用）。 */
    String doSearch(String query, String category, Integer topK) {
        String safeQuery;
        String safeCategory;
        int safeTopK;
        try {
            safeQuery = query == null || query.isBlank() ? null : query.trim();
            safeCategory = ToolParamValidator.optionalCategory(category);
            // ★ 站 27：上限是漏斗第三段（最终条数），不是写死的 5
            safeTopK = ToolParamValidator.clampLimit(topK, contextTopK, 1, contextTopK);
        } catch (AbstractException e) {
            return "参数不合法：" + e.getMessage();
        }

        // ★「二选一必填」框架表达不了（schema 只有 required 列表）⇒ 只能在这一层硬校验
        if (safeQuery == null && safeCategory == null) {
            return "参数不合法：query 与 category 至少要提供一个"
                    + "（query 填用户的原问题或完整短语，如「退款的钱多久能到账」；"
                    + "category 可选值 退款 / 退货 / 物流 / 换货）";
        }

        if (policySearch == null) {
            return "当前未接入知识库，无法查询平台政策。请建议用户联系人工客服确认。";
        }

        // ★ 站 22：检索层现在是【混合检索】（向量路 + 关键词路，RRF 融合）。
        //   ⇒ 降级语义变了：关键词路是<b>常驻的一路</b>，不是「向量挂了才走的兜底」，
        //   所以这里不再有「已退回关键词直查」那句话 ——
        //   「检索不可用」只在<b>整条链都不可用</b>时出现（两路都挂）。
        try {
            List<RagChunk> chunks = policySearch.search(
                    safeQuery == null ? safeCategory : safeQuery, safeTopK);
            if (chunks.isEmpty()) {
                // ⚠️ 查不到就说查不到 —— 规则类问题最忌讳凭印象回答
                return "未检索到相关政策。"
                        + "请不要凭印象回答规则问题，建议用户联系人工客服确认。";
            }
            return formatChunks(chunks);
        } catch (RuntimeException e) {
            // ★ 检索不可用 ≠ 没有这条政策 —— 说「暂时查不了」，别把故障说成事实
            return "政策检索服务暂时不可用（" + e.getMessage() + "）。"
                    + "请建议用户稍后再试或联系人工客服确认，不要凭印象回答规则问题。";
        }
    }

    /**
     * 召回结果的格式化（带来源、命中通道与相似度）。
     *
     * <p>★ 站 22：<b>分数语义必须分清</b> ——
     * 相似度是<b>向量路</b>的 cosine（关键词路命中时<b>没有</b>相似度），
     * RRF 融合分是名次型分数、不可跨问句比较 ⇒ <b>不把它当相似度给模型看</b>。</p>
     */
    private String formatChunks(List<RagChunk> chunks) {
        StringBuilder sb = new StringBuilder();
        sb.append("检索到 ").append(chunks.size()).append(" 条平台政策：\n");
        for (RagChunk chunk : chunks) {
            sb.append("- 【").append(chunk.title()).append("】").append(clipForInjection(chunk.text()));
            sb.append("（来源：").append(blankTo(chunk.source(), "平台规则"));
            if (!chunk.category().isBlank()) {
                sb.append("，分类：").append(chunk.category());
            }
            if (chunk.score() != null) {
                sb.append(String.format("，相似度 %.2f", chunk.score()));
            }
            sb.append("，命中：").append(blankTo(chunk.origin(), "检索"));
            sb.append("）\n");
        }
        return sb.toString().trim();
    }

    /**
     * ★ 站 32：按注入预算裁剪单条块正文（<b>保头截尾 + 显式标注</b>）。
     *
     * <p>为什么标注：模型看到「…（本条已截断，完整内容见来源）」才知道
     * <b>还有它没看到的内容</b> ⇒ 不会因为「只喂了这些」而下结论。</p>
     */
    private String clipForInjection(String text) {
        if (injectionMaxChars <= 0 || text == null || text.length() <= injectionMaxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, injectionMaxChars) + "…（本条已截断，完整内容见来源文件）";
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
