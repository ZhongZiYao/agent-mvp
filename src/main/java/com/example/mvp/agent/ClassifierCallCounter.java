package com.example.mvp.agent;

/**
 * ★ 站 90：<b>意图分类器的调用计数</b>（它自己的耗时与失败数）。
 *
 * <h3>★ 为什么要有它</h3>
 * <p>分类器是<b>主链路的前置调用</b>（{@code ToolScopeMiddleware} 在主 Agent 之前跑它）
 * ⇒ 它的耗时<b>全部落在用户的等待时间里</b>，
 * 而在此之前<b>系统里没有任何地方单独记它</b>
 * ⇒ 「分类器值不值得开」这个决策<b>没有成本数据</b>，
 * 只能靠「收窄省了多少 token」（站 83）间接推断。</p>
 *
 * <p>⇒ 这一站把它变成<b>可观测的量</b>：调用次数 / 失败次数 / 总耗时，
 * 落在 {@code cs_turn_trace} 上 ⇒ 观测面板能算出
 * <b>「分类器占整轮耗时的百分之多少」</b>。</p>
 */
public final class ClassifierCallCounter {

    private int calls;
    private int failures;
    private long totalMillis;
    /** ★ 站 94：分类器自己烧掉的 token（prompt + completion）。 */
    private int totalTokens;

    /** 记一次分类（成功与否都要记 —— 失败那次的耗时正是用户白等的时间）。 */
    public synchronized void record(boolean ok, long costMs) {
        record(ok, costMs, 0);
    }

    /** 记一次分类（★ 站 94：连 token 一起记 —— 分类器是独立 Agent，它的 token 不在主链路的计数里）。 */
    public synchronized void record(boolean ok, long costMs, int tokens) {
        calls++;
        if (!ok) {
            failures++;
        }
        if (costMs > 0) {
            totalMillis += costMs;
        }
        if (tokens > 0) {
            totalTokens += tokens;
        }
    }

    /** 分类器烧掉的 token 合计。 */
    public synchronized int totalTokens() {
        return totalTokens;
    }

    /**
     * ★ 站 95：累加 token（由分类器自己的中间件按模型调用事件累加）。
     *
     * <p>⇒ 这是「失败路径也能记」的那条路：不依赖答复对象，
     * 只看有没有收到 {@code ModelCallEndEvent}。</p>
     */
    public synchronized void addTokens(int tokens) {
        if (tokens > 0) {
            totalTokens += tokens;
        }
    }

    public synchronized int count() {
        return calls;
    }

    public synchronized int failures() {
        return failures;
    }

    public synchronized long totalMillis() {
        return totalMillis;
    }
}
