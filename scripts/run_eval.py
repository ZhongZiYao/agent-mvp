#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 31：跑黄金集评测（RagEvalRealCheck）并把原始输出存档。

为什么要有这个脚本
------------------
① **classpath 46 KB 撞 Windows 命令行 32 KB 上限** ⇒ 必须走 @argfile；
② **Windows 控制台把 UTF-8 的 ✔/✗ 打成 "?"** ⇒ 存档时要把 stdout 编码钉成 UTF-8
   （`-Dstdout.encoding=UTF-8`），否则日志里的判据符号全丢；
③ 各次测量（基线 / 新管线 / 富文档 / 整篇不分块）要能逐次留档，供文档引用。

用法：
    python scripts/run_eval.py --log docs/notes/station31-evals/armA.log
    python scripts/run_eval.py --tag armB --no-save      # 只看结果不留档
"""

from __future__ import annotations

import argparse
import io
import os
import pathlib
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent
PROJECT = HERE.parent
CP_FILE = PROJECT / "target" / "cp-run.txt"
CLASSES = PROJECT / "target" / "classes"
JAVA = os.environ.get("JAVA_HOME", r"D:\Program Files\JAVA\jdk-21")
JAVA_BIN = pathlib.Path(JAVA) / "bin" / "java.exe"


def build_argfile() -> pathlib.Path:
    if not CP_FILE.exists():
        sys.exit("找不到 target/cp-run.txt —— 先跑 mvn -pl mvp-app -am dependency:build-classpath -Dmdep.outputFile=target/cp-run.txt")
    cp = CP_FILE.read_text(encoding="utf-8").strip().replace("\\", "/")
    value = ("mvp-app/target/classes;" + cp) if CLASSES.is_dir() else cp
    out = PROJECT / "target" / "eval-args.txt"
    out.write_text(
        "-cp\n\"%s\"\n-Dstdout.encoding=UTF-8\n-Dstderr.encoding=UTF-8\n"
        "com.example.mvp.app.diagnostics.RagEvalRealCheck\n" % value,
        encoding="utf-8", newline="\n")
    return out


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--log", help="原始输出存档路径")
    parser.add_argument("--tag", default="eval", help="存档文件名的标识")
    parser.add_argument("--no-save", action="store_true")
    args = parser.parse_args()

    argfile = build_argfile()
    cmd = [str(JAVA_BIN), "@" + str(argfile)]
    print("运行：", " ".join(cmd), flush=True)
    proc = subprocess.run(cmd, cwd=PROJECT, capture_output=True)
    output = (proc.stdout or b"").decode("utf-8", errors="replace") + \
             (proc.stderr or b"").decode("utf-8", errors="replace")

    print(output)
    print("退出码：", proc.returncode)

    if not args.no_save:
        target = pathlib.Path(args.log) if args.log else \
            PROJECT / "docs" / "interview" / "station31-evals" / (args.tag + ".log")
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(output, encoding="utf-8", newline="\n")
        print("已存档：", target)
    return proc.returncode


if __name__ == "__main__":
    raise SystemExit(main())
