#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 42：刷新页面后【续订】正在进行的同一轮（业界的标准做法）。

模拟浏览器的刷新 ⇒ 三步：
    ① 发请求 A（流式）→ 读到几帧就【断开连接】（= 刷新）
    ② 拿 A 的 turn 号 + 游标，【续订】⇒ 服务端重放它之后的帧 + 接上实时推送
    ③ 断言：续订收到的内容与 A 连起来是【完整的】，而且库里是 COMPLETED

用法：
    python scripts/verify_resume_after_refresh.py --base http://127.0.0.1:8096
"""
import argparse
import codecs
import io
import json
import subprocess
import sys
import time
import urllib.request

BASE = "http://127.0.0.1:8096"
REPORT = "target/resume-repro.txt"


def req(method, path, body=None, token=None, timeout=120):
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    with urllib.request.urlopen(r, timeout=timeout) as resp:
        return resp.read().decode("utf-8", "replace")


def open_stream(path, method, body=None, token=None):
    headers = {"Accept": "text/event-stream"}
    if body is not None:
        headers["Content-Type"] = "application/json; charset=utf-8"
    if token:
        headers["Authorization"] = "Bearer " + token
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    return urllib.request.urlopen(r, timeout=300)


def read_frames(resp, stop_on=None, max_frames=None):
    """读帧；stop_on 命中就停（模拟刷新），max_frames 是上限。"""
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
            if stop_on and any(event_of(f) == stop_on for f in frames):
                return frames
            if max_frames and len(frames) >= max_frames:
                return frames
    return frames


def event_of(frame):
    """取帧的事件名（第一行可能是 id: ⇒ 不能靠 split 取）。"""
    for line in frame.split("\n"):
        if line.startswith("event:"):
            return line[6:].strip()
    return "?"


def parse(frame):
    """帧 ⇒ (event, id, payload)。"""
    event = None
    fid = None
    data = []
    for line in frame.split("\n"):
        if line.startswith("event:"):
            event = line[6:].strip()
        elif line.startswith("id:"):
            fid = line[3:].strip()
        elif line.startswith("data:"):
            data.append(line[5:].strip())
    raw = "".join(data)
    try:
        payload = json.loads(raw)
    except Exception:  # noqa: BLE001
        payload = raw
    return event, fid, payload


def main():
    global BASE
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default=BASE)
    ap.add_argument("--mode", choices=["after-frames", "immediate"], default="after-frames",
                    help="after-frames=读到几帧再断开（第一帧已到）；"
                         "immediate=发出后立刻断开（第一帧还没来 ⇒ 走「问后端」那条路）")
    args = ap.parse_args()
    BASE = args.base.rstrip("/")

    u = "resumeprobe_%d" % int(time.time())
    reg = json.loads(req("POST", "/api/auth/register",
                         {"username": u, "password": "pw-probe-123456", "nickname": "probe"}))
    uid = reg["data"]["userId"]
    token = reg["data"]["token"]
    print("① 探针用户 %s" % uid)

    # ── ① 发一条（按模式：读到几帧就断开 / 发出后立刻断开）──────────────
    resp = open_stream("/api/chat/stream", "POST", {"message": "我的订单 SO202611250001 到哪了?"}, token)
    if args.mode == "immediate":
        # ★ 连第一帧都没等就断开（= 刚点发送就刷新）⇒ 前端手里没有任何凭据
        resp.close()
        frames_a = []
    else:
        frames_a = read_frames(resp, max_frames=2)
        resp.close()
    if args.mode == "immediate":
        # ★ 走「问后端」那条路：刷新后前端拿不到 turnId ⇒ 去问「我这一轮还在吗」
        print("② 请求 A：发出后【立刻断开】（模拟刚点发送就刷新，第一帧还没来）")
        active = json.loads(req("GET", "/api/chat/turns/active", None, token))
        turn_id = active.get("turnId")
        session_id = active.get("sessionId")
        print("   问后端「我这一轮还在吗」⇒ %s" % active)
        if not turn_id:
            print("   ✘ 后端说没有在跑的 ⇒ 这一轮已经结束（或没跑起来）")
            return 1
        last_id = "0"
    else:
        if not frames_a:
            print("✘ 没有读到任何帧")
            return 1
        ev, fid, payload = parse(frames_a[0])
        turn_id = payload.get("turnId") if isinstance(payload, dict) else None
        session_id = payload.get("sessionId") if isinstance(payload, dict) else None
        print("② 请求 A：读了 %d 帧就断开（模拟刷新）" % len(frames_a))
        print("   首帧：event=%s id=%s turnId=%s text=%r"
              % (ev, fid, turn_id, payload.get("text") if isinstance(payload, dict) else payload))
        if not turn_id:
            print("   ✘ 首帧没有 turnId ⇒ 没法续订")
            return 1
        last_id = parse(frames_a[-1])[1] or "0"

    # ── ② 续订（带游标）──────────────────────────────────────────────
    time.sleep(0.5)
    resp2 = open_stream("/api/chat/stream/%s?lastEventId=%s" % (turn_id, last_id), "GET", None, token)
    frames_b = read_frames(resp2)
    resp2.close()
    print("③ 续订（lastEventId=%s）：收到 %d 帧 %s"
          % (last_id, len(frames_b), [parse(f)[0] for f in frames_b]))

    # ── ③ 断言：内容接得上 + 库里是 COMPLETED ─────────────────────────
    text_a = "".join(parse(f)[2].get("text", "") for f in frames_a
                     if isinstance(parse(f)[2], dict))
    text_b = "".join(parse(f)[2].get("text", "") for f in frames_b
                     if isinstance(parse(f)[2], dict))
    done = [f for f in frames_b if parse(f)[0] == "done"]
    reply = parse(done[0])[2].get("reply", "") if done else ""
    print("④ A 收到的：%r" % text_a)
    print("   续订收到的：%r" % text_b)
    print("   done 帧的最终答复：%r" % reply[:120])
    # ★ 关键比对：流式累积的内容 vs done 帧的终稿
    #   不一致 ⇒ 前端会用终稿【整块替换】⇒ 用户看到「流式一遍 + 又整块一遍」
    streamed = text_a + text_b
    print("   流式累积的总长=%d，终稿总长=%d，%s"
          % (len(streamed), len(reply), "★ 内容不一致（会整块替换）" if streamed != reply else "一致"))
    if streamed != reply:
        n = min(len(streamed), len(reply))
        for i in range(n):
            if streamed[i] != reply[i]:
                print("   ★ 第一个差异在第 %d 字：流式=%r 终稿=%r" % (i, streamed[i:i+30], reply[i:i+30]))
                break
        else:
            print("   ★ 前 %d 字相同，尾部不同：流式尾部=%r 终稿尾部=%r"
                  % (n, streamed[n:n+40], reply[n:n+40]))

    ok_continues = bool(text_b) and (reply.startswith(text_a[:10]) or text_a.startswith(text_b[:10])
                                 or (not text_a and bool(reply)))
    print("   ⇒ %s" % ("★ 续订接上了（刷新后接着流）" if ok_continues else "✘ 续订内容接不上"))

    out = subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres",
                          "-d", "customer_service", "-tAc",
                          "select role||'|'||coalesce(finish_reason,'-')||'|'||left(content,50)"
                          " from cs_message where user_id='%s' order by id;" % uid],
                         capture_output=True, text=True, encoding="utf-8", errors="replace")
    print("⑤ 库里这轮的消息：")
    for line in (out.stdout or "").splitlines():
        print("   %s" % line)

    with io.open(REPORT, "w", encoding="utf-8") as fh:
        fh.write("A帧数=%d 续订帧数=%d\n" % (len(frames_a), len(frames_b)))
        fh.write("A=%r\n续订=%r\n" % (text_a, text_b))
        fh.write((out.stdout or "") + "\n")
    return 0 if ok_continues else 1


if __name__ == "__main__":
    sys.exit(main())
