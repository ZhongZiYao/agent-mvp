#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""★ 站 84：★ 评测门禁的【自检】（证明这个门禁真的会红）。

【为什么要有这个脚本】
站 84 挖出来的三个坑，本质上都是同一类：
**「门禁看起来在把关，实际上永远放行」**。
而这种 bug 单测抓不到全部形态（单测测的是函数，脚本传参/路径对不对是端到端的事）
⇒ 做成一个可执行的**自检**：对同一个接口喂 5 组构造好的数据，
断言其中 4 组【必须红】、1 组【必须绿】。
⇒ 任何人以后改坏门禁（路径、方向、口径、单位、形状），跑一下这个脚本就知道。

【用法】
    python scripts/eval_gate_selftest.py --port 8098
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import time
import urllib.request

HERE = __import__("pathlib").Path(__file__).resolve().parent
PROJECT = HERE.parent


def http(method, path, body=None, token=None, port=8098):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (port, path), data=data, method=method)
    if data is not None:
        req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req, timeout=120) as resp:
        return json.loads(resp.read().decode("utf-8"))


def cleanup(user):
    tables = ["cs_turn_trace", "cs_tool_call_trace", "cs_message", "cs_chat_satisfaction",
              "cs_badcase", "cs_knowledge_gap", "cs_agent_context_compaction",
              "cs_long_term_memory", "cs_long_term_memory_cursor", "cs_audit_log",
              "cs_logistics_trace", "cs_after_sale_request", "cs_invoice_request",
              "cs_refund", "cs_urge_request", "cs_slot_filling_progress", "cs_complaint",
              "cs_handoff", "cs_order", "cs_member", "cs_user_coupon"]
    arr = ",".join([chr(39) + t + chr(39) for t in tables])
    sql = ("DO $$ DECLARE uids text[]; t text; BEGIN "
           "SELECT array_agg(user_id) INTO uids FROM cs_user WHERE username = %s; "
           "IF uids IS NULL THEN RETURN; END IF; "
           "FOREACH t IN ARRAY ARRAY[%s] LOOP "
           "EXECUTE format(%s, t, uids); END LOOP; "
           "DELETE FROM cs_session WHERE user_id = ANY(uids); "
           "DELETE FROM cs_user WHERE user_id = ANY(uids); END $$;") % (
        chr(39) + user + chr(39), arr, chr(39) + "DELETE FROM %I WHERE user_id = ANY(%L)" + chr(39))
    subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres",
                    "-d", "customer_service", "-c", sql], capture_output=True, text=True)


def intent_metrics(turns=30, accuracy=0.9, coverage=0.9667, rule=0.9,
                   misfire=0.0333, worse=0.1):
    return {"turns": turns, "classificationAccuracy": accuracy,
            "classifiedCoverage": coverage, "ruleCoverage": rule,
            "misfireRate": misfire, "worseThanRuleRate": worse}


def dispatch_metrics(turns=12, rubric=0.75, answer=0.92, cost=10000):
    group = {"turns": turns, "rubricPassRate": rubric, "answerRate": answer, "avgCostMs": cost}
    return {"treated": dict(group), "control": dict(group)}


def check(token, port, current, baseline, noise=None):
    return http("POST", "/api/expert/dispatch/baseline-check",
                {"current": current, "baseline": baseline, "noise": noise},
                token, port)["data"]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8098)
    args = parser.parse_args()
    port = args.port

    user = "gselftest_%d" % int(time.time() % 100000)
    token = http("POST", "/api/auth/register",
                 {"username": user, "password": "probe123456"}, port=port)["data"]["token"]

    results = []
    try:
        # S1 绿：两边一模一样 ⇒ 不该报
        out = check(token, port, intent_metrics(), intent_metrics())
        results.append(("S1 完全相同 ⇒ 必须绿", not out["degraded"], out))

        # S2 红：分类准确率掉 0.1（30 条 ⇒ 超过一条用例的分辨率地板）⇒ 必须报
        out = check(token, port, intent_metrics(accuracy=0.8), intent_metrics(),
                    {"classificationAccuracy": 0.0})
        results.append(("S2 分类准确率掉一条以上 ⇒ 必须红", out["degraded"], out))

        # S3 红：基线 14 条 vs 当前 30 条 ⇒ 口径不一致
        out = check(token, port, intent_metrics(turns=30), intent_metrics(turns=14))
        results.append(("S3 口径不一致（30 vs 14）⇒ 必须红", out["degraded"], out))

        # S4 红：把整个报告当指标对象传 ⇒ 一个指标都读不到
        wrapped = {"metrics": intent_metrics()}
        out = check(token, port, wrapped, wrapped)
        results.append(("S4 传错对象（报告当指标对象）⇒ 必须红", out["degraded"], out))

        # S5 红：成本噪声填了绝对毫秒差 ⇒ 单位不一致
        out = check(token, port, dispatch_metrics(cost=10000), dispatch_metrics(cost=10000),
                    {"treated.avgCostMs": 3969.0})
        results.append(("S5 成本噪声单位不一致 ⇒ 必须红", out["degraded"], out))
    finally:
        cleanup(user)

    print("\n========== 门禁自检 ==========")
    ok = True
    for name, passed, out in results:
        mark = "PASS" if passed else "FAIL"
        if not passed:
            ok = False
        print("[%s] %s" % (mark, name))
        if not passed:
            print("       实际 degraded=%s degradations=%s"
                  % (out.get("degraded"), json.dumps(out.get("degradations"), ensure_ascii=False)))
    print("===============================")
    print("★ 门禁" + ("会红（可以当门禁用）" if ok else "不会红（这是个假门禁，别信它）"))
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
