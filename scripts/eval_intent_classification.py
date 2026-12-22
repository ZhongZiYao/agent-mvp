#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ★ 站 82：意图分类准确率评测。
#
# 要回答：意图分类器判得准不准？比关键词规则好在哪？会不会把工具面收窄错？
# ★ 为什么之前答不了：站 71 落了「规则组 vs 最终组」两份数据，却没有分母
#   （不知道哪一组才是对的）⇒ 这一站给每条问法加人工标注的期望意图与期望组。
#
# 用法：
#   python scripts/eval_intent_classification.py --port 8098
#   python scripts/eval_intent_classification.py --port 8098 --keep-data

from __future__ import annotations

import argparse
import json
import os
import pathlib
import subprocess
import sys
import time
import urllib.request

# ★ 站 86：共享判定（失败的请求不许静默跳过）
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from eval_support import failed_case, failure_reason  # noqa: E402

HERE = pathlib.Path(__file__).resolve().parent
PROJECT = HERE.parent
OUT_DIR = PROJECT / "docs" / "notes" / "station82-evals"


def http(method, path, body=None, token=None, port=8098):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (port, path), data=data, method=method)
    if data is not None:
        req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req, timeout=300) as resp:
        return json.loads(resp.read().decode("utf-8"))


def restart(port):
    env = dict(os.environ)
    env.update({
        "JAVA_HOME": "D:\\Program Files\\JAVA\\jdk-21",
        "MVP_PORT": str(port),
        "MVP_RAG_ENABLED": "false",
        "MVP_DATASOURCE_ENABLED": "true",
        "MVP_CHAT_LOG_STORE": "jdbc",
        "MVP_STATE_STORE": "redis",
        "REDIS_PASSWORD": "123456",
        # ★ 分类器开（它默认关，见站 71）
        "MVP_INTENT_CLASSIFIER_ENABLED": "true",
        # 派单默认关（站 80）⇒ 这里也不开，避免派单耗时污染测量
        "MVP_EXPERT_DISPATCH_ENABLED": "false",
    })
    print("  · 重启实例（分类器开 / 派单关）…")
    p = subprocess.run([sys.executable, "scripts/restart_app.py", "--wait", "60"],
                       cwd=str(PROJECT), env=env,
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    if "已就绪" not in (p.stdout or ""):
        print("  ! 实例没起来：%s" % ((p.stdout or "") + (p.stderr or ""))[-400:])
        raise SystemExit(2)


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


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8098)
    parser.add_argument("--tag", default="run1")
    parser.add_argument("--keep-data", action="store_true")
    parser.add_argument("--baseline", help="基线报告 JSON（门禁：跑完与它比，退化则退出码非 0）")
    parser.add_argument("--noise", help="实测噪声表 JSON（★ 站 84：阈值由它驱动）")
    parser.add_argument("--out-dir", default=None,
                        help="★ 站 84：报告存档目录（默认 docs/notes/station82-evals）")
    args = parser.parse_args()
    port = args.port

    restart(port)
    user = "ieval_%d" % int(time.time() % 100000)
    token = http("POST", "/api/auth/register",
                 {"username": user, "password": "probe123456"}, port=port)["data"]["token"]

    cases = http("GET", "/api/expert/intent/cases", token=token, port=port)["data"]
    print("用例 %d 条" % len(cases))

    samples = []
    failures = []
    for case in cases:
        reply = http("POST", "/api/chat", {"message": case["text"]}, token, port)
        data = reply.get("data") or {}
        # ★ 站 86：请求失败【不许静默跳过】——
        #   以前失败会变成「这条用例人间蒸发」⇒ 分母变了，报告却看不出来
        #   （站 86 的 run5 就丢过一条 intent-15 ⇒ 口径校验拦住了，但报告没说）。
        if failed_case(reply):
            failures.append({"caseId": case["id"], "text": case["text"],
                             "reason": failure_reason(reply)})
            print("  ★ [%s] 请求失败（不计入评测）：%s" % (case["id"], failure_reason(reply)))
            continue
        samples.append({"sessionId": data.get("sessionId"), "caseId": case["id"]})
        print("  [%s] %s → %s" % (case["id"], case["text"],
                                     (data.get("reply") or "")[:50].replace("\n", " ")))

    result = http("POST", "/api/expert/intent/eval", {"samples": samples}, token, port)["data"]
    result["failedCases"] = failures

    out_dir = pathlib.Path(args.out_dir) if args.out_dir else OUT_DIR
    if not out_dir.is_absolute():
        out_dir = PROJECT / out_dir
    out_dir.mkdir(parents=True, exist_ok=True)
    out = out_dir / ("report-%s.json" % args.tag)
    out.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")

    print("\n=== 指标 ===")
    print(json.dumps(result.get("metrics"), ensure_ascii=False, indent=2))
    print("\n=== 逐条明细 ===")
    for row in result.get("details") or []:
        print("  %-11s 期望=%-9s 分类=%-9s 组=%-22s 规则=%-22s %s%s" % (
            row.get("caseId"), row.get("expectedIntent"), row.get("classifiedIntent"),
            ",".join(row.get("classifiedGroups") or []),
            ",".join(row.get("ruleGroups") or []),
            "意图OK" if row.get("intentCorrect") else "意图BAD",
            "" if row.get("classifiedCovers") else " ★缺工具"))
    print("\n存档：%s" % out)

    # ★ 站 86：有失败用例 ⇒ 本次的口径与完整用例集不同 ⇒ 【不许拿去和基线比】
    if failures:
        print("\n★ 有 %d 条用例的请求失败（%s）" % (
            len(failures), "、".join(f["caseId"] for f in failures)))
        print("★ 本次的分母与完整用例集不同 ⇒ 与基线不可比 ⇒ 按门禁失败处理")
        if not args.keep_data:
            cleanup(user)
        return 1

    # ★ 站 84：与基线对比（门禁）
    if args.baseline:
        baseline = json.load(open(args.baseline, encoding="utf-8"))
        baseline_metrics = baseline.get("metrics", baseline)
        noise = None
        if args.noise:
            noise = json.load(open(args.noise, encoding="utf-8"))
            if isinstance(noise, dict) and isinstance(noise.get("noise"), dict):
                noise = noise["noise"]
        check = http("POST", "/api/expert/dispatch/baseline-check",
                     {"current": result.get("metrics"), "baseline": baseline_metrics, "noise": noise},
                     token, port)["data"]
        print("\n=== 与基线对比 ===")
        print(json.dumps(check, ensure_ascii=False, indent=2))
        if check.get("degraded"):
            print("★ 指标相对基线退化 ⇒ 门禁失败")
            if not args.keep_data:
                cleanup(user)
            return 1
        print("✔ 相对基线没有退化")

    if not args.keep_data:
        cleanup(user)
        print("探针数据已清理")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
