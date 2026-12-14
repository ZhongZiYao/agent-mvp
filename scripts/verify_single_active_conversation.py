#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 40：并发对话的端到端验证 —— 同一用户同时只允许一个对话在跑。

做什么
------
1) 登录一个探针账号（同一个 userId = 同一个「用户」）；
2) **并发**发起两个不同会话的流式对话；
3) 看第二个是不是被拒（错误帧里带 11003 / 「已有一个会话正在进行中」），
   以及第一个是不是**完整**跑完（没被掐断）。

为什么要有这个脚本
------------------
「并发时回复被截断」这个现象，用户是在浏览器里看到的（截图里三个对话两个半截），
但那是**前端 abort** 造成的；后端这一层要单独证明：
**后来的请求被明确拒绝，而不是让两个一起抢同一份状态。**

用法：
    python scripts/verify_single_active_conversation.py --base http://127.0.0.1:8096
"""
import argparse
import codecs
import json
import os
import subprocess
import sys
import threading
import time
import urllib.request

BASE = "http://127.0.0.1:8096"


def req(method, path, body=None, token=None, timeout=300):
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    with urllib.request.urlopen(r, timeout=timeout) as resp:
        return resp.read().decode("utf-8", "replace")


def stream_chat(token, message, out, index):
    """发一个流式对话，把收到的帧攒到 out[index]。"""
    r = urllib.request.Request(
        BASE + "/api/chat/stream",
        data=json.dumps({"message": message}, ensure_ascii=False).encode("utf-8"),
        headers={"Content-Type": "application/json; charset=utf-8",
                 "Accept": "text/event-stream",
                 "Authorization": "Bearer " + token},
        method="POST")
    frames = []
    # ★ 站 40：逐字节 read(1) 时【不能】对每个字节单独 decode ——
    #   中文是 3 字节，切开单独解码会变成 U+FFFD（乱码）⇒ 必须用增量解码器。
    decoder = codecs.getincrementaldecoder("utf-8")("replace")
    try:
        resp = urllib.request.urlopen(r, timeout=300)
        buf = ""
        while True:
            chunk = resp.read(1)
            if not chunk:
                break
            buf += decoder.decode(chunk)
            while "\n\n" in buf:
                frame, buf = buf.split("\n\n", 1)
                frames.append(frame.strip())
                if frame.startswith("event:done") or frame.startswith("event:error"):
                    resp.close()
                    out[index] = frames
                    return
    except Exception as e:  # noqa: BLE001
        frames.append("EXC:%s" % e)
    out[index] = frames


def event_of(frame):
    """取帧的事件名（帧的第一行可能是 id:，不能靠 split 取）。"""
    for line in frame.split("\n"):
        if line.startswith("event:"):
            return line[6:].strip()
    return "?"


def main():
    global BASE
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default=BASE)
    args = ap.parse_args()
    BASE = args.base.rstrip("/")

    u = "concprobe_%d" % int(time.time())
    p = "pw-probe-123456"
    reg = json.loads(req("POST", "/api/auth/register",
                         {"username": u, "password": p, "nickname": "conc probe"}))
    uid = reg["data"]["userId"]
    subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres", "-d", "customer_service",
                    "-c", "update cs_user set role='ADMIN' where user_id='%s';" % uid],
                   capture_output=True, text=True, encoding="utf-8", errors="replace")
    token = json.loads(req("POST", "/api/auth/login", {"username": u, "password": p}))["data"]["token"]
    print("① 探针用户就绪 userId=%s" % uid)

    out = [None, None]
    threads = [
        threading.Thread(target=stream_chat, args=(token, "我叫啥 我喜欢啥", out, 0)),
        threading.Thread(target=stream_chat, args=(token, "我叫啥 我喜欢啥", out, 1)),
    ]
    t0 = time.time()
    for t in threads:
        t.start()
    for t in threads:
        t.join(300)
    print("② 两个并发请求都结束，用时 %.1fs" % (time.time() - t0))

    for i, frames in enumerate(out):
        # ★ 帧头第一行现在是 id:（站 42 加的续订游标）⇒ 不能用 split("\n")[0] 当帧名
        kinds = [event_of(f) for f in (frames or [])]
        text = "\n".join(frames or [])
        print("── 第 %d 个请求：%d 帧 %s" % (i + 1, len(frames or []), kinds))
        if any(event_of(x) == "error" for x in frames):
            err = [f for f in frames if event_of(f) == "error"]
            print("   ⇒ 被拒：%s" % err[0].replace("\n", " ")[:220])
        elif any(event_of(x) == "done" for x in frames):
            print("   ⇒ 正常完成（完整答复）")

    rejected = sum(1 for f in out if f and any(event_of(x) == "error" for x in f))
    completed = sum(1 for f in out if f and any(event_of(x) == "done" for x in f))
    print("③ 结论：正常完成 %d 个 / 被拒 %d 个" % (completed, rejected))
    if completed == 1 and rejected == 1:
        print("   ⇒ ★ 符合预期：同一用户同时只有一个对话在跑，另一个被明确拒绝（而不是互相打断）")
        return 0
    print("   ⇒ ✘ 不符合预期")
    return 1


if __name__ == "__main__":
    sys.exit(main())
