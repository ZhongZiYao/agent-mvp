package com.example.mvp.agent;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 77：<b>专家派单计数</b>（工具写、留痕读）。
 *
 * <p><b>为什么放在中立包</b>：派单工具在 {@code agent.tool}，
 * 留痕中间件在 {@code observability}，而 {@code observability} 已经依赖
 * {@code agent.middleware}、后者又依赖 {@code agent.tool}
 * ⇒ 工具若直接依赖 {@code observability} 就成了包级循环。
 * ⇒ 计数对象放中立包 {@code com.example.mvp.agent}，两边都只依赖它。</p>
 *
 * <p>为什么用「写进上下文」而不是「工具直接调留痕接口」：
 * 工具执行发生在<b>专家/主 Agent 的线程</b>上，而留痕对象属于那一轮
 * ⇒ 放进 RuntimeContext 是唯一能把两处对上号的通道（框架也支持把
 * RuntimeContext 注入工具参数，agent-mvp 的 {@code RefundIntakeTools} 就这么用）。</p>
 */
public final class ExpertCallCounter {

    /** 一次派单的记录。 */
    public record Call(String domain, long costMs, boolean ok) {
    }

    private final List<Call> calls = new ArrayList<>();

    /** 记一次派单。 */
    public synchronized void record(String domain, long costMs, boolean ok) {
        calls.add(new Call(domain, costMs, ok));
    }

    /** 全部派单记录（只读快照）。 */
    public synchronized List<Call> calls() {
        return new ArrayList<>(calls);
    }

    /** 派单次数。 */
    public synchronized int count() {
        return calls.size();
    }

    /** 失败次数。 */
    public synchronized int failures() {
        int n = 0;
        for (Call c : calls) {
            if (!c.ok()) {
                n++;
            }
        }
        return n;
    }

    /** 派单总耗时（毫秒）。 */
    public synchronized long totalMillis() {
        long sum = 0;
        for (Call c : calls) {
            sum += c.costMs();
        }
        return sum;
    }
}
