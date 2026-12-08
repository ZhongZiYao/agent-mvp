package com.example.mvp.agent.tool;

import com.example.mvp.dao.entity.KnowledgePO;
import com.example.mvp.exception.AbstractException;
import com.example.mvp.service.KnowledgeService;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

import java.util.List;

/**
 * ★ 站 14：<b>政策</b>工具 —— 从知识库直查售后政策（关键词/分类匹配，不是向量检索）。
 *
 * <p><b>为什么这个工具必须存在</b>：模型<b>不可能自己知道</b>本平台的退款到账时间、
 * 退货时限、运费险与换货条件 —— 训练数据里没有，猜就是编造。
 * 站 14 实测过：在没有这个工具时，模型会对着用户说「确认后我再为您查询并<b>办理</b>退款」。</p>
 *
 * <p><b>为什么是直查而不是 RAG</b>：站 14 拍板先走「知识库表直查」——
 * 结果确定、可解释、零外部依赖；向量检索的路线另议（见站 12 的 RAG 调研）。</p>
 *
 * <p><b>⚠️ 返回必须带来源</b>：政策原文 + docId/来源文件，
 * 这样模型答复时能说「依据平台规则…」，而不是凭空断言。</p>
 */
public class KnowledgeTools {

    private final KnowledgeService knowledgeService;

    public KnowledgeTools(KnowledgeService knowledgeService) {
        this.knowledgeService = knowledgeService;
    }

    /**
     * 检索平台售后政策。
     *
     * @param keyword  关键词（可空；与 category 至少给一个）
     * @param category 分类（可空；可选值 退款/退货/物流/换货）
     * @param topK     最多返回几条（可空；默认 3，上限 5）
     * @return 带来源的政策原文
     */
    @Tool(
            name = "search_policy",
            description = "检索平台售后政策原文（退款到账时间、退货时限、运费险、换货条件等规则类问题）。"
                    + "当用户问「多久到账」「几天能退」「运费谁出」「能不能换」这类规则问题时调用。"
                    + "keyword 与 category 至少给一个：keyword 是用户问题里的关键词；"
                    + "category 可选值 退款 / 退货 / 物流 / 换货。"
                    + "返回带来源（来源文件）的政策原文；查不到时返回「未检索到」，此时应建议用户联系人工，"
                    + "不要凭印象回答规则。")
    public String searchPolicy(
            @ToolParam(name = "keyword", description = "关键词，如 退款、到账、运费；与 category 至少给一个",
                    required = false)
            String keyword,
            @ToolParam(name = "category", description = "政策分类，可选值 退款/退货/物流/换货；可空",
                    required = false)
            String category,
            @ToolParam(name = "topK", description = "最多返回几条，可空；默认 3，上限 5", required = false)
            Integer topK) {
        // ⚠️ 刻意【不】注入 RuntimeContext：政策是全局的（对所有用户一致），
        //    工具签名里没有身份参数，模型也就无从「替用户选身份」。
        return doSearch(keyword, category, topK);
    }

    /** 实际检索逻辑（与工具签名解耦，方便单测直接调用）。 */
    String doSearch(String keyword, String category, Integer topK) {
        String safeKeyword;
        String safeCategory;
        int safeTopK;
        try {
            safeKeyword = keyword == null || keyword.isBlank() ? null : keyword.trim();
            safeCategory = ToolParamValidator.optionalCategory(category);
            safeTopK = ToolParamValidator.clampLimit(topK, 3, 1, 5);
        } catch (AbstractException e) {
            return "参数不合法：" + e.getMessage();
        }

        // ★「二选一必填」框架表达不了（schema 只有 required 列表）⇒ 只能在这一层硬校验
        if (safeKeyword == null && safeCategory == null) {
            return "参数不合法：keyword 与 category 至少要提供一个"
                    + "（keyword 是用户问题里的关键词，如 退款 / 到账 / 运费；"
                    + "category 可选值 退款 / 退货 / 物流 / 换货）";
        }

        if (knowledgeService == null) {
            return "当前未接入知识库，无法查询平台政策。请建议用户联系人工客服确认。";
        }

        try {
            List<KnowledgePO> hits = knowledgeService.searchPolicy(safeKeyword, safeCategory, safeTopK);
            if (hits.isEmpty()) {
                // ⚠️ 查不到就说查不到 —— 规则类问题最忌讳凭印象回答
                return "未检索到相关政策。"
                        + "请不要凭印象回答规则问题，建议用户联系人工客服确认。";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("检索到 ").append(hits.size()).append(" 条平台政策：\n");
            for (KnowledgePO hit : hits) {
                sb.append("- 【").append(hit.getTitle()).append("】").append(hit.getContent());
                sb.append("（来源：").append(hit.getSource() == null ? "平台规则" : hit.getSource());
                if (hit.getCategory() != null) {
                    sb.append("，分类：").append(hit.getCategory());
                }
                sb.append("）\n");
            }
            return sb.toString().trim();
        } catch (AbstractException e) {
            return "查询失败：" + e.getMessage();
        }
    }
}
