#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 31：扫描检索侧阈值（只量【调过集】，holdout 整个不跑）。

为什么要有这个脚本
------------------
站 31 实测到：语料从「手写行」换成「走切块管线的文档」后，
**向量路的相似度整体下沉**（文档标题进了向量文本 ⇒ 相似度 -0.002 ~ -0.031），
有几条候选因此跌破绝对阈值 0.65 ⇒ 召回直接空掉。

★ 这时该做的不是「把门槛改小让门禁变绿」，而是
  ① 先把检索侧的阈值**在调过集上量一遍**（阈值是检索参数，不是门禁）；
  ② 再把**验收门禁**按新语料重新登记（站 25/27 的老规矩：语料一换，门槛必须重量）。

★ **扫描必须只看调过集**：提示词/阈值是对着评测集调的，
  拿 holdout 那一半来挑阈值 = 用没调过的那一半当训练集 ⇒ 数字虚高。
  （评测程序自带 `RAG_EVAL_TUNING_ONLY=true` 做这件事。）

用法：
    python scripts/scan_threshold.py --values 0.45,0.50,0.55,0.60,0.65
"""

from __future__ import annotations

import argparse
import os
import pathlib
import re
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent
PROJECT = HERE.parent
JAVA = pathlib.Path(os.environ.get("JAVA_HOME", r"D:\Program Files\JAVA\jdk-21")) / "bin" / "java.exe"

ROW = re.compile(r"^(向量路（裁剪后）|关键词路（IDF 2-gram）|混合路（RRF 融合）|池路（只放大候选池）|★ 精排路（\+LLM 精排）)\s+(\d+)/(\d+)\s+(\d+)/(\d+)")


def build_argfile() -> pathlib.Path:
    cp = (PROJECT / "target" / "cp-run.txt").read_text(encoding="utf-8").strip().replace("\\", "/")
    classes = "mvp-app/target/classes;" if (PROJECT / "mvp-app" / "target" / "classes").is_dir() else ""
    out = PROJECT / "target" / "eval-args.txt"
    out.write_text('-cp\n"%s%s"\n-Dstdout.encoding=UTF-8\n-Dstderr.encoding=UTF-8\n'
                   "com.example.mvp.app.diagnostics.RagEvalRealCheck\n" % (classes, cp),
                   encoding="utf-8", newline="\n")
    return out


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--values", default="0.45,0.50,0.55,0.60,0.65", help="向量路绝对阈值")
    parser.add_argument("--margin", default=None, help="同时固定相对差值（默认沿用 yml）")
    parser.add_argument("--keyword-values", default=None,
                        help="关键词路 IDF 下限（逗号分隔）——与 --values 组合扫描")
    parser.add_argument("--out", default=None, help="存档路径")
    args = parser.parse_args()

    argfile = build_argfile()
    values = [v.strip() for v in args.values.split(",") if v.strip()]
    keyword_values = ([v.strip() for v in args.keyword_values.split(",") if v.strip()]
                      if args.keyword_values else [None])

    print("扫描（只看调过集，holdout 整个不跑）：")
    rows: dict[tuple, list[str]] = {}
    for keyword_value in keyword_values:
        for value in values:
            env = dict(os.environ)
            env["RAG_SCORE_THRESHOLD"] = value
            env["RAG_EVAL_TUNING_ONLY"] = "true"
            if args.margin:
                env["RAG_SCORE_MARGIN"] = args.margin
            if keyword_value:
                env["RAG_KEYWORD_MIN_SCORE"] = keyword_value
            proc = subprocess.run([str(JAVA), "@" + str(argfile)], cwd=str(PROJECT),
                                  env=env, capture_output=True)
            out = (proc.stdout or b"").decode("utf-8", errors="replace") + \
                  (proc.stderr or b"").decode("utf-8", errors="replace")
            hits: list[str] = []
            fps: list[str] = []
            for line in out.splitlines():
                m = ROW.match(line.strip())
                if m:
                    hits.append(m.group(2) + "/" + m.group(3))
                    fps.append(m.group(4))
            if not hits:
                print("✗ 阈值 %s（关键词 %s）这一轮没跑出结果（看日志）" % (value, keyword_value))
                continue
            rows[(value, keyword_value)] = hits
            print("  向量阈值 %s ｜ 关键词下限 %s：向量 %s ｜ 关键词 %s ｜ 混合 %s ｜ 池 %s ｜ 精排 %s ｜ 误召回 %s" % (
                value, keyword_value or "（yml 默认 1.6）",
                hits[0], hits[1], hits[2], hits[3], hits[4], ",".join(fps)))

    if rows:
        print()
        print("%-10s %-12s %-10s %-10s %-10s %-10s %-10s" % (
            "向量阈值", "关键词下限", "向量", "关键词", "混合", "池", "精排"))
        for (value, keyword_value), hits in rows.items():
            print("%-10s %-12s %-10s %-10s %-10s %-10s %-10s" % (
                value, keyword_value or "1.6(默认)", *hits))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
