#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ★ 站 83：工具面「按需收窄」的 A/B 量化。
#
# 要回答：站 67/71 的核心机制（每轮只暴露当轮相关的工具组）到底值多少？
#   · 省了多少 token？（avgTokens / avgGroups）
#   · 伤没伤答案？（answerRate）
#   · 慢了多少？（avgCostMs）
#
# A 组：按需收窄【开】（按当轮意图收窄到一组 + 基础组）
# B 组：按需收窄【关】（退回默认激活组：基础 + 订单 + 退款）
# 两组是同一批问法、同一模型，只差这一个开关。
#
# 用法：
#   python scripts/eval_tool_scope_narrow.py --port 8098
#   python scripts/eval_tool_scope_narrow.py --port 8098 --keep-data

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
OUT_DIR = PROJECT / "docs" / "notes" / "station83-evals"


def http(method, path, body=None, token=None, port=8098):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (port, path), data=data, method=method)
    if data is not None:
        req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req, timeout=300) as resp:
        return json.loads(resp.read().decode("utf-8"))


def restart(port, narrow):
    env = dict(os.environ)
    env.update({
        "JAVA_HOME": "D:\\Program Files\\JAVA\\jdk-21",
        "MVP_PORT": str(port),
        "MVP_RAG_ENABLED": "false",
        "MVP_DATASOURCE_ENABLED": "true",
        "MVP_CHAT_LOG_STORE": "jdbc",
        "MVP_STATE_STORE": "redis",
        "REDIS_PASSWORD": "123456",
        # 分类器开（收窄依赖它）
        "MVP_INTENT_CLASSIFIER_ENABLED": "true",
        # ★ 本站的唯一变量：按需收窄开 / 关
        "MVP_TOOL_SCOPE_NARROW_ENABLED": "true" if narrow else "false",
        # 派单默认关（站 80）
        "MVP_EXPERT_DISPATCH_ENABLED": "false",
    })
    print("  · 重启实例（按需收窄 %s）…" % ("开" if narrow else "关"))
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


def run_group(port, token, cases, label):
    samples = []
    failures = []
    for case in cases:
        reply = http("POST", "/api/chat", {"message": case["text"]}, token, port)
        data = reply.get("data") or {}
        # ★ 站 86：请求失败【不许静默跳过】（否则这条用例人间蒸发 ⇒ 两组分母不同）
        if failed_case(reply):
            failures.append({"caseId": case["id"], "text": case["text"],
                             "reason": failure_reason(reply)})
            print("    ★ [%s] 请求失败（不计入评测）：%s" % (case["id"], failure_reason(reply)))
            continue
        samples.append({"sessionId": data.get("sessionId"), "caseId": case["id"]})
        print("    [%s] %s" % (case["id"], (data.get("reply") or "")[:46].replace("\n", " ")))
    return samples, failures


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8098)
    parser.add_argument("--tag", default="run1")
    parser.add_argument("--keep-data", action="store_true")
    args = parser.parse_args()
    port = args.port

    # A 组：收窄开
    restart(port, True)
    user = "scope83_%d" % int(time.time() % 100000)
    token = http("POST", "/api/auth/register",
                 {"username": user, "password": "probe123456"}, port=port)["data"]["token"]
    cases = http("GET", "/api/expert/intent/cases", token=token, port=port)["data"]
    print("用例 %d 条" % len(cases))
    print("  A 组（收窄开）：")
    treated, treated_failures = run_group(port, token, cases, "treated")

    # B 组：收窄关（同一用户、同一批问法）
    restart(port, False)
    print("  B 组（收窄关）：")
    control, control_failures = run_group(port, token, cases, "control")

    result = http("POST", "/api/expert/intent/compare",
                  {"treated": treated, "control": control}, token, port)["data"]
    failures = treated_failures + control_failures
    result["failedCases"] = failures

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    out = OUT_DIR / ("report-%s.json" % args.tag)
    out.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")

    print("\n=== 对比结果 ===")
    print(json.dumps(result, ensure_ascii=False, indent=2))
    print("\n存档：%s" % out)

    # ★ 站 86：有失败用例 ⇒ 两组的分母与完整用例集不同 ⇒ A/B 结论不可信
    if failures:
        print("\n★ 有 %d 条用例的请求失败（%s）" % (
            len(failures), "、".join(f["caseId"] for f in failures)))
        print("★ 分母与完整用例集不同 ⇒ 这次的 A/B 结论不可信 ⇒ 按失败处理")
        if not args.keep_data:
            cleanup(user)
        return 1

    if not args.keep_data:
        cleanup(user)
        print("探针数据已清理")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
