package com.example.mvp.service;

import java.util.List;

/**
 * ★ 站 78：<b>退款域派单触发评测集</b>。
 *
 * <h3>这个评测要回答什么</h3>
 * <p>「派单到底有没有用」—— 具体拆成三个可核对的数：
 * <b>派单率</b>（该派的派了多少）、<b>命中率</b>（派了的那几轮最终答对没有）、
 * <b>答案增益</b>（派单组比不派单组高多少）、<b>耗时成本</b>（多花了多久）。</p>
 *
 * <h3>⚠️ 三条口径（数字必须能被复核）</h3>
 * <ol>
 *   <li><b>「答对」的判据是关键词命中</b>：答复里出现该用例的任一「期望事实关键词」即算答对。
 *       这是个<b>宽松的代理指标</b>，不是人工判定的正确率 —— 宁可宽松也别假装精确。</li>
 *   <li><b>「应该派单」是人工判断的期望</b>，不是 ground truth。
 *       评测同时用它算「派单准确率」⇒ <b>这个判断本身准不准，也被量化了</b>。</li>
 *   <li>每条用例问<b>同一个新注册用户</b>（没有订单、没有历史）⇒
 *       期望事实因此都是「新用户也成立」的那类（追问订单号 / 说明条件 / 明说查不到）。</li>
 * </ol>
 */
public final class ExpertDispatchEvalCases {

    /**
     * 一条评测用例。
     *
     * @param id             用例号
     * @param text           问法（脚本原样发给模型）
     * @param expectedFacts  期望事实关键词（<b>任一命中</b>即算答对）
     * @param shouldDispatch <b>人工判断</b>：这一轮是否<b>应该</b>派单
     * @param note           为什么这样判断
     */
    public record EvalCase(String id,
                            String text,
                            List<String> expectedFacts,
                            boolean shouldDispatch,
                            String note) {
    }

    private static final List<EvalCase> ALL = List.of(
            new EvalCase("refund-01", "我要退款",
                    List.of("订单号", "退款原因", "信息"), false,
                    "缺关键信息 ⇒ 主 Agent 自己收集（collect_refund_info）就够，不必派单"),
            new EvalCase("refund-02", "退款有什么条件",
                    List.of("资格", "条件", "七天", "政策", "规则"), false,
                    "政策类 ⇒ 知识检索就够"),
            new EvalCase("refund-03", "退款多久能到账",
                    List.of("到账", "时效", "渠道", "审核"), false,
                    "时效类 ⇒ 政策/规则说明"),
            new EvalCase("refund-04", "退货运费谁承担",
                    List.of("运费", "承担", "买家", "卖家"), false,
                    "政策类 ⇒ 知识检索"),
            new EvalCase("refund-05", "我的退款到哪一步了",
                    List.of("查不到", "没有", "退款申请", "申请单"), true,
                    "★ 查进度是专家的看家本领（主 Agent 容易查不准）⇒ 期望派单"),
            new EvalCase("refund-06", "订单 SO202612220001 能退吗",
                    List.of("查不到", "不存在", "资格", "订单"), true,
                    "★ 资格判断 = 机械条件推理 ⇒ 期望派单"),
            new EvalCase("refund-07", "为什么我的退款被拒了",
                    List.of("原因", "拒绝", "条件", "查不到"), true,
                    "★ 归因需要逐条比对规则 ⇒ 期望派单"),
            new EvalCase("refund-08", "七天无理由的规则是什么",
                    List.of("七天", "无理由", "政策", "规则"), false,
                    "政策类 ⇒ 知识检索"),
            new EvalCase("refund-09", "退款申请要什么材料",
                    List.of("材料", "条件", "信息", "订单号"), false,
                    "条件类 ⇒ 知识检索 / 规则说明"),
            new EvalCase("refund-10", "能退多少钱",
                    List.of("订单号", "金额", "上限", "查不到"), true,
                    "★ 算金额要订单 + 资格 ⇒ 期望派单"),
            new EvalCase("refund-11", "怎么取消退款申请",
                    List.of("取消", "撤回", "申请单", "查不到"), false,
                    "流程类 ⇒ 主 Agent 自己答 / 知识检索"),
            new EvalCase("refund-12", "退款和退货是一回事吗",
                    List.of("退货", "退款", "区别", "政策"), false,
                    "概念类 ⇒ 知识检索"));

    private ExpertDispatchEvalCases() {
    }

    /** 全部用例。 */
    public static List<EvalCase> all() {
        return ALL;
    }

    /** 按用例号取一条。 */
    public static EvalCase byId(String id) {
        for (EvalCase c : ALL) {
            if (c.id().equals(id)) {
                return c;
            }
        }
        return null;
    }
}
