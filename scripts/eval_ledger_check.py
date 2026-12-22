#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""★ 站 92：★ 校验结论台账里的每个数字（台账不许悄悄过期）。

【为什么要有这个】
站 91 的台账（docs/notes/eval-ledger.md）是人写的汇总文档，
而它的【证据文件】是评测跑出来的 JSON ⇒ 两者会漂移：
报告重跑一次、或口径改了，台账上的数字就变成「没人验证过的旧数字」。

⇒ 这一站给台账配一份【机器可读的断言清单】（eval-ledger.claims.json）：
每条断言声明「证据文件里的某个路径必须等于某个值」
⇒ 本脚本逐条重算并比对 ⇒ **对不上就非 0 退出** ⇒ 台账过期会被发现。

【用法】
    python scripts/eval_ledger_check.py
    python scripts/eval_ledger_check.py --claims docs/notes/eval-ledger.claims.json
"""

import argparse
import json
from pathlib import Path

PROJECT = Path(__file__).resolve().parents[1]
NOTES = PROJECT / "docs" / "notes"
DEFAULT_CLAIMS = NOTES / "eval-ledger.claims.json"
TOLERANCE = 1e-6


def read_path(root, path):
    """按点分路径读一个值（读不到 ⇒ None）。"""
    cursor = root
    for part in path.split("."):
        if isinstance(cursor, dict) and part in cursor:
            cursor = cursor[part]
        elif isinstance(cursor, list) and part.isdigit() and int(part) < len(cursor):
            cursor = cursor[int(part)]
        else:
            return None
    return cursor


def same(expected, actual):
    if isinstance(expected, (int, float)) and isinstance(actual, (int, float)):
        return abs(float(expected) - float(actual)) <= TOLERANCE
    return expected == actual


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--claims", default=str(DEFAULT_CLAIMS))
    parser.add_argument("--ledger", default=str(NOTES / "eval-ledger.md"))
    args = parser.parse_args()

    claims_path = Path(args.claims)
    if not claims_path.is_absolute():
        claims_path = PROJECT / claims_path
    doc = json.load(open(claims_path, encoding="utf-8"))
    ledger_text = ""
    ledger_path = Path(args.ledger)
    if not ledger_path.is_absolute():
        ledger_path = PROJECT / ledger_path
    if ledger_path.exists():
        ledger_text = ledger_path.read_text(encoding="utf-8")

    cache = {}
    failures = []
    print("=== 台账数字校验 ===")
    for claim in doc.get("claims") or []:
        evidence = claim.get("证据")
        if evidence not in cache:
            path = NOTES / evidence
            if not path.exists():
                cache[evidence] = None
            else:
                cache[evidence] = json.load(open(path, encoding="utf-8"))
        data = cache[evidence]
        if data is None:
            failures.append("%s：证据文件不存在（%s）" % (claim.get("id"), evidence))
            print("  [FAIL] %-28s 证据文件不存在：%s" % (claim.get("id"), evidence))
            continue
        bad = []
        for path, expected in (claim.get("expect") or {}).items():
            actual = read_path(data, path)
            if not same(expected, actual):
                bad.append("%s 期望 %s 实得 %s" % (path, expected, actual))
        in_ledger = claim.get("id") in ledger_text
        if bad:
            failures.append("%s：%s" % (claim.get("id"), "；".join(bad)))
        if not in_ledger:
            failures.append("%s：台账正文里没提到这个断言 id" % claim.get("id"))
        status = "FAIL" if bad else ("PASS" if in_ledger else "FAIL")
        if not in_ledger:
            status = "FAIL"
        print("  [%s] %-28s %s" % (status, claim.get("id"), claim.get("结论")))
        for item in bad:
            print("        ★ %s" % item)
        if not in_ledger:
            print("        ★ 台账正文里没提到这个断言 id")

    print()
    if failures:
        print("★ 台账有 %d 处对不上（台账过期了，请更新台账或断言）：" % len(failures))
        for item in failures:
            print("  - %s" % item)
        return 1
    print("✔ 台账的每个数字都能从证据里重算出来（%d 条断言全部一致）" % len(doc.get("claims") or []))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
