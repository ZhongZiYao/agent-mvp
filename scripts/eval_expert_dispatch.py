#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 78：退款域【派单触发评测】。

要回答的问题（四个可核对的数）
--------------------------
① 派单率   ：该派的派了多少？（分母 = 跑过的轮次）
② 命中率   ：派了的那几轮，最终答对没有？
③ 答案增益 ：派单组比不派单组，答对率高多少？
④ 耗时成本 ：多花了多久？

★ 为什么必须跑【两组】
-------------------
「派了单答得更好」这件事，**没有对照组就无从谈起** ——
同一批问法、同一模型，只差「派单开关」这一个变量。
所以脚本会**重启两次应用**：一次派单开（MVP_EXPERT_DISPATCH_ENABLED=true），
一次派单关（=false），各跑一遍 12 条用例。

用法
----
    python scripts/eval_expert_dispatch.py --port 8098
    python scripts/eval_expert_dispatch.py --port 8098 --keep-data   # 不清探针数据

产物
----
    docs/notes/station78-evals/report-<tag>.json   指标 + 原始逐条数据（可复核）
"""

from __future__ import annotations

import argparse
import json
import os
import pathlib
import subprocess
import sys
import time
import urllib.error
import urllib.request

HERE = pathlib.Path(__file__).resolve().parent
PROJECT = HERE.parent
OUT_DIR = PROJECT / "docs" / "notes" / "station78-evals"


def http(method: str, path: str, body=None, token: str | None = None, port: int = 8098):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (port, path), data=data, method=method)
    if data is not None:
        req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req, timeout=300) as resp:
        return json.loads(resp.read().decode("utf-8"))


def restart(port: int, dispatch: bool) -> None:
    env = dict(os.environ)
    env.update({
        "JAVA_HOME": r"D:\Program Files\JAVA\jdk-21",
        "MVP_PORT": str(port),
        "MVP_RAG_ENABLED": "false",
        "MVP_DATASOURCE_ENABLED": "true",
        "MVP_CHAT_LOG_STORE": "jdbc",
        "MVP_STATE_STORE": "redis",
        "REDIS_PASSWORD": "123456",
        "MVP_INTENT_CLASSIFIER_ENABLED": "true",
        "MVP_EXPERT_DISPATCH_ENABLED": "true" if dispatch else "false",
    })
    print("  · 重启实例（派单 %s）…" % ("开" if dispatch else "关"))
    p = subprocess.run([sys.executable, "scripts/restart_app.py", "--wait", "60"],
                       cwd=str(PROJECT), env=env,
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    if "已就绪" not in (p.stdout or ""):
        print("  ! 实例没起来：%s" % ((p.stdout or "") + (p.stderr or ""))[-400:])
        raise SystemExit(2)


def run_group(port: int, token: str, cases: list) -> list:
    samples = []
    for case in cases:
        # 每条用例一个【新会话】⇒ 一个 case 对应一个 session 的第一轮 ⇒ 判分干净
        reply = http("POST", "/api/chat", {"message": case["text"]}, token, port)
        data = reply.get("data") or {}
        session_id = data.get("sessionId")
        samples.append({
            "sessionId": session_id,
            "caseId": case["id"],
            "question": case["text"],
            "answer": (data.get("reply") or "")[:400],
        })
        print("    [%s] %s" % (case["id"], (data.get("reply") or "")[:60].replace("\n", " ")))
    return samples


def cleanup(port: int, user: str) -> None:
    """清理探针用户与其数据（证据已存档到文件）。"""
    sql = (
        "DO $$ DECLARE uids text[]; t text; BEGIN "
        "SELECT array_agg(user_id) INTO uids FROM cs_user WHERE username = '%s'; "
        "IF uids IS NULL THEN RETURN; END IF; "
        "FOREACH t IN ARRAY ARRAY['cs_turn_trace','cs_tool_call_trace','cs_message',"
        "'cs_chat_satisfaction','cs_badcase','cs_knowledge_gap','cs_agent_context_compaction',"
        "'cs_long_term_memory','cs_long_term_memory_cursor','cs_audit_log','cs_logistics_trace',"
        "'cs_after_sale_request','cs_invoice_request','cs_refund','cs_urge_request',"
        "'cs_slot_filling_progress','cs_complaint','cs_handoff','cs_order','cs_member','cs_user_coupon'] LOOP "
        "EXECUTE format('DELETE FROM %I WHERE user_id = ANY(%L)', t, uids); END LOOP; "
        "DELETE FROM cs_session WHERE user_id = ANY(uids); "
        "DELETE FROM cs_user WHERE user_id = ANY(uids); END $$;"
    ).replace('%s', user)
    subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres",
                    "-d", "customer_service", "-c", sql], capture_output=True, text=True)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8098)
    parser.add_argument("--tag", default="run1")
    parser.add_argument("--keep-data", action="store_true", help="不清探针数据")
    parser.add_argument("--baseline", help="基线报告 JSON（评测门禁：跑完与它比，退化则退出码非 0）")
    parser.add_argument("--noise", help="实测噪声表 JSON（★ 站 84：阈值由它驱动）")
    args = parser.parse_args()
    port = args.port

    # ① 先起实例并注册用户（★ /api/** 全部要鉴权 ⇒ 拉用例前必须先登录）
    restart(port, True)
    user = "eval78_%d" % int(time.time() % 100000)
    token = http("POST", "/api/auth/register",
                 {"username": user, "password": "probe123456"}, port=port)["data"]["token"]

    # ② 用例清单（唯一真相在服务端）
    cases = http("GET", "/api/expert/dispatch/cases", token=token, port=port)["data"]
    print("用例 %d 条" % len(cases))

    # ★ 站 79：把问法里的 {orderNo} 换成【这个用户的真实订单号】
    #   （演示订单号带 userId ⇒ 写死的订单号永远查不到 ⇒ 派单场景根本没被覆盖）
    orders = http("GET", "/api/expert/dispatch/orders", token=token, port=port)["data"]
    order_no = orders[0]["orderNo"] if orders else ""
    print("真实订单号：%s（共 %d 笔）" % (order_no, len(orders)))
    for case in cases:
        case["text"] = case["text"].replace("{orderNo}", order_no)

    print("组 A：派单开")
    restart(port, True)
    treated = run_group(port, token, cases)

    print("组 B：派单关（对照组）")
    restart(port, False)
    control = run_group(port, token, cases)

    # ③ 算指标
    restart(port, True)
    metrics = http("POST", "/api/expert/dispatch/eval", {
        "treated": [{"sessionId": s["sessionId"], "caseId": s["caseId"]} for s in treated],
        "control": [{"sessionId": s["sessionId"], "caseId": s["caseId"]} for s in control],
    }, token, port)["data"]

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    out = OUT_DIR / ("report-%s.json" % args.tag)
    out.write_text(json.dumps({"metrics": metrics, "treated": treated, "control": control},
                              ensure_ascii=False, indent=2), encoding="utf-8")

    print("\n=== 指标 ===")
    print(json.dumps(metrics, ensure_ascii=False, indent=2))
    print("\n存档：%s" % out)

    # ④ 与基线对比（★ 站 81：把评测变成门禁）
    if args.baseline:
        baseline = json.load(open(args.baseline, encoding="utf-8"))
        baseline_metrics = baseline.get("metrics", baseline)
        noise = None
        if args.noise:
            noise = json.load(open(args.noise, encoding="utf-8"))
            if "noise" in noise and isinstance(noise["noise"], dict):
                noise = noise["noise"]
        check = http("POST", "/api/expert/dispatch/baseline-check",
                     {"current": metrics, "baseline": baseline_metrics, "noise": noise},
                     token)["data"]
        print("\n=== 与基线对比（基线：%s） ===" % args.baseline)
        print(json.dumps(check, ensure_ascii=False, indent=2))
        if check.get("degraded"):
            print("★ 指标相对基线退化 ⇒ 门禁失败")
            if not args.keep_data:
                cleanup(port, user)
            return 1
        print("✔ 相对基线没有退化")

    if not args.keep_data:
        cleanup(port, user)
        print("探针数据已清理（证据在上面的存档文件里）")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
