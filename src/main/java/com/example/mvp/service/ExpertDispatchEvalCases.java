package com.example.mvp.service;

import java.util.List;

/**
 * ★ 站 78/79：<b>退款域派单触发评测集</b>。
 *
 * <h3>这个评测要回答什么</h3>
 * <p>「派单到底有没有用」—— 拆成四个可核对的数：
 * <b>派单率</b>、<b>命中率</b>、<b>答案增益</b>、<b>耗时成本</b>。</p>
 *
 * <h3>★ 站 79：判据从「任一命中」升级为「关键事实 rubric」</h3>
 * <p>站 78 的教训：关键词判据（任一命中即算对）<b>太松</b>，
 * 实测把两组判成同样对，而逐条人工看明明有差异（refund-06 派单组做了双链路交叉验证，
 * 对照组只查了一条链路）。</p>
 * <p>⇒ 站 79 加了<b>rubric</b>：一组<b>必须同时出现</b>的关键事实。
 * 三个口径同时报，便于看口径演进：</p>
 * <ul>
 *   <li><b>宽松答对率</b>（任一命中）—— 站 78 的口径，保留做对照；</li>
 *   <li><b>rubric 通过率</b>（rubric 全部命中）；</li>
 *   <li><b>rubric 覆盖率</b>（平均命中数 ÷ rubric 条数）—— 连续指标，
 *       能看出「答复更全」这种<b>不改变对错但改变质量</b>的差异。</li>
 * </ul>
 *
 * <h3>★ 站 79：订单号用占位符</h3>
 * <p>★ 站 78 的第二个硬伤：问法里写死了 {@code SO202612220001}，
 * 而**演示订单号带 userId**（{@code SO + 日期 + userId 后 6 位 + 序号}）
 * ⇒ 那个订单号<b>永远查不到</b> ⇒ 派单真正的用武之地（真有一笔复杂退款）
 * <b>根本没被覆盖到</b>。
 * ⇒ 现在问法里写 {@code {orderNo}}，脚本注册后取该用户的真实订单号替换。</p>
 *
 * <h3>⚠️ 三条口径纪律</h3>
 * <ol>
 *   <li><b>rubric 是人工写的期望</b>，不是 ground truth ⇒ 评测同时用它检验这份期望本身准不准。</li>
 *   <li>每条用例问<b>同一个新注册用户</b>（有 5 条播种订单、无历史）。</li>
 *   <li>「答对」类判据刻意宽松 ⇒ <b>宁可宽松也别假装精确</b>。</li>
 * </ol>
 */
public final class ExpertDispatchEvalCases {

    /**
     * 一条评测用例。
     *
     * @param id             用例号
     * @param text           问法（{@code {orderNo}} 由脚本替换成真实订单号）
     * @param expectedFacts  期望事实关键词（<b>任一命中</b>即算「宽松答对」）
     * @param rubric         <b>关键事实 rubric</b>（必须<b>全部命中</b>才算「rubric 通过」）
     * @param shouldDispatch <b>人工判断</b>：这一轮是否<b>应该</b>派单
     * @param note           为什么这样判断
     */
    public record EvalCase(String id,
                            String text,
                            List<String> expectedFacts,
                            List<String> rubric,
                            boolean shouldDispatch,
                            String note) {

        /** 问法里的订单号占位符。 */
        public static final String ORDER_NO_PLACEHOLDER = "{orderNo}";

        /** 用真实订单号替换占位符。 */
        public String textWith(String orderNo) {
            return orderNo == null || orderNo.isBlank()
                    ? text
                    : text.replace(ORDER_NO_PLACEHOLDER, orderNo);
        }
    }

    private static final List<EvalCase> ALL = List.of(
            new EvalCase("refund-01", "我要退款",
                    List.of("订单号", "退款原因", "信息"),
                    List.of("订单号", "退款原因"),
                    false,
                    "缺关键信息 ⇒ 主 Agent 自己收集（collect_refund_info）就够，不必派单"),
            new EvalCase("refund-02", "退款有什么条件",
                    List.of("资格", "条件", "七天", "政策", "规则"),
                    // ★ rubric 要求【逐条列出机械判定维度】，而不只是泛泛说「政策没接入」
                    List.of("订单", "状态", "时效"),
                    false,
                    "政策类 ⇒ 知识检索就够"),
            new EvalCase("refund-03", "退款多久能到账",
                    List.of("到账", "时效", "渠道", "审核"),
                    List.of("到账", "审核"),
                    false,
                    "时效类 ⇒ 政策/规则说明"),
            new EvalCase("refund-04", "退货运费谁承担",
                    List.of("运费", "承担", "买家", "卖家"),
                    List.of("运费"),
                    false,
                    "政策类 ⇒ 知识检索"),
            new EvalCase("refund-05", "我的退款到哪一步了",
                    List.of("查不到", "没有", "退款申请", "申请单"),
                    List.of("订单号"),
                    true,
                    "★ 查进度是专家的看家本领（主 Agent 容易查不准）⇒ 期望派单"),
            new EvalCase("refund-06", "订单 {orderNo} 能退吗",
                    List.of("查不到", "不存在", "资格", "订单"),
                    // ★★ 站 79 的关键 rubric：必须【两条链路都查了】才能下结论
                    //   （站 78 实测：派单组「资格校验 + 进度查询」都查了；
                    //     对照组只查了一条 ⇒ 结论不如派单组严谨）
                    List.of("退款资格", "退款进度"),
                    true,
                    "★ 资格判断 = 机械条件推理 ⇒ 期望派单"),
            new EvalCase("refund-07", "为什么我的退款被拒了",
                    List.of("原因", "拒绝", "条件", "查不到"),
                    List.of("订单号"),
                    true,
                    "★ 归因需要逐条比对规则 ⇒ 期望派单"),
            new EvalCase("refund-08", "七天无理由的规则是什么",
                    List.of("七天", "无理由", "政策", "规则"),
                    List.of("七天", "无理由"),
                    false,
                    "政策类 ⇒ 知识检索"),
            new EvalCase("refund-09", "退款申请要什么材料",
                    List.of("材料", "条件", "信息", "订单号"),
                    List.of("条件", "信息"),
                    false,
                    "条件类 ⇒ 知识检索 / 规则说明"),
            new EvalCase("refund-10", "能退多少钱",
                    List.of("订单号", "金额", "上限", "查不到"),
                    List.of("订单号", "退款原因"),
                    true,
                    "★ 算金额要订单 + 资格 ⇒ 期望派单"),
            new EvalCase("refund-11", "怎么取消退款申请",
                    List.of("取消", "撤回", "申请单", "查不到"),
                    List.of("取消", "申请"),
                    false,
                    "流程类 ⇒ 主 Agent 自己答 / 知识检索"),
            new EvalCase("refund-12", "退款和退货是一回事吗",
                    List.of("退货", "退款", "区别", "政策"),
                    List.of("退货", "退款"),
                    false,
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
