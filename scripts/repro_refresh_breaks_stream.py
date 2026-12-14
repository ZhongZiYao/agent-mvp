#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 41：复现「刷新页面后就不吐字」。

复现步骤（模拟浏览器的「刷新」）：
    ① 发请求 A（流式）→ 读到第一帧就【直接断开连接】（= 浏览器刷新，SSE 断连）
    ② 等几秒
    ③ 发请求 B（正常）⇒ 看它【吐不吐字】、落库是 COMPLETED 还是 ERROR

要回答两个问题：
    Q1：断连会不会把后端那一轮也掐断（落库成 ERROR + 半截）？
    Q2：断连之后，【下一条】消息还能不能正常跑完？

用法：
    python scripts/repro_refresh_breaks_stream.py --base http://127.0.0.1:8096
"""
import argparse
import codecs
import io
import json
import subprocess
import sys
import threading
import time
import urllib.request

BASE = "http://127.0.0.1:8096"
REPORT = "target/refresh-repro.txt"


def req(method, path, body=None, token=None, timeout=120):
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    with urllib.request.urlopen(r, timeout=timeout) as resp:
        return resp.read().decode("utf-8", "replace")


def open_stream(token, message):
    r = urllib.request.Request(
        BASE + "/api/chat/stream",
        data=json.dumps({"message": message}, ensure_ascii=False).encode("utf-8"),
        headers={"Content-Type": "application/json; charset=utf-8",
                 "Accept": "text/event-stream",
                 "Authorization": "Bearer " + token},
        method="POST")
    return urllib.request.urlopen(r, timeout=300)


def read_frames(resp, limit=None, stop_after=None):
    """读帧；limit 给定时读到这么多帧就返回（用来模拟『读到第一帧就刷新』）。"""
    decoder = codecs.getincrementaldecoder("utf-8")("replace")
    buf = ""
    frames = []
    while True:
        chunk = resp.read(1)
        if not chunk:
            break
        buf += decoder.decode(chunk)
        while "\n\n" in buf:
            frame, buf = buf.split("\n\n", 1)
            frames.append(frame.strip())
            if stop_after and any(f.startswith(stop_after) for f in frames):
                return frames
            if limit and len(frames) >= limit:
                return frames
    return frames


def main():
    global BASE
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default=BASE)
    args = ap.parse_args()
    BASE = args.base.rstrip("/")

    u = "refreshprobe_%d" % int(time.time())
    reg = json.loads(req("POST", "/api/auth/register",
                         {"username": u, "password": "pw-probe-123456", "nickname": "probe"}))
    uid = reg["data"]["userId"]
    token = reg["data"]["token"]
    print("① 探针用户 %s" % uid)

    # ── 步骤 1：发一条，拿到第一个 delta 就断连（= 刷新页面）──────────────
    resp = open_stream(token, "我的订单 SO202611250001 到哪了?")
    frames_a = read_frames(resp, stop_after="event:delta")
    resp.close()  # ★ 浏览器刷新 = 连接直接断掉
    print("② 请求 A：读到 %d 帧就断连（模拟刷新）" % len(frames_a))
    print("   A 的首帧：%s" % (frames_a[0][:120] if frames_a else "(无)"))

    # ★ 站 41 的第二个缺口：首帧必须带会话号 ⇒ 前端立刻落盘 ⇒ 刷新后能回到【同一轮】
    first_payload = {}
    if frames_a:
        try:
            first_payload = json.loads(frames_a[0].split("data:", 1)[1])
        except Exception:  # noqa: BLE001
            first_payload = {}
    print("   ★ 首帧是否带会话号：%s" % ("是 → %s" % first_payload.get("sessionId")
                                       if first_payload.get("sessionId") else "否 ★ 刷新后回不到这一轮"))

    time.sleep(6)  # 给后端一点时间落库

    # ── 步骤 2：刷新后再发一条（用户视角的「刷新后新发的那条」）──────────
    frames_b = read_frames(open_stream(token, "我叫啥 我喜欢啥"))
    kinds = [f.split("\n")[0] for f in frames_b]
    print("③ 请求 B（刷新后新发）：%d 帧 %s" % (len(frames_b), kinds[:6]))
    done = [f for f in frames_b if f.startswith("event:done")]
    err = [f for f in frames_b if f.startswith("event:error")]
    if done:
        reply = json.loads(done[0].split("data:", 1)[1]).get("reply", "")
        print("   ⇒ ★ 正常完成，答复前 60 字：%s" % reply[:60].replace("\n", " "))
    elif err:
        print("   ⇒ ✘ 被拒/出错：%s" % err[0].replace("\n", " ")[:200])
    else:
        print("   ⇒ ✘ 没有 done 也没有 error（卡住）")

    # ── 步骤 3：看库里这两条落成了什么 ───────────────────────────────────
    out = subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres",
                          "-d", "customer_service", "-tAc",
                          "select role||'|'||coalesce(finish_reason,'-')||'|'||left(content,60)"
                          " from cs_message where user_id='%s' order by id;" % uid],
                         capture_output=True, text=True, encoding="utf-8", errors="replace")
    print("④ 库里这轮的消息（role|finish_reason|内容前 60 字）：")
    for line in (out.stdout or "").splitlines():
        print("   %s" % line)

    with io.open(REPORT, "w", encoding="utf-8") as fh:
        fh.write("A帧数=%d B帧数=%d\n" % (len(frames_a), len(frames_b)))
        fh.write((out.stdout or "") + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
