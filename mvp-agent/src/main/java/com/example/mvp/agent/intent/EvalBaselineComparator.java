package com.example.mvp.agent.intent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 81/84：<b>评测基线对比</b>（把一次性测量变成可重复的门禁）。
 *
 * <h3>为什么要有它</h3>
 * <p>一次评测跑出来的数是<b>快照</b>，不是<b>门禁</b> ——
 * 下次改了代码，谁知道指标是退化了还是模型随机波动？</p>
 * <p>⇒ 评测脚本带 {@code --baseline}：跑完自动与基线比，
 * <b>退化超阈值就以非 0 退出</b> ⇒ 评测从此可以进 CI。</p>
 *
 * <h3>★ 站 84：这一站把「门禁自己坏了」的三个坑修掉了</h3>
 * <ol>
 *   <li><b>★ 门禁不能因为「读不到指标」而永远通过</b>。
 *       <p>上一版把意图指标注册成 {@code metrics.classificationAccuracy}，
 *       而评测脚本传进来的是<b>剥了壳的指标对象</b>（{@code report["metrics"]}）
 *       ⇒ 路径读不到 ⇒ 该指标被跳过 ⇒ <b>门禁永远报「没退化」</b>
 *       —— 又是一个「配了不生效的开关」。</p>
 *       <p>⇒ 现在：<b>一个指标都没比上 ⇒ 直接判失败</b>，
 *       并把「实际比了几个 / 有几个读不到」写进输出。</p></li>
 *   <li><b>★ 指标方向不能搞反</b>。
 *       <p>误伤率是「<b>越高越坏</b>」；上一版按「越高越好」判
 *       ⇒ 误伤率<b>下降</b>被判成退化、<b>上升</b>反而放过（方向完全反了）。</p>
 *       <p>⇒ 新增 {@link Kind#HARM_RATE}（越低越好，绝对阈值）。</p></li>
 *   <li><b>★ 口径不一致必须拒比</b>。
 *       <p>14 条用例的基线 vs 30 条用例的当前 ⇒ 分母不同 ⇒ 比出来的差全是假的。
 *       而站 82 的 {@code report-run1.json}（14 条）与站 84 的（30 条）
 *       <b>就躺在同一个目录里</b> ⇒ 拿错基线是迟早的事。</p>
 *       <p>⇒ 现在：两边轮次数不一致 ⇒ 直接判失败并说明差在哪。</p></li>
 * </ol>
 *
 * <h3>★ 阈值由实测噪声驱动（站 84 的核心）</h3>
 * <p>阈值本来就是「实测噪声」推出来的，而噪声<b>随用例集规模与模型变化</b>
 * ⇒ 写死成常量，换个集/换个模型它就失准
 * ⇒ 改成「阈值 = <b>max(实测噪声, 一条用例)</b> × 系数」，
 * 噪声表放在<b>基线文件</b>里 ⇒ 换集时只改数据、不改代码。</p>
 * <p>★ 为什么还要「一条用例」这个地板：分类准确率连跑两遍<b>完全一致</b>（噪声 = 0），
 * 按「噪声 × 1.0」算出来的阈值就是 0 ⇒ <b>浮点抖动都会误报</b>
 * ⇒ 阈值不得低于「一条用例占多少比例」（站 84 实测：30 条 ⇒ 3.3%）。</p>
 */
public final class EvalBaselineComparator {

    /** 一条退化判定（指标名 + 当前值 + 基线值 + 阈值 + 结论）。 */
    public record Degradation(String metric, double current, double baseline, double threshold, String verdict) {
    }

    /**
     * ★ 站 84：比较的详细结果。
     *
     * @param degradations     退化清单（含两条「元退化」：口径不一致 / 无法比较）
     * @param comparedMetrics  <b>实际参与比较的指标数</b>（0 ⇒ 比了个寂寞 ⇒ 必须失败）
     * @param unreadableMetrics 读不到的指标数（路径在两边都取不到）
     * @param currentTurns     当前这侧的轮次数（口径指纹）
     * @param baselineTurns    基线那侧的轮次数（口径指纹）
     * @param sameScale        两边口径是否一致
     * @param thresholdSource  阈值来源说明
     */
    public record Comparison(List<Degradation> degradations,
                             int comparedMetrics,
                             int unreadableMetrics,
                             Map<String, Integer> currentTurns,
                             Map<String, Integer> baselineTurns,
                             boolean sameScale,
                             String thresholdSource) {
        /** 有没有退化（含元退化）。 */
        public boolean degraded() {
            return !degradations.isEmpty();
        }
    }

    /** ★ 站 84：口径不一致时用的指标名（不是真指标，是「这条别比了」）。 */
    public static final String SCALE_METRIC = "==口径==";
    /** ★ 站 84：一个指标都没比上时的标记。 */
    public static final String COMPARABLE_METRIC = "==可比较性==";

    /** 浮点比较容差：恰好等于阈值**不算**退化（「超过噪声」才算）。 */
    private static final double EPS = 1e-9;

    /**
     * ★ 站 84：<b>实测噪声表</b>（指标路径 → 该指标的实测波动幅度）。
     *
     * <p>格式（基线文件里的 {@code noise} 段）：
     * <pre>{"treated.rubricPassRate": 0.08, "classificationAccuracy": 0.0, ...}</pre>
     * ⇒ 路径<b>相对指标对象</b>：意图评测是 {@code classificationAccuracy}，
     * 派单评测是 {@code treated.rubricPassRate}。
     * ⇒ 噪声表里没有的指标 ⇒ 回落到按类别写死的默认阈值。</p>
     */
    public static final class NoiseTable {
        private final Map<String, Double> noise;

        public NoiseTable(Map<String, Double> noise) {
            this.noise = noise == null ? Map.of() : noise;
        }

        /** 某指标的实测噪声（没有 ⇒ NaN）。 */
        public double of(String metric) {
            Double value = noise.get(metric);
            return value == null ? Double.NaN : value.doubleValue();
        }

        public boolean isEmpty() {
            return noise.isEmpty();
        }

        public Map<String, Double> asMap() {
            return noise;
        }
    }

    /**
     * 噪声 → 阈值的系数：质量指标 1 倍（超过噪声即算退化），
     * 成本指标 1.5 倍（成本本来就抖，多给一点余量）。
     */
    public static final double QUALITY_COEFFICIENT = 1.0d;
    public static final double COST_COEFFICIENT = 1.5d;

    /**
     * ★ 站 81：阈值<b>按实测噪声定</b>，不拍脑袋。
     *
     * <table border="1">
     *   <caption>站 81 实测噪声（12 条用例）</caption>
     *   <tr><th>指标</th><th>实测噪声</th><th>阈值</th><th>说明</th></tr>
     *   <tr><td>宽松答对率</td><td>0.083（三次对比：0.917/0.917/1.0）</td><td>0.09</td>
     *       <td>粗判据、噪声=一条用例 ⇒ 阈值必须 &gt; 一条用例</td></tr>
     *   <tr><td>rubric 通过率</td><td><b>0.083 ~ 0.25</b></td><td>0.25</td>
     *       <td>★ 细判据但<b>不稳</b> ⇒ 阈值必须大</td></tr>
     *   <tr><td>平均整轮耗时</td><td>19.5%</td><td>0.30</td><td>模型慢快波动大</td></tr>
     *   <tr><td>派单率</td><td>1 → 3 次</td><td>—（不比）</td>
     *       <td>★ 波动主要来自开关 ⇒ 拿它当门禁必误报</td></tr>
     * </table>
     */
    public static final double STRICT_QUALITY_THRESHOLD = 0.25d;
    /**
     * 宽松质量阈值：0.09 —— ★ 必须【大于一条用例】(1/12 = 0.083)，
     * 否则「多判错一条」就会误报。
     */
    public static final double LOOSE_QUALITY_THRESHOLD = 0.09d;
    public static final double COST_THRESHOLD = 0.30d;

    /** 指标类别。 */
    public enum Kind {
        /** 细判据质量指标（rubric 通过率 / 分类准确率）：噪声大 ⇒ 阈值大。 */
        STRICT_QUALITY,
        /** 粗判据质量指标（宽松答对率）：实测噪声小 ⇒ 阈值小。 */
        LOOSE_QUALITY,
        /** 成本指标（平均整轮耗时）：只怕涨，不怕跌；阈值是<b>相对</b>的。 */
        COST,
        /**
         * ★ 站 84：<b>「越少越好」的比率</b>（误伤率 / 比规则更差率）。
         *
         * <p>★ 为什么必须单独一类：它跟质量指标<b>方向相反</b> ——
         * 误伤率<b>下降</b>是好事、<b>上升</b>才是退化。
         * 按「越高越好」判 ⇒ 方向整个反过来。</p>
         */
        HARM_RATE
    }

    /** 要比较的指标（路径 → 类别）。路径<b>相对指标对象</b>。 */
    private static final Map<String, Kind> METRICS = new LinkedHashMap<>();

    static {
        // —— 派单评测（指标对象 = {treated:{...}, control:{...}}）——
        METRICS.put("treated.rubricPassRate", Kind.STRICT_QUALITY);
        METRICS.put("control.rubricPassRate", Kind.STRICT_QUALITY);
        METRICS.put("treated.answerRate", Kind.LOOSE_QUALITY);
        METRICS.put("control.answerRate", Kind.LOOSE_QUALITY);
        METRICS.put("treated.avgCostMs", Kind.COST);
        METRICS.put("control.avgCostMs", Kind.COST);
        // —— 意图评测（指标对象 = {turns:30, classificationAccuracy:0.9, ...}）——
        //   ★ 站 84：分类准确率的实测噪声是 0（连跑两遍完全一致）⇒ 可以当门禁；
        //   误伤率的噪声 ≈ 一条用例（1/30）⇒ 阈值必须 ≥ 一条用例。
        METRICS.put("classificationAccuracy", Kind.STRICT_QUALITY);
        // ★ 站 89：可判定准确率（分母剔除标注争议题）——
        //   这是「分类器准不准」的干净口径；旧的 classificationAccuracy 保留（口径演进可追溯）
        METRICS.put("decidableAccuracy", Kind.STRICT_QUALITY);
        METRICS.put("classifiedCoverage", Kind.STRICT_QUALITY);
        METRICS.put("ruleCoverage", Kind.LOOSE_QUALITY);
        METRICS.put("misfireRate", Kind.HARM_RATE);
        METRICS.put("worseThanRuleRate", Kind.HARM_RATE);
        // —— ★ 站 86：意图评测的【成本口径】——
        //   站 83 的核心结论是「按需收窄省 38.5% token、快 10%」，
        //   而这两个数字原本不在 metrics 对象里 ⇒ 门禁看不见 ⇒ 没有回归保护。
        //   ⚠️ 成本是【相对】阈值 ⇒ 噪声表里这两个指标必须存相对值
        //     （scripts/eval_noise.py 对 avgCostMs / avgTokens 就是这么算的）。
        METRICS.put("avgTokens", Kind.COST);
        METRICS.put("avgCostMs", Kind.COST);
        // —— ★ 站 86：工具面【暴露组数】——
        //   这是「按需收窄」的直接量化（站 83：收窄 1.87 组 vs 不收窄 3.0 组）。
        //   方向是【越少越好】⇒ 归 HARM_RATE（涨了 = 收窄没生效，
        //   例如「有人把 mvp.tool.scope-narrow-enabled 关掉了」）。
        //   ⚠️ 注意它与「答案质量」是两条线：组数涨了而答案没变差是好事；
        //     答案质量由分类覆盖 / 误伤率那几条守 ⇒ 两条线各管各的。
        METRICS.put("avgGroups", Kind.HARM_RATE);
    }

    /**
     * ★ 评测的<b>分辨率</b>：一条用例占多少比例。
     *
     * <p>★ 为什么要有这个数：12 条用例 ⇒ 一条判错就是 8.3% ⇒
     * <b>任何小于一个用例的差异都不可解释</b>。</p>
     */
    public static double resolution(int turns) {
        return turns <= 0 ? 0d : 1.0d / turns;
    }

    private EvalBaselineComparator() {
    }

    /**
     * 比较当前指标与基线（<b>显式阈值</b>，站 81 的老入口）。
     *
     * @param current   当前指标（与评测接口返回同形）
     * @param baseline  基线指标
     * @param qualityThreshold 质量指标的允许退化幅度
     * @param costThreshold    成本指标的允许上涨幅度
     * @return 退化清单（空 = 没退化）
     */
    public static List<Degradation> compare(Map<String, Object> current,
                                             Map<String, Object> baseline,
                                             double qualityThreshold,
                                             double costThreshold) {
        return compareCore(current, baseline, (path, kind) -> {
            if (kind == Kind.COST) {
                return costThreshold;
            }
            return kind == Kind.STRICT_QUALITY ? qualityThreshold : LOOSE_QUALITY_THRESHOLD;
        });
    }

    /** 站 81 的默认入口。 */
    public static List<Degradation> compare(Map<String, Object> current, Map<String, Object> baseline) {
        return compare(current, baseline, STRICT_QUALITY_THRESHOLD, COST_THRESHOLD);
    }

    /**
     * ★ 站 84：<b>按实测噪声表定阈值</b>的比较（带口径校验 + 可比较性校验）。
     *
     * <p>★ 阈值 = <b>max(实测噪声, 一条用例) × 系数</b>：
     * <ul>
     *   <li>实测噪声 ⇒ 换集/换模型后阈值跟着变（数据驱动）；</li>
     *   <li>「一条用例」⇒ 噪声实测为 0 的指标也不会被浮点抖动误报；</li>
     *   <li>成本指标用<b>相对</b>阈值（×1.5），其余用<b>绝对</b>阈值。</li>
     * </ul>
     */
    public static Comparison compareDetailed(Map<String, Object> current,
                                             Map<String, Object> baseline,
                                             NoiseTable noiseTable) {
        List<Degradation> out = new ArrayList<>();
        if (current == null || baseline == null) {
            return new Comparison(out, 0, 0, Map.of(), Map.of(), false,
                    "参数缺失（current/baseline 有一个是 null）");
        }
        Map<String, Integer> currentTurns = turnCounts(current);
        Map<String, Integer> baselineTurns = turnCounts(baseline);
        boolean sameScale = currentTurns.equals(baselineTurns);

        int compared = 0;
        int unreadable = 0;
        for (Map.Entry<String, Kind> entry : METRICS.entrySet()) {
            String path = entry.getKey();
            Kind kind = entry.getValue();
            double now = read(current, path);
            double before = read(baseline, path);
            boolean nowReadable = !Double.isNaN(now);
            boolean beforeReadable = !Double.isNaN(before);
            if (!nowReadable && !beforeReadable) {
                unreadable++;
                continue;
            }
            if (nowReadable != beforeReadable) {
                // ★ 站 84：只有一边有这个指标 ⇒ 形状不一致（基线太旧？或传错了对象）
                //   ⇒ 【不许静默跳过】：跳过 = 这个指标从此不设防
                out.add(new Degradation(path, nowReadable ? now : 0, beforeReadable ? before : 0, 0,
                        "★ 两边形状不一致：只有一边有这个指标（基线太旧？或参数形状传错了）"));
                continue;
            }
            compared++;
            double threshold = thresholdOf(kind, path, current, noiseTable);
            if (kind == Kind.COST && threshold > 1.0d) {
                // ★ 站 84：成本阈值是【相对】的；噪声表里若填了绝对毫秒差 ⇒ 单位不一致
                //   ⇒ 阈值会变成几百倍 ⇒ 成本门禁静默失效 ⇒ 必须显式失败
                out.add(new Degradation(path, now, before, threshold,
                        "★ 成本指标的噪声不是相对值（阈值 >100%）⇒ 单位不一致，阈值不可信"));
                continue;
            }
            boolean degraded = switch (kind) {
                case COST -> now > before * (1 + threshold) + EPS;
                case HARM_RATE -> now > before + threshold + EPS;
                default -> now < before - threshold - EPS;
            };
            if (degraded) {
                out.add(new Degradation(path, now, before, threshold, verdictOf(kind)));
            }
        }
        if (!sameScale) {
            out.add(new Degradation(SCALE_METRIC, 0, 0, 0,
                    "口径不一致：当前 " + currentTurns + " vs 基线 " + baselineTurns
                            + " ⇒ 用例规模不一样，比出来的差全是假的，不许比"));
        }
        if (compared == 0) {
            out.add(new Degradation(COMPARABLE_METRIC, 0, 0, 0,
                    "无法比较：current/baseline 里一个可比较的指标都没找到"
                            + "（★ 大概率是把报告对象当指标对象传了，或路径对不上）"));
        }
        String source = noiseTable == null || noiseTable.isEmpty()
                ? "内置默认阈值（未提供实测噪声表）"
                : "★ 实测噪声表驱动（阈值 = max(实测噪声, 一条用例) × 系数；质量 ×"
                        + QUALITY_COEFFICIENT + "，成本 ×" + COST_COEFFICIENT + "）";
        return new Comparison(out, compared, unreadable, currentTurns, baselineTurns, sameScale, source);
    }

    /** 阈值解析（按类别 or 按实测噪声）。 */
    @FunctionalInterface
    private interface ThresholdResolver {
        double of(String path, Kind kind);
    }

    /** 比较核心（不含元校验）。 */
    private static List<Degradation> compareCore(Map<String, Object> current,
                                                 Map<String, Object> baseline,
                                                 ThresholdResolver resolver) {
        List<Degradation> out = new ArrayList<>();
        if (current == null || baseline == null) {
            return out;
        }
        for (Map.Entry<String, Kind> entry : METRICS.entrySet()) {
            String path = entry.getKey();
            Kind kind = entry.getValue();
            double now = read(current, path);
            double before = read(baseline, path);
            if (Double.isNaN(now) || Double.isNaN(before)) {
                continue;
            }
            double threshold = resolver.of(path, kind);
            boolean degraded = switch (kind) {
                case COST -> now > before * (1 + threshold) + EPS;
                case HARM_RATE -> now > before + threshold + EPS;
                default -> now < before - threshold - EPS;
            };
            if (degraded) {
                out.add(new Degradation(path, now, before, threshold, verdictOf(kind)));
            }
        }
        return out;
    }

    /** 某类指标的默认阈值。 */
    public static double thresholdOf(Kind kind) {
        if (kind == Kind.COST) {
            return COST_THRESHOLD;
        }
        return kind == Kind.STRICT_QUALITY ? STRICT_QUALITY_THRESHOLD : LOOSE_QUALITY_THRESHOLD;
    }

    /**
     * ★ 站 84：某个指标这次的阈值。
     *
     * <p>噪声表里有 ⇒ <b>max(实测噪声, 一条用例) × 系数</b>；
     * 没有 ⇒ 回落到该类别的默认阈值。</p>
     */
    static double thresholdOf(Kind kind, String path, Map<String, Object> current, NoiseTable noiseTable) {
        double measured = noiseTable == null ? Double.NaN : noiseTable.of(path);
        if (Double.isNaN(measured)) {
            return thresholdOf(kind);
        }
        if (kind == Kind.COST) {
            return measured * COST_COEFFICIENT;
        }
        return Math.max(measured, resolutionOf(current, path)) * QUALITY_COEFFICIENT;
    }

    /** 该指标所在组的「一条用例」占多少比例。 */
    static double resolutionOf(Map<String, Object> root, String path) {
        return resolution(turnsFor(root, path));
    }

    /** 该指标所在组的轮次数（{@code treated.xxx} ⇒ treated.turns；否则 root.turns）。 */
    static int turnsFor(Map<String, Object> root, String path) {
        int dot = path.indexOf('.');
        if (dot < 0) {
            return (int) read(root, "turns");
        }
        return (int) read(root, path.substring(0, dot) + ".turns");
    }

    /**
     * ★ 站 84：<b>口径指纹</b>（轮次数）。
     *
     * <p>意图评测的对象有根部的 {@code turns}；派单评测的对象有
     * {@code treated.turns} / {@code control.turns} ⇒ 两种都收。</p>
     */
    public static Map<String, Integer> turnCounts(Map<String, Object> root) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (root == null) {
            return out;
        }
        for (String key : new String[]{"turns", "treated.turns", "control.turns"}) {
            double value = read(root, key);
            if (!Double.isNaN(value)) {
                out.put(key, (int) value);
            }
        }
        return out;
    }

    /** 从口径指纹里取主轮次数（没有根 turns 就取最小的一组 ⇒ 保守）。 */
    public static int turnsOf(Map<String, Integer> turnCounts) {
        if (turnCounts == null || turnCounts.isEmpty()) {
            return 0;
        }
        Integer root = turnCounts.get("turns");
        if (root != null) {
            return root;
        }
        int min = Integer.MAX_VALUE;
        for (Integer value : turnCounts.values()) {
            min = Math.min(min, value);
        }
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    private static String verdictOf(Kind kind) {
        return switch (kind) {
            case COST -> "成本指标上涨";
            case HARM_RATE -> "★「越少越好」的指标变多了（误伤率上升）";
            default -> "质量指标退化";
        };
    }

    /** 按 {@code a.b} 路径读一个数（读不到 ⇒ NaN）。 */
    static double read(Map<String, Object> root, String path) {
        Object cursor = root;
        for (String part : path.split("\\.")) {
            if (!(cursor instanceof Map<?, ?> map)) {
                return Double.NaN;
            }
            cursor = map.get(part);
        }
        if (cursor instanceof Number number) {
            return number.doubleValue();
        }
        return Double.NaN;
    }
}
