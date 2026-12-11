#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 32：长期记忆端到端演示（3 分钟版）。

覆盖四个环节：
  ① 记录    —— 说 4 句带长期偏好的话 ⇒ 后台裁决 ⇒ 记忆入库
  ② 跨会话召回 —— 【换一个会话】问同一件事 ⇒ 模型答出之前记下的事实
  ③ 关闭开关 —— 用户把记忆开关关掉 ⇒ 模型那一轮【不再知道】那些事实
  ④ 清空记忆 —— 用户一句话/一个接口把关于自己的记忆全擦掉

用法：
    # 前提：应用已启动，且【开着长期记忆】
    #   python scripts/restart_app.py            # 默认关闭
    #   MVP_LONG_TERM_MEMORY_ENABLED=true python scripts/restart_app.py
    python scripts/demo_long_term_memory.py

    # 让脚本自己重启应用（并自动打开长期记忆）
    python scripts/demo_long_term_memory.py --restart

账号：默认用 scripts/ 下的探针账号文件（target/admin-probe-user.txt），
      没有就回退到 admin_probe_87698 / probe-pass-123。
"""

from __future__ import annotations

import argparse
import json
import os
import pathlib
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request

PROJECT = pathlib.Path(__file__).resolve().parent.parent
BASE = os.environ.get("MVP_BASE_URL", "http://127.0.0.1:8093")
LOG = PROJECT / "logs" / "app-8093.out.log"

# ── 演示要说的四句话（都带长期信息，触发后台抽取）────────────────
SAY = [
    "记住，我买东西一直要电子发票，发票抬头是杭州某某科技有限公司。",
    "以后我的收货地址默认填杭州市西湖区文三路。",
    "我不喜欢电话催收，只接受短信通知。",
    "退货的时候请直接联系顺丰，别走邮政。",
]

# ── 环节②要问的那句话（问的是环节①记住的事）─────────────────────
ASK = "我要开发票，抬头用什么？"

# ── 期望在答复里出现的关键片段 ─────────────────────────────────
INVOICE = "杭州某某科技有限公司"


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


def restart_app() -> None:
    env = dict(os.environ)
    env["MVP_LONG_TERM_MEMORY_ENABLED"] = "true"
    env.setdefault("JAVA_HOME", r"D:\Program Files\JAVA\jdk-21")
    print("· 重启应用（打开长期记忆）…")
    subprocess.run([sys.executable, str(PROJECT / "scripts" / "restart_app.py"), "--wait", "200"],
                   cwd=str(PROJECT), env=env, check=False)


def tail_recall_logs(question: str = "", limit: int = 3) -> list[str]:
    """从应用日志里取「记忆召回」行 —— 这是注入是否发生的直接证据。

    ★ 传 question 时只取【那一句问话】对应的行：
    环节①的对话本身也会触发召回（日志里会混进别的问句），
    不筛的话演示时指错了行、反而被追问。
    """
    if not LOG.exists():
        return []
    text = LOG.read_text(encoding="utf-8", errors="replace")
    lines = [ln for ln in text.splitlines() if "记忆召回" in ln]
    if question:
        matched = [ln for ln in lines if question in ln]
        if matched:
            lines = matched
    return lines[-limit:]


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--restart", action="store_true", help="先重启应用并打开长期记忆")
    parser.add_argument("--timeout", type=int, default=180, help="等后台抽取的秒数（默认 180）")
    args = parser.parse_args()

    if args.restart:
        restart_app()

    user, password = credentials()
    hr("长期记忆端到端演示（3 分钟）")
    print(f"服务：{BASE}   账号：{user}")

    # ── 登录 ────────────────────────────────────────────────
    try:
        login = call("/api/auth/login", {"username": user, "password": password}, method="POST")
    except urllib.error.URLError as e:
        print(f"✗ 连不上 {BASE}：{e}\n  先启动：python scripts/restart_app.py --wait 200")
        return 2
    token = login["data"]["token"]

    # ── 开关状态 ────────────────────────────────────────────
    consent = call("/api/memories/consent", None, token)["data"]
    if not consent.get("enabled", True):
        print("\n✗ 长期记忆开关是【关】的 —— 演示需要它是开的。")
        print("  开启方式：MVP_LONG_TERM_MEMORY_ENABLED=true python scripts/restart_app.py")
        print("  或直接跑本脚本时加 --restart")
        return 3

    # ── ① 记录 ─────────────────────────────────────────────
    hr("① 记录：说 4 句带长期偏好的话")
    session = f"demo-mem-{int(time.time())}"
    for line in SAY:
        step(f"用户：{line}")
        call("/api/chat", {"message": line, "sessionId": session}, token, method="POST")

    step("等后台裁决落库（异步，通常 10~40 秒）…")
    deadline = time.time() + args.timeout
    items: list[dict] = []
    while time.time() < deadline:
        items = call("/api/memories", None, token)["data"]
        if items:
            break
        time.sleep(3)
    if not items:
        print("✗ 超时：后台抽取没产出记忆（看应用日志里的 [memory] 行）")
        return 4
    print(f"✓ 记忆已入库，共 {len(items)} 条：")
    for it in items:
        # ★ 站 32 阶段八：分类标签已下线 ⇒ 这里打来源类型（工具写 / 后台抽）
        print(f"    [{it['sourceType']}] {it['content']}")

    # ── ② 跨会话召回 ────────────────────────────────────────
    hr("② 跨会话召回：换一个会话，问同一件事")
    step(f"【新会话】用户：{ASK}")
    answer = call("/api/chat", {"message": ASK, "sessionId": f"demo-mem2-{int(time.time())}"},
                  token, method="POST")["data"]["reply"]
    print(f"助手：{answer[:220]}")
    ok = INVOICE in answer
    print(f"{'✓' if ok else '✗'} 答复里{'出现' if ok else '没有出现'}「{INVOICE}」"
          f"（模型这一轮从没听过抬头 ⇒ 只能来自记忆块）")
    for ln in tail_recall_logs(ASK, 1):
        detail = ln.split("记忆召回：", 1)[-1].strip()
        print(f"    日志 · {detail[:150]}")

    # ── ③ 关闭开关 ──────────────────────────────────────────
    hr("③ 关闭开关：用户不想被记住了")
    step("PUT /api/memories/consent {enabled:false}")
    call("/api/memories/consent", {"enabled": False}, token, method="PUT")
    step(f"【新会话】用户：{ASK}")
    answer2 = call("/api/chat", {"message": ASK, "sessionId": f"demo-mem3-{int(time.time())}"},
                   token, method="POST")["data"]["reply"]
    print(f"助手：{answer2[:220]}")
    off = INVOICE not in answer2
    print(f"{'✓' if off else '✗'} 答复里{'不再出现' if off else '仍然出现'}「{INVOICE}」"
          f"（同一个问题、同一个模型、同一份数据，唯一变量是那个开关）")
    step("再打开开关")
    call("/api/memories/consent", {"enabled": True}, token, method="PUT")

    # ── ④ 清空记忆 ──────────────────────────────────────────
    hr("④ 清空记忆：把关于我的都擦掉")
    before = len(call("/api/memories", None, token)["data"])
    step("DELETE /api/memories")
    removed = call("/api/memories", None, token, method="DELETE")["data"]
    after = call("/api/memories", None, token)["data"]
    print(f"✓ 清掉 {removed} 条（清理前 {before} 条），现在剩 {len(after)} 条")

    hr("演示结束")
    print("一句话总结：")
    print("  记忆是【写进来的】、【用得上的】、【用户管得住】的 —— 四个环节都有可复现的证据。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
