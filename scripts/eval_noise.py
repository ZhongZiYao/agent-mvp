#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""★ 站 84：从多份评测报告算出「实测噪声表」。

【为什么要有这个脚本】
评测门禁的阈值必须由**实测噪声**驱动（站 81 的教训：一次 A/B 只跑一遍，
结论可能落在噪声内）。而噪声表如果靠手写，换评测集/换模型时**必错**
—— 数字必须能重算出来，才能算可核对。

【口径】
· 输入是评测报告 JSON（脚本存档的 report-*.json）；
· 取报告里的 **metrics 对象**（report["metrics"]，没有就整份当指标对象）；
· 把它摊平成「点分路径 → 数值」（如 treated.rubricPassRate / classificationAccuracy）；
· 噪声 = 所有报告两两之间 |差值| 的**最大值**（三份报告比两份更保守）；
· 附带给出一条用例的分辨率（1/用例数）—— 阈值不得低于它。

【用法】
    python scripts/eval_noise.py \
        --reports docs/notes/station82-evals/report-run2.json \
                  docs/notes/station82-evals/report-run3.json \
        --out docs/notes/station84-evals/noise.json
"""

import argparse
import itertools
import json
import os
from pathlib import Path

PROJECT = Path(__file__).resolve().parents[1]


def flatten(obj, prefix=""):
    """把指标对象摊平成 {点分路径: 数值}。"""
    out = {}
    if isinstance(obj, dict):
        for key, value in obj.items():
            path = "%s.%s" % (prefix, key) if prefix else str(key)
            out.update(flatten(value, path))
    elif isinstance(obj, bool):
        pass
    elif isinstance(obj, (int, float)):
        out[prefix] = float(obj)
    return out


def metrics_of(report):
    """取报告里的指标对象。"""
    if isinstance(report, dict) and "metrics" in report:
        return report["metrics"]
    return report


def turns_of(flat):
    """用例数（根 turns 优先；派单报告取 treated.turns）。"""
    for key in ("turns", "treated.turns", "control.turns"):
        if key in flat:
            return int(flat[key])
    return 0


# ★ 成本类指标的阈值是【相对】的（涨了百分之几）⇒ 噪声也必须存相对值。
#   绝对毫秒差（3969）填进相对阈值 ⇒ 阈值变成 595350% ⇒ 成本门禁静默失效。
RELATIVE_METRICS = ("avgCostMs", "avgTokens")


def is_relative(path):
    """这个指标的噪声该存相对值还是绝对值。"""
    leaf = path.split(".")[-1]
    return leaf in RELATIVE_METRICS


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--reports", nargs="+", required=True,
                        help="两份以上的评测报告 JSON（同一份代码连跑出来的）")
    parser.add_argument("--out", required=True, help="噪声表输出路径")
    parser.add_argument("--label", default="", help="口径说明（会写进输出文件）")
    args = parser.parse_args()

    flats = []
    sources = []
    for path in args.reports:
        full = Path(path)
        if not full.is_absolute():
            full = PROJECT / path
        report = json.load(open(full, encoding="utf-8"))
        flats.append(flatten(metrics_of(report)))
        sources.append(os.path.basename(str(full)))

    # 噪声 = 所有两两组合里的最大差值
    noise = {}
    for a, b in itertools.combinations(range(len(flats)), 2):
        for path in set(flats[a]) & set(flats[b]):
            diff = abs(flats[a][path] - flats[b][path])
            if is_relative(path):
                # 相对噪声：分母取两边的较大值（对称，不受报告先后顺序影响）
                base = max(abs(flats[a][path]), abs(flats[b][path]))
                diff = diff / base if base > 0 else diff
            noise[path] = round(max(noise.get(path, 0.0), diff), 6)

    turns = turns_of(flats[0])
    resolution = round(1.0 / turns, 6) if turns else 0.0

    out = {
        "口径": args.label or ("%d 份评测报告（%s）两两对比的实测波动"
                               % (len(flats), "、".join(sources))),
        "来源": sources,
        "turns": turns,
        "resolution": resolution,
        "noise": noise,
        "说明": "★ 阈值 = max(实测噪声, 一条用例) × 系数（质量 ×1.0、成本 ×1.5）；"
                "噪声表里没有的指标回落到内置默认阈值。"
                "换评测集或换模型后要重量噪声并更新本文件（用 scripts/eval_noise.py，别手写）。",
    }
    out_path = Path(args.out)
    if not out_path.is_absolute():
        out_path = PROJECT / out_path
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")

    print("噪声表已写入：%s" % out_path)
    print("用例数 %d ⇒ 一条用例 = %.4f（阈值不得低于它）" % (turns, resolution))
    for path in sorted(noise):
        print("  %-28s %.4f" % (path, noise[path]))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
