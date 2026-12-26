package com.example.mvp.agent;

/**
 * 站 3：治理中间件的<b>顺序契约</b>。
 *
 * <h3>框架的 order() 语义（实测，非猜测）</h3>
 * <p><b>数值越大 = 越靠外</b>；靠外意味着<b>入站时先执行、出站时后执行</b>。
 * 同一数值时保持<b>注册顺序</b>。默认值是 {@code 1}。</p>
 *
 * <p><b>证据链（全部来自框架字节码，可复现）</b>：</p>
 * <ol>
 *   <li>{@code ReActAgent$Builder#build()} 的倒数第二步：
 *       {@code middlewares.sort(Comparator.comparingInt(MiddlewareBase::order).reversed())}
 *       —— 排序键是 {@code order()}（BootstrapMethods #2 指向
 *       {@code REF_invokeInterface MiddlewareBase.order:()I}），
 *       <b>{@code .reversed()} 意味着降序</b> ⇒ <b>order 越大越靠列表前部</b>；</li>
 *   <li>{@code MiddlewareChain.build(...)} 的循环是<b>倒序</b>的：
 *       {@code for (int i = size - 1; i >= 0; i--) chain = wrap(middlewares.get(i), chain)}
 *       —— 列表<b>最后一个</b>先包住终端（最内层），列表<b>第一个</b>最后包（最外层）
 *       ⇒ <b>列表第 0 个 = 最外层</b>；</li>
 *   <li>两条合起来：<b>order 越大 ⇒ 列表越靠前 ⇒ 越靠外</b>。</li>
 * </ol>
 *
 * <h3>两个容易踩的坑</h3>
 * <ul>
 *   <li><b>自己预排序是无效的</b>：框架在 {@code build()} 里会再排一次降序，
 *       你的升序预排序会被整体覆盖。它唯一的作用是在<b>同值</b>时影响相对次序 ——
 *       而同值时「按 order 排」本身没有意义。所以正确做法是<b>只管声明 order，别管排序</b>。</li>
 *   <li><b>框架自动注入的 {@code GracefulShutdownMiddleware} 不参与 order 协商</b>：
 *       它在 {@code ReActAgent} 的<b>构造函数</b>里被直接 {@code add} 到列表首位
 *       （{@code all.add(new GracefulShutdownMiddleware(...)); all.addAll(builder.middlewares);}），
 *       而排序发生在构造函数<b>之前</b>。所以它<b>永远在最外层</b>，
 *       哪怕你注册一个 order=999 的中间件也压不过它。</li>
 * </ul>
 *
 * <h3>对照生产级客服系统</h3>
 * <p>那边是 {@code MiddlewareOrders}：<b>27 个常量 ↔ 27 个实现类</b>，取值 50~200，
 * 并且有 {@code MiddlewareOrderContractTest} 守着「必须显式声明 / 取值不重复 / 关键相对次序成立」三条。
 * 本 demo 只保留 3 个治理件，但<b>契约的三条纪律完全照搬</b>。</p>
 */
public final class MvpMiddlewareOrders {

    // ---------- 审计（最外） ----------

    /**
     * 审计留痕：出站方向最后执行，记录的应当是<b>最终真正发出的内容</b>。
     *
     * <p>所以它必须比脱敏<b>更外</b>：出站时脱敏先改写内容，审计后看到改写后的版本。
     * 排反了，审计留痕里就会出现未脱敏的手机号 —— 而且<b>不会报任何错</b>。</p>
     */
    public static final int AUDIT = 150;

    /**
     * ★ 站 72：轮次级调用链留痕 —— <b>最外层</b>。
     *
     * <p>它要看到整轮（模型调用 / 工具执行 / 最终答复），
     * 而治理链里任何一件都可能改写内容 ⇒ 必须比它们都靠外。</p>
     */
    public static final int TURN_TRACE = 160;

    // ---------- 出站过滤 ----------

    /**
     * PII 脱敏：出站方向把个人信息挡在后续所有留痕之前。
     *
     * <p>比审计<b>更内</b>，比输入拦截<b>更外</b>。
     * 「更外于输入拦截」是为了让脱敏也能盖住<b>治理件自己生成的答复</b>
     * （比如拦截提示里如果带上了用户手机号，同样要脱敏）。</p>
     */
    public static final int REDACTION = 125;

    // ---------- 站 55：出站内容风控 ----------

    /**
     * 敏感词拦截（内容风控）：出站方向把违规内容挡在留痕之前。
     *
     * <p><b>比审计（150）更内</b> ⇒ 审计留痕里记的是【拦下之后】的内容，
     * 不会出现「审计表里躺着一段违规原文」；</p>
     *
     * <p><b>比脱敏（125）更外</b> ⇒ 检查的是<b>用户真正看到的那段文本</b>，
     * 而且治理件自己追加的内容（如引用标注件补在末尾的来源块）也在检查范围内。</p>
     */
    public static final int SENSITIVE_WORD = 126;

    // ---------- 站 14：数字接地校验 ----------

    /**
     * 数字接地校验（grounding check）：出网前把「模型写的数字」与「工具返回的真值」对齐。
     *
     * <p><b>必须比脱敏（125）更内</b>：出站时它先改、脱敏后掩 ⇒
     * 「修正」与「脱敏」作用在同一段文本上，顺序不会打架。</p>
     *
     * <p><b>必须比输入拦截（120）更外</b>：它管的是「模型写的数字」，
     * 输入拦截管的是「用户原话」—— 两者拦的不是一回事。</p>
     *
     * <p>【实测，站 17】模型把工具返回的 {@code 299.00} 抄成了 {@code 0.00}；
     * 排反了不会报任何错，只是修正发生在脱敏之前/之后，行为变得不可预期。</p>
     */
    public static final int FACT_GROUNDING = 124;

    // ---------- 入站防护 ----------

    /**
     * 输入拦截：恶意/越界输入越早挡住越好。
     *
     * <p>命中时<b>直接短路</b>，不调用模型 —— 这既省 token，也避免越界内容进入任何下游链路。</p>
     */
    public static final int GUARD = 120;

    // ---------- 站 13：工具入参护栏 ----------

    /**
     * 工具入参护栏：在<b>工具真正执行前</b>改写它的入参。
     *
     * <p>比输入拦截（120）更内：输入拦截管的是<b>用户原话</b>，
     * 工具护栏管的是<b>模型生成的参数</b> —— 两者拦的不是一回事。</p>
     *
     * <p>比循环守卫（115）更外：改写发生在工具执行之前，
     * 于是循环守卫统计到的是<b>真正执行了的那一份参数</b>，
     * 而不是被护栏改写之前的原始参数。</p>
     */
    public static final int TOOL_GUARD = 118;

    // ---------- 站 13：循环守卫 ----------

    /**
     * ★ 站 50：工具面按需激活（tool scope）。
     *
     * <p>必须比入站拦截（120）更内：被拦下的输入不该再触发分组路由；
     * 比工具护栏（118）更内：护栏改的是<b>入参</b>，本件改的是<b>暴露哪些工具</b>。</p>
     */
    public static final int TOOL_SCOPE = 117;

    /**
     * ★ 站 51：工具风险分级授权。
     *
     * <p>比入站拦截（120）更外：风险分级决定「本轮给不给这个能力」，
     * 比工具护栏（118）更外：护栏改的是<b>入参</b>，本件决定的是<b>要不要有这次调用</b>。</p>
     */
    public static final int TOOL_RISK_AUTHORIZATION = 121;

    /**
     * ★ 站 54：知识引用标注与来源核对。
     *
     * <p>在脱敏（125）<b>之内</b> ⇒ 引用块也会被脱敏；
     * 在数字接地（124）<b>之内</b> ⇒ 接地先改金额、再加引用块。</p>
     */
    public static final int KNOWLEDGE_CITATION = 123;

    /**
     * ★ 站 57：模型→用户侧的自我纠错（完成态断言）。
     *
     * <p>比脱敏（125）更内 ⇒ 它追加的纠正说明也会被脱敏与敏感词检查过一遍；
     * 比引用标注（123）更内 ⇒ <b>纠正说明排在参考来源之前</b>（纠正贴着模型原话，来源是页脚）。</p>
     */
    public static final int SELF_CORRECTION = 122;

    /**
     * ★ 站 51：工具结果 PII 整形。
     *
     * <p>比工具护栏（118）更外：它改的是<b>喂给模型的消息</b>（工具结果），
     * 与工具护栏改<b>入参</b>是两件事。</p>
     */
    public static final int TOOL_RESULT_MASKING = 119;

    /**
     * 循环守卫：观测整轮的工具调用与轮次耗尽。
     *
     * <p><b>必须比脱敏（125）更内</b> —— 这是站 13 最重要的一条顺序结论：</p>
     * <ul>
     *   <li>脱敏件按块缓冲正文，<b>块结束时才整段放出</b>；</li>
     *   <li>循环守卫要在收尾文本块的<b>结束事件之前</b>补一段「去向说明」；</li>
     *   <li>如果循环守卫比脱敏更外，它补的增量会插在「块已经结束之后」，
     *       脱敏件等不到下一次放行 ⇒ 说明被拖到流末才出现。</li>
     * </ul>
     * <p><b>排反了不会报任何错</b>，只是说明出现在错误的位置 ——
     * 所以这条相对次序被写进 {@code MiddlewareOrderContractTest} 钉住。</p>
     */
    public static final int LOOP_GUARD = 115;

    /**
     * ★ 站 114：<b>技能工具遮蔽</b>。
     *
     * <p>★ 必须是 <b>110（上下文压缩）以下</b> ⇒ 它在压缩之后跑
     * ⇒ 手册被上下文压缩带走时，工具跟着重新锁上（手册与工具同进同出）。</p>
     */
    public static final int SKILL_MASKING = 109;

    private MvpMiddlewareOrders() {
    }
}
