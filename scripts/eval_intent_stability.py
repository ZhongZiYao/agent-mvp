#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""★ 站 89：★ 意图分类的【稳定性】分析（多次运行 ⇒ 哪些题在抖）。

【为什么要有这个脚本】
「分类准确率」这个数把三种东西混在一起：
  ① 标注的锅   —— 争议题（站 89 已把 intent-28 标出来）
  ② 模型的抖动 —— 同一道题，有时对有时错
  ③ 真不会     —— 稳定地判错
而**单次运行看不出 ② 和 ③ 的区别**（两者都是「这一条错了」）。

⇒ 这个脚本读**多份**评测报告，对每道题统计：
  · 它被判成过几个不同的意图（>1 ⇒ 抖动）
  · 每次的判定是否一致（一致 ⇒ 稳定）
  · 判定与人工标注是否一致（一致 ⇒ 「稳定地对」/「稳定地错」）

【用法】
    python scripts/eval_intent_stability.py \
        --reports docs/notes/station82-evals/report-run8.json \
                  docs/notes/station82-evals/report-run9.json \
                  docs/notes/station82-evals/report-run10.json \
        --out docs/notes/station89-evals/stability.json
"""

import argparse
import json
from collections import OrderedDict
from pathlib import Path

PROJECT = Path(__file__).resolve().parents[1]


def load(path):
    full = Path(path)
    if not full.is_absolute():
        full = PROJECT / path
    report = json.load(open(full, encoding="utf-8"))
    return report.get("details") or []


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--reports", nargs="+", required=True, help="多份评测报告 JSON")
    parser.add_argument("--out", required=True, help="稳定性报告输出路径")
    # ★ 站 92：标注争议的用例由外部给出 ——
    #   存档报告（run2~run9）是站 89 加 ambiguous 字段【之前】跑的 ⇒ 里面没有这个标记
    #   ⇒ 争议集合必须显式传进来，否则「稳定判错里有几条是标注争议」永远算成 0。
    parser.add_argument("--ambiguous", default="",
                        help="标注有争议的用例号（逗号分隔），例如 intent-28")
    args = parser.parse_args()
    ambiguous = {x.strip() for x in args.ambiguous.split(",") if x.strip()}

    per_case = OrderedDict()
    runs = len(args.reports)
    for path in args.reports:
        for row in load(path):
            case_id = row.get("caseId")
            if not case_id:
                continue
            entry = per_case.setdefault(case_id, {
                "expectedIntent": row.get("expectedIntent"),
                "ambiguous": bool(row.get("ambiguous")) or case_id in ambiguous,
                "judgements": [],
                "degraded": 0,
            })
            entry["judgements"].append(row.get("classifiedIntent"))
            if not row.get("classifiedIntent"):
                entry["degraded"] += 1

    rows = []
    stable_correct = 0
    stable_wrong = 0
    unstable = 0
    degraded_only = 0
    for case_id, entry in per_case.items():
        judgements = entry["judgements"]
        distinct = {j for j in judgements if j}
        degraded = entry["degraded"]
        expected = entry["expectedIntent"]
        if not distinct:
            kind = "全部降级"
            degraded_only += 1
        elif len(distinct) > 1:
            kind = "★不稳定（抖动）"
            unstable += 1
        elif distinct == {expected}:
            kind = "稳定判对"
            stable_correct += 1
        else:
            kind = "★稳定判错"
            stable_wrong += 1
        rows.append({
            "caseId": case_id,
            "expectedIntent": expected,
            "ambiguous": entry["ambiguous"],
            "kind": kind,
            "distinctJudgements": sorted(distinct),
            "degradedRuns": degraded,
            "runs": runs,
        })

    decided = len(per_case) - degraded_only
    out = {
        "口径": "★ 站 89：多次运行的逐题判定稳定性"
                + "（抖动 = 同一题被判成过不止一个意图；"
                + "稳定判错 = 每次都判成同一个且与标注不符）",
        "runs": runs,
        "cases": len(per_case),
        "stableCorrect": stable_correct,
        "stableWrong": stable_wrong,
        "unstable": unstable,
        "degradedOnly": degraded_only,
        "summary": {
            "稳定判对率": round(stable_correct / len(per_case), 4) if per_case else 0,
            "不稳定占比": round(unstable / len(per_case), 4) if per_case else 0,
            "稳定判错（其中标注争议的）": sum(1 for r in rows
                                  if r["kind"] == "★稳定判错" and r["ambiguous"]),
        },
        "rows": rows,
    }
    out_path = Path(args.out)
    if not out_path.is_absolute():
        out_path = PROJECT / out_path
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")

    print("稳定性报告已写入：%s" % out_path)
    print("用例 %d 条（跑 %d 遍）" % (len(per_case), runs))
    print("  稳定判对 %d / 稳定判错 %d / 不稳定 %d / 全降级 %d"
          % (stable_correct, stable_wrong, unstable, degraded_only))
    for row in rows:
        if row["kind"] != "稳定判对":
            print("  %-11s 期望=%-11s %-16s 判成过 %s（降级 %d 次）%s"
                  % (row["caseId"], row["expectedIntent"], row["kind"],
                     row["distinctJudgements"], row["degradedRuns"],
                     "【标注争议】" if row["ambiguous"] else ""))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
