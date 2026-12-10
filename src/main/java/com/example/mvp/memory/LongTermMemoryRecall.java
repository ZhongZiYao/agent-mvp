package com.example.mvp.memory;

import com.example.mvp.service.BigramMatcher;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ★ 站 32 阶段三：<b>长期记忆的相关性召回</b> —— 按当前问题挑出该注入哪几条。
 *
 * <h3>★ 为什么阶段三先做「全量注入」是个问题</h3>
 * <p>全量注入把该用户的记忆<b>每次都倒给模型</b> ⇒
 * ① 与当前问题无关的偏好会干扰判断（「只接受电子发票」在问物流时效时是噪声）；
 * ② 记忆条数一多，预算就被吃光，<b>真正相关的那条反而被挤掉</b>。</p>
 *
 * <h3>★ 打分：复用检索侧的 IDF 加权</h3>
 * <p>{@link BigramMatcher} 早就踩过「数命中个数」的坑：通用词「申请」一个 2-gram
 * 能命中 9 条政策，而专有词「发票」只命中 2 条 ⇒ 两者不能同等对待。<br>
 * 记忆召回是<b>同一个问题</b> ⇒ 沿用它的公式：</p>
 * <pre>
 *   idf(gram) = ln(1 + N / df(gram))      N = 记忆条数，df = 含该 gram 的记忆条数
 *   score(memory) = Σ idf(gram)          只累加「这条记忆命中、且问题里有」的 gram
 * </pre>
 * <p>字面切分也直接复用 {@link BigramMatcher#bigrams}
 * ⇒ <b>「什么算一个词」只有一处实现</b>，两边不会漂移。</p>
 *
 * <h3>★ 「召回不到就不注入」是个刻意的取舍</h3>
 * <p>分数为 0 的记忆<b>一条都不注入</b> —— 这就是「按当前问题筛选」的字面含义。<br>
 * ★ <b>代价</b>（已知边界）：一条<b>身份类</b>记忆（"我叫张三"）在问「你好」时
 * 与问题没有共同 gram ⇒ 不会被注入 ⇒ 模型那一轮不知道用户是谁。<br>
 * ⇒ 彻底的解法是给记忆<b>打类别标签</b>（身份/偏好/约束），身份类无条件注入
 * —— 本阶段没做，见文档「已知边界」。</p>
 */
public class LongTermMemoryRecall {

    /**
     * 一条召回命中。
     *
     * @param item         记忆
     * @param score        IDF 加权总分
     * @param matchedGrams 命中了几个 gram
     * @param df           命中的那些 gram 里，最「通用」的那个出现在几条记忆里
     *                     （= 该 gram 的最大 df ⇒ 越大越普通）
     */
    public record Hit(LongTermMemoryItem item, double score, int matchedGrams, int df) {
    }

    /**
     * 给记忆打分并排序（<b>不截断</b>）。
     *
     * @param active   当前有效记忆
     * @param question 当前问题（用户这一轮说的话）
     * @return 命中的记忆，按相关性降序
     */
    public List<Hit> rank(List<LongTermMemoryItem> active, String question) {
        List<Hit> hits = new ArrayList<>();
        if (active == null || active.isEmpty() || question == null || question.isBlank()) {
            return hits;
        }
        Set<String> questionGrams = BigramMatcher.bigrams(question);
        if (questionGrams.isEmpty()) {
            return hits;
        }

        // ★ IDF 的 df 要在【记忆集合】里算 ⇒ 先切出每条记忆的 gram
        List<Set<String>> gramsPerItem = new ArrayList<>(active.size());
        Map<String, Integer> df = new HashMap<>();
        for (LongTermMemoryItem item : active) {
            Set<String> grams = BigramMatcher.bigrams(item.content());
            gramsPerItem.add(grams);
            for (String gram : grams) {
                df.merge(gram, 1, Integer::sum);
            }
        }

        int total = active.size();
        for (int i = 0; i < active.size(); i++) {
            LongTermMemoryItem item = active.get(i);
            Set<String> grams = gramsPerItem.get(i);
            Set<String> matched = new LinkedHashSet<>();
            double score = 0;
            for (String gram : questionGrams) {
                if (grams.contains(gram)) {
                    matched.add(gram);
                    score += idf(gram, df.getOrDefault(gram, 0), total);
                }
            }
            if (!matched.isEmpty()) {
                int maxDf = 0;
                for (String gram : matched) {
                    maxDf = Math.max(maxDf, df.getOrDefault(gram, 0));
                }
                hits.add(new Hit(item, score, matched.size(), maxDf));
            }
        }
        // ★ 排序：IDF 总分降序 → 命中 gram 数降序 → 写入顺序升序（稳定、可预期）
        hits.sort(Comparator.comparingDouble(Hit::score).reversed()
                .thenComparing(Comparator.comparingInt(Hit::matchedGrams).reversed())
                .thenComparing(hit -> active.indexOf(hit.item())));
        return hits;
    }

    /**
     * 召回 + 截断。
     *
     * <h3>★ 相关性的判定（两条，实测逼出来的）</h3>
     * <p>【实测误召回一】问「我发货一般寄<b>中通</b>，不要<b>邮政</b>」⇒
     * 召回了「退货时联系<b>顺丰</b>，别走<b>邮政</b>」那条
     * ⇒ <b>两条记忆都含「邮政」</b> ⇒ 只命中 1 个 gram 也被判成相关
     * ⇒ 模型会同时拿到「寄中通」和「寄顺丰」两条<b>互相矛盾</b>的记忆。<br>
     * 【实测误召回二】问「我发票抬头是<b>杭州</b>某某科技」⇒
     * 召回了「收货地址默认填<b>杭州市</b>西湖区」那条 ⇒ 共同 gram 是「杭州」。</p>
     *
     * <p>⇒ 判定改成<b>两条，满足其一</b>：</p>
     * <ol>
     *   <li><b>命中 ≥ minGrams 个 gram</b>（默认 2）
     *       ⇒ 「邮政」「杭州」这种单个共享词都不够格；</li>
     *   <li><b>只命中 1 个 gram，但它是【稀有词】</b>
     *       （{@code df == 1}，或 {@code df/N ≤ rareRatio}）
     *       ⇒ 「发票」这种<b>只出现在一条记忆里</b>的专有词仍然放行
     *       （这正是 {@link BigramMatcher} 站 21 踩过的坑：
     *       「发票」只命中 1 个 2-gram，但恰恰是最该召回的那条）。</li>
     * </ol>
     *
     * <p>★ 稀有词用 <b>df（出现在几条记忆里）</b>判定，而不是固定 idf 阈值 ——
     * 记忆条数少的时候固定阈值会把「只出现一次」的专有词也误判成普通词。</p>
     *
     * @param active    当前有效记忆
     * @param question  当前问题
     * @param topK      最多注入几条
     * @param minGrams  至少命中几个 gram 才算相关（1 = 只要命中一个就算）
     * @param rareRatio 稀有词判定的比例（df/N ≤ 它 ⇒ 算稀有）
     * @return 该注入的记忆（按相关性降序）
     */
    public List<LongTermMemoryItem> recall(List<LongTermMemoryItem> active, String question,
                                           int topK, int minGrams, double rareRatio) {
        if (topK <= 0) {
            return List.of();
        }
        // ★★ 身份类【无条件注入】—— 不用等问句相关性。
        //   「我叫张三」在问「今天天气」时与问题没有任何共同 gram ⇒ 召不回来
        //   ⇒ 模型那一轮不知道用户是谁 ⇒ 身份类必须在。
        //   ⚠️ 顺序：身份类放在【最后】⇒ 注入预算不够时（上层从头部开始丢）
        //   先丢召回类、最后才丢身份类。
        List<LongTermMemoryItem> identities = new ArrayList<>();
        List<LongTermMemoryItem> others = new ArrayList<>();
        for (LongTermMemoryItem item : active) {
            if (item.category() == LongTermMemoryItem.Category.IDENTITY) {
                identities.add(item);
            } else {
                others.add(item);
            }
        }
        List<Hit> hits = rank(others, question);
        // ★ 注意：这里【不能】因为 hits 为空就提前返回 ——
        //   召回类没命中时，身份类仍然要注入（「我叫张三」与任何问句都无关）。
        // ★ 相对门槛：分数太低的不跟着最高分一起进来
        //   （「问寄中通」时顺丰那条只命中「邮政」1 个 gram，分数远低于中通那条 ⇒ 挡掉）
        double topScore = hits.isEmpty() ? 0 : hits.get(0).score();
        double floor = topScore * RELATIVE_FLOOR;

        List<LongTermMemoryItem> out = new ArrayList<>();
        for (Hit hit : hits) {
            if (!isRelevant(hit, hits.size(), minGrams, rareRatio)) {
                continue;
            }
            if (hit.score() < floor) {
                continue;
            }
            out.add(hit.item());
            if (out.size() >= topK) {
                break;
            }
        }
        // ★ 身份类无条件跟在其后（放最后 ⇒ 预算不够时先丢召回类）
        out.addAll(identities);
        return out;
    }

    /**
     * 单条命中算不算相关。
     *
     * @param total     记忆总条数
     * @param minGrams  命中几个 gram 才算够
     * @param rareRatio 稀有词判定的比例
     */
    private boolean isRelevant(Hit hit, int total, int minGrams, double rareRatio) {
        int need = Math.max(1, minGrams);
        if (hit.matchedGrams() >= need) {
            return true;
        }
        if (hit.matchedGrams() > 1) {
            return false;
        }
        // ★ 只命中 1 个 gram ⇒ 看它是不是稀有词（只出现在一条记忆里，或占比够低）
        int df = hit.df();
        if (df <= 1) {
            return true;
        }
        return total > 0 && (double) df / (double) total <= rareRatio;
    }

    /** 相对门槛：分数低于最高分的这个比例就不跟着进来。 */
    private static final double RELATIVE_FLOOR = 0.25D;

    /** IDF：{@code ln(1 + N/df)}（与 {@link BigramMatcher} 同一公式）。 */
    private static double idf(String gram, int df, int total) {
        if (df <= 0) {
            return 0;
        }
        return Math.log(1.0 + (double) total / (double) df);
    }
}
