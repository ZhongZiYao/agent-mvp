package com.example.mvp.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 81：<b>评测基线对比</b>（把一次性测量变成可重复的门禁）。
 *
 * <h3>为什么要有它</h3>
 * <p>一次评测跑出来的数是<b>快照</b>，不是<b>门禁</b> ——
 * 下次改了代码，谁知道指标是退化了还是模型随机波动？</p>
 * <p>⇒ 这一站让评测脚本可以带 {@code --baseline}：跑完自动与基线比，
 * <b>退化超阈值就以非 0 退出</b> ⇒ 评测从此可以进 CI。</p>
 *
 * <h3>★ 阈值怎么定（这是本站最关键的一步）</h3>
 * <p>阈值<b>不能拍脑袋</b>：模型是非确定性的，同一份代码跑两遍指标也会差。
 * ⇒ 站 81 先<b>量出噪声底</b>（同一版本连跑两次，看指标波动），
 * 再据此定阈值；<b>阈值必须大于噪声</b>，否则门禁天天误报。</p>
 *
 * <h3>比哪些指标</h3>
 * <ul>
 *   <li><b>rubric 通过率</b>（treated / control）—— 质量的主指标；</li>
 *   <li><b>宽松答对率</b>（treated / control）；</li>
 *   <li><b>平均整轮耗时</b> —— 成本回归（涨太多要拦）；</li>
 *   <li>★ <b>不比派单率</b>：派单默认关（站 80）⇒ 它的波动主要来自开关，
 *       拿它当门禁会天天误报。</li>
 * </ul>
 */
public final class EvalBaselineComparator {

    /**
     * 一条退化判定（指标名 + 当前值 + 基线值 + 阈值 + 结论）。
     */
    public record Degradation(String metric, double current, double baseline, double threshold, String verdict) {
    }

    /**
     * ★ 站 81：阈值<b>按实测噪声定</b>，不拍脑袋。
     *
     * <p>★ 噪声是怎么量的：<b>同一份代码连跑两遍</b>（run2 vs run3 vs run4），
     * 看同一个指标差多少 ⇒ 阈值必须<b>大于噪声</b>，否则门禁天天误报。</p>
     *
     * <table border="1">
     *   <caption>站 81 实测噪声（12 条用例）</caption>
     *   <tr><th>指标</th><th>实测噪声</th><th>阈值</th><th>说明</th></tr>
     *   <tr><td>宽松答对率</td><td>0.083（三次对比：0.917/0.917/1.0）</td><td>0.09</td>
     *       <td>粗判据、噪声=一条用例 ⇒ 阈值必须 &gt; 一条用例</td></tr>
     *   <tr><td>rubric 通过率</td><td><b>0.083 ~ 0.25</b></td><td>0.25</td>
     *       <td>★ 细判据但<b>不稳</b> ⇒ 阈值必须大（一条判错就是 1/12 = 0.083）</td></tr>
     *   <tr><td>平均整轮耗时</td><td>19.5%</td><td>0.30</td><td>模型慢快波动大</td></tr>
     *   <tr><td>派单率</td><td>1 → 3 次</td><td>—（不比）</td>
     *       <td>★ 波动主要来自开关 ⇒ 拿它当门禁必误报</td></tr>
     * </table>
     *
     * <p>★ 由此得出一条硬结论：<b>12 条用例的分辨率是 1/12 = 8.3%</b>
     * ⇒ 任何小于一个用例的差异都<b>不可解释</b>。
     * ⇒ 站 79 那个「rubric 增益 −16.7%」<b>落在噪声范围内</b>
     * ⇒ <b>不能说「派单有害」</b>，只能说「没有看到增益」。</p>
     *
     * <p>★ 而成本方向是<b>稳的</b>：三次跑的「派单成本增益」分别是
     * +45% / +65% / +27% ⇒ <b>方向一致为正</b>（幅度不稳，方向稳）
     * ⇒ 「派单更贵」这个结论站得住；「派单更差」站不住。</p>
     */
    public static final double STRICT_QUALITY_THRESHOLD = 0.25d;
    /**
     * 宽松质量阈值：0.09 —— ★ 必须【大于一条用例】(1/12 = 0.083)，
     * 否则「多判错一条」就会误报（实测该指标噪声上界也是 0.083）。
     */
    public static final double LOOSE_QUALITY_THRESHOLD = 0.09d;
    public static final double COST_THRESHOLD = 0.30d;

    /** 指标类别。 */
    public enum Kind {
        /** 细判据质量指标（rubric 通过率）：噪声大 ⇒ 阈值大。 */
        STRICT_QUALITY,
        /** 粗判据质量指标（宽松答对率）：实测噪声为 0 ⇒ 阈值可以小。 */
        LOOSE_QUALITY,
        /** 成本指标（平均整轮耗时）：只怕涨，不怕跌。 */
        COST
    }

    /** 要比较的指标（路径 → 类别）。 */
    private static final Map<String, Kind> METRICS = new LinkedHashMap<>();

    static {
        METRICS.put("treated.rubricPassRate", Kind.STRICT_QUALITY);
        METRICS.put("control.rubricPassRate", Kind.STRICT_QUALITY);
        METRICS.put("treated.answerRate", Kind.LOOSE_QUALITY);
        METRICS.put("control.answerRate", Kind.LOOSE_QUALITY);
        METRICS.put("treated.avgCostMs", Kind.COST);
        METRICS.put("control.avgCostMs", Kind.COST);
    }

    /**
     * ★ 评测的<b>分辨率</b>：一条用例占多少比例。
     *
     * <p>★ 为什么要有这个数：12 条用例 ⇒ 一条判错就是 8.3% ⇒
     * <b>任何小于一个用例的差异都不可解释</b>。
     * ⇒ 把分辨率写进评测输出，别人就不会把 0.083 的波动当成「退化了」。</p>
     */
    public static double resolution(int turns) {
        return turns <= 0 ? 0d : 1.0d / turns;
    }

    private EvalBaselineComparator() {
    }

    /**
     * 比较当前指标与基线。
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
            double threshold = thresholdOf(kind);
            boolean degraded = kind == Kind.COST
                    ? (now > before * (1 + threshold))
                    : (now < before - threshold);
            if (degraded) {
                out.add(new Degradation(path, now, before, threshold,
                        kind == Kind.COST ? "成本指标上涨" : "质量指标退化"));
            }
        }
        return out;
    }

    /** 某类指标的阈值。 */
    public static double thresholdOf(Kind kind) {
        if (kind == Kind.COST) {
            return COST_THRESHOLD;
        }
        return kind == Kind.STRICT_QUALITY ? STRICT_QUALITY_THRESHOLD : LOOSE_QUALITY_THRESHOLD;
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

    /** 默认阈值的比较（阈值按实测噪声定，见类注释）。 */
    public static List<Degradation> compare(Map<String, Object> current, Map<String, Object> baseline) {
        return compare(current, baseline, STRICT_QUALITY_THRESHOLD, COST_THRESHOLD);
    }
}
