#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 32 阶段九.5：验证「**宁可多记，也不能漏记**」。

为什么要有这个脚本
------------------
长期记忆有两条写入路径：

    ① 模型当场调 ``remember_memory`` 工具（0 延迟，只知道「这一条消息」）
    ② 轮次结束后后台裁决抽取（看到整批 + 背景 + 已有记忆，覆盖全）

阶段九第一版让后台**整条跳过**工具处理过的消息 ⇒ 「绝不重复写」是确定的，
但「工具只记了消息里的一件事」时，**另一件永久丢失**。

阶段九.5 改成：后台**重新裁决**这条消息，靠「同一件事不写两遍」的判重挡重复
⇒ 口径与 ragent 一致（它的后台学习同样不跳过被工具处理过的发言）。

本脚本跑的就是这条链路的真机验证：
说一条**含两件事**的话（“不接受电话催收” + “收货地址在文三路”），再补两句凑门槛，
等后台裁决跑完，然后检查 —— **两件事最终都得在记忆里**。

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
# 第 1 句【一条消息两件事】：工具最多写一件 ⇒ 另一件必须由后台补上（这才是「不漏记」的考题）
# 第 2 句是称呼偏好、第 3 句是一次性状态（订单号 ⇒ 不该进长期记忆）
# 第 4 句是【没说「记住」的稳定事实】—— 模型未必当场调工具 ⇒ 常由后台裁决写出
#   ⇒ 它是「后台路径的来源归属」在真机上的取样点
SAY = [
    "记住，我不接受电话催收，只接受短信通知。我的收货地址在杭州市西湖区文三路。",
    "以后请叫我李工。",
    "我的订单号是 SO12345678。",
    "我住在杭州。",
]

# ── 该出现在记忆里的事（关键词）────────────────────────────────────
MUST_BE_MEMORIZED = ["催收", "文三路", "李工"]

# ── 不该出现在记忆里的东西（一次性的当下状态）────────────────────────
MUST_NOT_BE_MEMORIZED = ["SO12345678"]

# ── 归属检查：某个关键词的事实必须出自【哪一句】────────────────────────
#   （第 1 句含两件事；第 2 句是称呼偏好；第 4 句常走后台 ⇒ 各自的来源必须指向自己那一句）
FACT_SOURCE_KEYWORD = {
    "催收": 0,     # 第 1 句
    "文三路": 0,   # 第 1 句
    "李工": 1,     # 第 2 句
    "杭州": 3,     # 第 4 句（多半是后台写的）
}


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
    """直接查表：来源类型（FLUSH=工具写的 / BACKGROUND=后台抽的）一眼可辨。"""
    sql = ("select id, content, source_type, source_message_id "
           "from cs_long_term_memory where invalid_at is null and source_message_id is not null "
           "order by id")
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
    hr("站 32 阶段九.5：宁可多记，不能漏记（真机验证）")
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

    # ── 说 3 句话（第 1 句含两件事）──────────────────────────────
    hr("① 说 3 句话（第 1 句含两件事 ⇒ 工具最多写一件 ⇒ 另一件靠后台补）")
    session = f"noloss-{int(time.time())}"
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
    hr("② 等后台裁决跑完")
    step("等日志里出现「长期记忆后台学习已提交」…")
    deadline = time.time() + args.timeout
    submitted = []
    while time.time() < deadline:
        submitted = grep_log("长期记忆后台学习已提交")
        if submitted:
            break
        time.sleep(3)
    step("再等 20 秒让裁决收尾")
    time.sleep(20)

    # ── 判定 ────────────────────────────────────────────────────
    hr("③ 结果：那些事最终都在记忆里吗？来源指对了吗？")
    rows = memory_rows(token)
    show_rows(rows)
    contents = [r["content"] for r in rows]
    missing = [k for k in MUST_BE_MEMORIZED
               if not any(k in c for c in contents)]
    leaked = [k for k in MUST_NOT_BE_MEMORIZED
              if any(k in c for c in contents)]
    dup = [c for c in contents if "催收" in c]

    # ── 归属检查：每条记忆的来源必须指向「真正出自的那句话」──
    step("取本会话的用户消息（内容 → 业务消息号）")
    sent_ids = {}
    try:
        page = call(f"/api/conversations/{session}/messages", None, token)["data"]
        for msg in page.get("messages", []):
            if msg.get("role") == "USER":
                sent_ids.setdefault(msg.get("content", "").strip(), msg.get("messageId"))
        for i, line in enumerate(SAY):
            mid = sent_ids.get(line.strip())
            print(f"    第 {i + 1} 句 → {mid}")
    except Exception as e:
        print(f"    （取历史失败：{e}）")

    step("归属逐条核对")
    wrong_source = []
    empty_source = []
    for it in rows:
        hit = next((kw for kw in FACT_SOURCE_KEYWORD if kw in it["content"]), None)
        if hit is None:
            continue
        want = sent_ids.get(SAY[FACT_SOURCE_KEYWORD[hit]].strip())
        got = it.get("sourceMessageId")
        if got is None:
            empty_source.append(it["content"])
            print(f"    ⚠ 来源为空：{it['content']}")
        elif want is not None and got != want:
            wrong_source.append((it["content"], want, got))
            print(f"    ✗ 来源指错：{it['content']} 期望={want} 实际={got}")
        else:
            print(f"    ✓ 来源正确：{it['content']} → {got}")

    step("表里的原始行（FLUSH=工具写的，BACKGROUND=后台抽的）")
    for ln in db_rows():
        print(f"    {ln}")
    background_rows = [r for r in rows if r.get("sourceType") == "BACKGROUND"]
    print(f"    · 本轮后台裁决写出的条数 = {len(background_rows)}"
          f"（0 ⇒ 模型全走工具路径，来源归属的考题没被真机取到）")

    step("裁决器提交日志")
    for ln in (submitted or grep_log("长期记忆后台学习已提交"))[-3:]:
        print(f"    {ln.strip()[:200]}")

    hr("判定")
    ok = True
    if missing:
        ok = False
        print(f"✗ 漏记：{missing} 不在记忆里 —— 工具写的那部分之外的事，后台没补上。")
    else:
        print(f"✓ 不漏记：{MUST_BE_MEMORIZED} 这些事最终都在记忆里。")
    print(f"· 含「催收」的条目数 = {len(dup)}（工具 1 条 + 裁决最多 1 条近义；"
          f"判定为「没失控地重复写」即可）")
    if len(dup) > 2:
        ok = False
        print("✗ 重复失控：同一件事写了太多遍。")
    if leaked:
        ok = False
        print(f"✗ 不该记的却记了：{leaked}（一次性的当下状态不该进长期记忆）")
    else:
        print(f"✓ 红线没破：{MUST_NOT_BE_MEMORIZED} 没有进长期记忆。")
    if wrong_source:
        ok = False
        print(f"✗ 来源指错 {len(wrong_source)} 条（记忆追溯不到真正出处）")
    else:
        print("✓ 来源都对：每条记忆都指向真正出自的那句话。")
    if empty_source:
        # 设计上的取舍：来源校验不过 ⇒ 来源留空，但事实照记（宁可多记不漏记）
        print(f"⚠ 有 {len(empty_source)} 条来源为空（模型没给出可校验的来源）—— 事实还在，不算漏记")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
