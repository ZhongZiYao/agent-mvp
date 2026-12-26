#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 31：一条命令走完「重灌语料 → 重建向量索引 → 重测黄金集」。

为什么要有这个脚本
------------------
站 31 的对照实验要跑四档（A / B / C / C2），每档都是同一串三步：

    ① scripts/SeedCorpus.java   写块行（走站 30 的结构化切块管线）
    ② 重启应用                  KnowledgeIngestRunner 用生产代码重建向量表
    ③ scripts/run_eval.py       跑 108 条黄金集并存档

把这三步封成一条命令，四档之间的差别就只剩参数（--profile / --budget），
不会因为「某次忘了重启 ⇒ 向量表还是上一档的」而污染结论。

用法：
    python scripts/reseed.py --profile full --budget 1024 --tag armC
    python scripts/reseed.py --profile base --budget 1024 --tag armB
    python scripts/reseed.py --profile full --budget whole --tag armC2
    python scripts/reseed.py --dry-run --profile full          # 只切不写
"""

from __future__ import annotations

import argparse
import os
import pathlib
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent
PROJECT = HERE.parent
JAVA = pathlib.Path(os.environ.get("JAVA_HOME", r"D:\Program Files\JAVA\jdk-21")) / "bin" / "java.exe"
CORPUS = PROJECT / "src" / "main" / "resources" / "corpus" / "policies"
EVAL_LOG_DIR = PROJECT / "docs" / "interview" / "station31-evals"


def yml_max_chars() -> int:
    """从 application.yml 读 mvp.rag.chunk.max-chars —— 与生产同源，避免语料与配置漂移。"""
    import re
    yml = (PROJECT / "src" / "main" / "resources" / "application.yml").read_text(encoding="utf-8")
    m = re.search(r"max-chars:\s*\$\{MVP_RAG_MAX_CHARS:(\d+)\}", yml)
    return int(m.group(1)) if m else 1024


def seed_argfile(profile: str, budget: str, dry_run: bool, max_chars: int) -> pathlib.Path:
    cp = (PROJECT / "target" / "cp-run.txt").read_text(encoding="utf-8").strip().replace("\\", "/")
    classes = "mvp-app/target/classes;" if (PROJECT / "mvp-app" / "target" / "classes").is_dir() else ""
    # ★ 语料目录用【相对路径 + 正斜杠】：argfile 里反斜杠是转义符，
    #   而带空格的绝对路径（E:\Program Files\...）会被拆成两个参数。
    corpus_arg = "mvp-app/src/main/resources/corpus/policies"
    lines = ["-cp", '"%s%s"' % (classes, cp),
             "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
             "scripts/SeedCorpus.java", corpus_arg, "--profile", profile, "--budget", budget,
             "--max-chars", str(max_chars)]
    if dry_run:
        lines.append("--dry-run")
    out = PROJECT / "target" / "seed-args.txt"
    out.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    return out


def run(cmd: list[str], **kwargs) -> int:
    print("▶ " + " ".join(str(c) for c in cmd), flush=True)
    return subprocess.run(cmd, cwd=str(PROJECT), **kwargs).returncode


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--profile", default="full", choices=["full", "base", "plain"])
    parser.add_argument("--budget", default="1024", choices=["1024", "whole"])
    parser.add_argument("--max-chars", type=int, default=None,
                        help="块的目标大小（默认读 application.yml 的 mvp.rag.chunk.max-chars）")
    parser.add_argument("--tag", default="run", help="存档日志名（docs/notes/station31-evals/<tag>.log）")
    parser.add_argument("--dry-run", action="store_true", help="只切块统计，不写库、不重启、不评测")
    parser.add_argument("--no-eval", action="store_true", help="只重灌，不跑评测")
    args = parser.parse_args()

    max_chars = args.max_chars or yml_max_chars()
    argfile = seed_argfile(args.profile, args.budget, args.dry_run, max_chars)
    code = run([str(JAVA), "@" + str(argfile)])
    if code != 0:
        return code
    if args.dry_run:
        return 0

    print("▶ 重启应用（重建向量索引）｜maxChars=%d" % max_chars, flush=True)
    code = run([sys.executable, str(HERE / "restart_app.py"), "--wait", "180"])
    if code != 0:
        return code
    if args.no_eval:
        return 0

    print("▶ 跑黄金集评测", flush=True)
    EVAL_LOG_DIR.mkdir(parents=True, exist_ok=True)
    return run([sys.executable, str(HERE / "run_eval.py"),
                "--log", str(EVAL_LOG_DIR / (args.tag + ".log"))])


if __name__ == "__main__":
    raise SystemExit(main())
