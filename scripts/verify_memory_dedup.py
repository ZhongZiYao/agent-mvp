#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 32 阶段九：验证「同一条消息只入库一次」。

为什么要有这个脚本
------------------
长期记忆有两条写入路径：

    ① 模型当场调 ``remember_memory`` 工具（0 延迟，只知道「这一条消息」）
    ② 对话结束后后台裁决抽取（覆盖全，晚 10~40 秒）

两条路都会处理**同一条用户消息** ⇒ 同一条事实被写两遍
（站 32 阶段八实测：「不接受电话催收」+「我不接受电话催收」）。

阶段九的解法（对齐 ragent 的 ``REPLY_TO_MESSAGE_ID`` 机制）：
工具把本轮消息的**业务消息号**记进 ``source_message_id``，
后台裁决据此**跳过**这些消息 ⇒ 同一条消息只被处理一次。

本脚本跑的就是这条链路的真机验证：
说 3 句话（第 1 句带「记住」⇒ 触发工具），等后台裁决跑完，
然后数「催收」这件事在记忆库里出现了几次 —— **必须是 1 次**。

用法：
    # 前提：应用已启动，且开着长期记忆、聊天存储是 jdbc
    python scripts/restart_app.py --wait 200
    python scripts/verify_memory_dedup.py

账号：默认用 target/admin-probe-user.txt 里的探针账号，
      没有就回退到 admin_probe_87698 / probe-pass-123。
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

PROJECT = pathlib.Path(__file__).resolve().parent.parent
BASE = os.environ.get("MVP_BASE_URL", "http://127.0.0.1:8093")
LOG = PROJECT / "logs" / "app-8093.out.log"

# ── 说的话 ─────────────────────────────────────────────────────────
# 第 1 句带「记住」⇒ 模型应当当场调工具（工具路径）
# 第 2、3 句是普通偏好 ⇒ 由后台裁决抽（后台路径）
SAY = [
    "记住，我不接受电话催收，只接受短信通知。",
    "我的收货地址在杭州市西湖区文三路。",
    "以后请叫我李工。",
]

# ── 被盯住的那件事（关键词）────────────────────────────────────────
FACT_KEYWORD = "催收"


def hr(title: str) -> None:
    print("\n" + "=" * 72)
    print(f"  {title}")
    print("=" * 72)


def step(text: str) -> None:
    print(f"\n▶ {text}")


def call(path: str, payload=None, token=None, method="GET"):
    req = urllib.request.Request(
        BASE + path,
        data=json.dumps(payload).encode("utf-8") if payload is not None else None,
        headers={"Content-Type": "application/json"},
        method=method,
    )
    if token:
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req, timeout=300) as resp:
        return json.loads(resp.read().decode("utf-8"))


def credentials() -> tuple[str, str]:
    probe = PROJECT / "target" / "admin-probe-user.txt"
    if probe.exists():
        user = probe.read_text(encoding="utf-8").strip()
        if user:
            return user, "probe-pass-123"
    return "admin_probe_87698", "probe-pass-123"


def memory_rows(token: str) -> list[dict]:
    return call("/api/memories", None, token)["data"]


def show_rows(rows: list[dict]) -> None:
    if not rows:
        print("    （空）")
        return
    for it in rows:
        print(f"    · {it['content']}")
        print(f"      来源类型={it['sourceType']}  来源消息号={it['sourceMessageId']}")


def grep_log(keyword: str) -> list[str]:
    if not LOG.exists():
        return []
    text = LOG.read_text(encoding="utf-8", errors="replace")
    return [ln for ln in text.splitlines() if keyword in ln][-6:]


def db_rows() -> list[str]:
    """直接查表：这是「来源消息号真的写进去了」的最终证据。"""
    sql = ("select id, content, source_type, source_message_id "
           "from cs_long_term_memory where invalid_at is null order by id")
    try:
        out = subprocess.run(
            ["docker", "exec", "mvp-postgres", "psql", "-U", "postgres",
             "-d", "customer_service", "-A", "-F", " | ", "-c", sql],
            capture_output=True, text=True, timeout=60,
            # ★ psql 输出是 UTF-8，而本机默认编码是 GBK ⇒ 必须显式指定，
            #   否则中文一多就 UnicodeDecodeError（stdout 直接变 None）。
            encoding="utf-8", errors="replace")
    except Exception as e:  # 没装 docker 也不影响主流程
        return [f"（查库失败：{e}）"]
    text = (out.stdout or "").strip()
    if not text and out.stderr:
        return [f"（查库无输出，stderr：{out.stderr.strip()[:200]}）"]
    return text.splitlines() if text else ["（查库无输出）"]


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--timeout", type=int, default=180, help="等后台裁决的秒数（默认 180）")
    args = parser.parse_args()

    user, password = credentials()
    hr("站 32 阶段九：同一件事只入库一次（真机验证）")
    print(f"服务：{BASE}   账号：{user}")

    try:
        login = call("/api/auth/login", {"username": user, "password": password}, method="POST")
    except urllib.error.URLError as e:
        print(f"✗ 连不上 {BASE}：{e}\n  先启动：python scripts/restart_app.py --wait 200")
        return 2
    token = login["data"]["token"]

    consent = call("/api/memories/consent", None, token)["data"]
    if not consent.get("enabled", True):
        print("\n✗ 长期记忆开关是【关】的 —— 本验证需要它是开的。")
        return 3

    # ── 清场 ────────────────────────────────────────────────────
    step("清空现有记忆（保证下面数的是这一轮产生的）")
    removed = call("/api/memories", None, token, method="DELETE")["data"]
    print(f"    清掉 {removed} 条")

    # ── 说 3 句话 ───────────────────────────────────────────────
    hr("① 说 3 句话（第 1 句带「记住」⇒ 应该当场调工具）")
    session = f"dedup-{int(time.time())}"
    for line in SAY:
        step(f"用户：{line}")
        reply = call("/api/chat", {"message": line, "sessionId": session},
                     token, method="POST")["data"]["reply"]
        print(f"助手：{str(reply)[:180]}")
        if line is SAY[0]:
            time.sleep(1)
            rows = memory_rows(token)
            print(f"    ▸ 工具写完立刻查库：{len(rows)} 条")
            show_rows(rows)

    # ── 等后台裁决 ───────────────────────────────────────────────
    hr("② 等后台裁决跑完（它本该跳过工具处理过的那条消息）")
    step("等日志里出现「跳过 N 条已被工具处理过的消息」…")
    deadline = time.time() + args.timeout
    skipped_lines: list[str] = []
    while time.time() < deadline:
        skipped_lines = grep_log("已被工具处理过")
        if skipped_lines:
            break
        time.sleep(3)
    if skipped_lines:
        print("✓ 日志里找到了：")
        for ln in skipped_lines:
            print(f"    {ln.strip()[:190]}")
    else:
        print(f"⚠ 等了 {args.timeout} 秒没等到「跳过」行（看下面的日志摘录判断是没触发还是没跳过）")

    step("再等 20 秒让裁决收尾")
    time.sleep(20)

    # ── 数条数 ──────────────────────────────────────────────────
    hr("③ 结果：这件事在记忆库里出现了几次？")
    rows = memory_rows(token)
    show_rows(rows)
    hits = [r for r in rows if FACT_KEYWORD in r["content"]]
    print(f"\n    含「{FACT_KEYWORD}」的记忆条数 = {len(hits)}")

    step("表里的原始行（来源消息号是不是真的写进去了）")
    for ln in db_rows():
        print(f"    {ln}")

    step("裁决器提交日志")
    for ln in grep_log("长期记忆后台学习已提交")[-3:]:
        print(f"    {ln.strip()[:200]}")

    hr("判定")
    if len(hits) == 1:
        print("✓ 只有 1 条 ⇒ 工具写的那条，后台裁决【没有】再抽一遍。")
        print("  （对照：阶段八之前这里是 2 条 ——「不接受电话催收」+「我不接受电话催收」）")
        return 0
    print(f"✗ 有 {len(hits)} 条 ⇒ 重复写入没被挡住。")
    for h in hits:
        print(f"    · {h['content']}  来源={h['sourceType']}/{h['sourceMessageId']}")
    return 1


if __name__ == "__main__":
    sys.exit(main())
