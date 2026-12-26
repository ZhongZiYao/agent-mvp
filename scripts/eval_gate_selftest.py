#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""★ 站 93：★ 评测门禁的【端到端自检】（打真实运行中的实例）。

【为什么要有这个】
站 84 建这个脚本时，5 组自检场景是【写死在脚本里】的 ⇒
  · 场景只有本机在跑（CI 不起 PG/Redis ⇒ 跑不了）⇒ 等于没有守卫；
  · 场景的定义与 JUnit 里的纯逻辑测试【各写一份】⇒ 会漂移。

【站 93 改成什么样】
  · 场景抽成【一份数据】：mvp-app/src/test/resources/evals/gate-scenarios.json
  · 两个执行器跑同一组场景：
      · JUnit（EvalGateSelfTest）⇒ 纯逻辑 ⇒ 【进 CI】
      · 本脚本 ⇒ 打真实端点 ⇒ 验【端到端接线】

【用法】
    python scripts/eval_gate_selftest.py --port 8098
"""

from __future__ import annotations

import argparse
import json
import time
import urllib.request
from pathlib import Path

PROJECT = Path(__file__).resolve().parents[1]
# ★ 2026-12-26：研究文档（docs/）已私有化、不入库 ⇒ 场景文件跟测试资源走，
#   与 JUnit 的 EvalGateSelfTest 读【同一份】，两个执行器才不会漂移。
SCENARIOS = PROJECT / "mvp-app" / "src" / "test" / "resources" / "evals" / "gate-scenarios.json"


def http(method, path, body=None, token=None, port=8098):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (port, path), data=data, method=method)
    if data is not None:
        req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req, timeout=120) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8098)
    parser.add_argument("--scenarios", default=str(SCENARIOS))
    args = parser.parse_args()

    path = Path(args.scenarios)
    if not path.is_absolute():
        path = PROJECT / path
    doc = json.load(open(path, encoding="utf-8"))

    user = "gateselftest_%d" % int(time.time() % 100000)
    token = http("POST", "/api/auth/register",
                 {"username": user, "password": "probe123456"}, port=args.port)["data"]["token"]

    ok = True
    print("=== 门禁端到端自检（场景来自 %s）===" % path.name)
    try:
        for scenario in doc.get("scenarios") or []:
            out = http("POST", "/api/eval/baseline-check",
                       {"current": scenario["current"], "baseline": scenario["baseline"],
                        "noise": scenario.get("noise")}, token, args.port)["data"]
            metrics = [d.get("metric") for d in (out.get("degradations") or [])]
            expect_degraded = bool(scenario.get("expectDegraded"))
            expect_metrics = scenario.get("expectMetrics") or []
            problems = []
            if bool(out.get("degraded")) != expect_degraded:
                problems.append("期望 degraded=%s 实得 %s" % (expect_degraded, out.get("degraded")))
            for metric in expect_metrics:
                if metric not in metrics:
                    problems.append("期望报出 %s，实得 %s" % (metric, metrics))
            if problems:
                ok = False
            print("  [%s] %-4s %s" % ("PASS" if not problems else "FAIL",
                                     scenario.get("id"), scenario.get("说明")))
            for item in problems:
                print("        ★ %s" % item)
    finally:
        # 清理探针用户
        subprocess_cleanup(user)

    print()
    print("★ 门禁" + ("会红（可以当门禁用）" if ok else "的端到端接线有问题，别信它"))
    return 0 if ok else 1


def subprocess_cleanup(user):
    import subprocess
    tables = ["cs_turn_trace", "cs_tool_call_trace", "cs_message", "cs_order",
              "cs_member", "cs_user_coupon", "cs_session"]
    arr = ",".join([chr(39) + t + chr(39) for t in tables])
    sql = ("DO $$ DECLARE uids text[]; t text; BEGIN SELECT array_agg(user_id) INTO uids "
           "FROM cs_user WHERE username = %s; IF uids IS NULL THEN RETURN; END IF; "
           "FOREACH t IN ARRAY ARRAY[%s] LOOP EXECUTE format(%s, t, uids); END LOOP; "
           "DELETE FROM cs_session WHERE user_id = ANY(uids); "
           "DELETE FROM cs_user WHERE user_id = ANY(uids); END $$;") % (
        chr(39) + user + chr(39), arr, chr(39) + "DELETE FROM %I WHERE user_id = ANY(%L)" + chr(39))
    subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres",
                    "-d", "customer_service", "-c", sql], capture_output=True, text=True)


if __name__ == "__main__":
    raise SystemExit(main())
