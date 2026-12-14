#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 39：批量上传的端到端验证 —— SSE 事件不丢 + 解析吞吐。

两件事一起验：
① **SSE 不丢帧**：连上状态流 → 批量上传 N 份 → 数收到的 document 事件
   ⇒ 批量时以前会「数据库 READY、界面还显示待处理」（SSE 被并发 send 打断 + 重连无补偿）
② **解析吞吐**：每份从 PENDING 到 READY 的耗时 + 全部完成的墙钟时间
   ⇒ 用来对比 MinerU 的 --concurrency（1 vs 2/4）与 CPU/GPU 的差别

用法：
    python scripts/verify_batch_upload_stream.py --count 20 --type md
    python scripts/verify_batch_upload_stream.py --count 8  --type pdf
"""
import argparse
import codecs
import io
import json
import os
import subprocess
import sys
import threading
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))


def req(m, p, b=None, tok=None, files=None, timeout=600):
    h = {"Content-Type": "application/json; charset=utf-8"}
    if tok:
        h["Authorization"] = "Bearer " + tok
    d = None
    if files:
        bnd = "----p"
        buf = b""
        for k, (fn, ct, c) in files.items():
            buf += ("--%s\r\nContent-Disposition: form-data; name=\"%s\"; filename=\"%s\"\r\n"
                    "Content-Type: %s\r\n\r\n" % (bnd, k, fn, ct)).encode() + c + b"\r\n"
        buf += ("--%s--\r\n" % bnd).encode()
        h["Content-Type"] = "multipart/form-data; boundary=%s" % bnd
        d = buf
    elif b is not None:
        d = json.dumps(b, ensure_ascii=False).encode()
    r = urllib.request.Request(BASE + p, data=d, headers=h, method=m)
    return json.loads(urllib.request.urlopen(r, timeout=timeout).read().decode())


def q(sql):
    r = subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres",
                        "-d", "customer_service", "-tAc", sql],
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    return (r.stdout or "").strip()


def sse_collect(token, stop_event, out, stats):
    """连上状态流，把收到的事件塞进 out（list），帧计数实时写进 stats。"""
    r = urllib.request.Request(BASE + "/api/knowledge/stream",
                               headers={"Accept": "text/event-stream",
                                        "Authorization": "Bearer " + token})
    resp = urllib.request.urlopen(r, timeout=3600)
    buf = ""
    # ★ 站 40：逐字节 read(1) 时【不能】对每个字节单独 decode ——
    #   中文是 3 字节，切开单独解码会变成 U+FFFD ⇒ JSON 解析失败 ⇒ 被误判成「丢帧」。
    #   （站 39 的脚本就有这个坑，只是那次的文件名是纯 ASCII 才没暴露。）
    decoder = codecs.getincrementaldecoder("utf-8")("replace")
    while not stop_event.is_set():
        chunk = resp.read(1)
        if not chunk:
            break
        buf += decoder.decode(chunk)
        while "\n\n" in buf:
            frame, buf = buf.split("\n\n", 1)
            name = None
            data = []
            for line in frame.split("\n"):
                if line.startswith("event:"):
                    name = line[6:].strip()
                elif line.startswith("data:"):
                    data.append(line[5:].strip())
            if name not in ("document", "snapshot"):
                stats["other"] += 1
                continue
            stats[name] += 1
            if not data:
                stats["no_data"] += 1
                stats["samples"].append(("no_data", frame[:200]))
                continue
            raw = "".join(data)
            try:
                out.append((name, json.loads(raw)))
            except Exception:
                # ★ 以前这里是「静默 pass」⇒ 自己把帧丢了还怪后端（站 39 的坑）
                stats["bad_json"] += 1
                stats["samples"].append(("bad_json", frame[:300]))
    try:
        resp.close()
    except Exception:
        pass


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:8096")
    ap.add_argument("--count", type=int, default=20)
    ap.add_argument("--type", choices=["md", "pdf"], default="md")
    ap.add_argument("--keep", action="store_true")
    args = ap.parse_args()
    global BASE
    BASE = args.base.rstrip("/")

    u = "batchprobe_%d" % int(time.time())
    p = "pw-probe-123456"
    reg = req("POST", "/api/auth/register", {"username": u, "password": p, "nickname": "batch probe"})
    uid = reg["data"]["userId"]
    subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres", "-d", "customer_service",
                    "-c", "update cs_user set role='ADMIN' where user_id='%s';" % uid],
                   capture_output=True, text=True, encoding="utf-8", errors="replace")
    tok = req("POST", "/api/auth/login", {"username": u, "password": p})["data"]["token"]
    print("① 探针管理员就绪")

    events = []
    stats = {"document": 0, "snapshot": 0, "other": 0, "bad_json": 0, "no_data": 0, "samples": []}
    stop = threading.Event()
    t = threading.Thread(target=sse_collect, args=(tok, stop, events, stats), daemon=True)
    t.start()
    time.sleep(1.5)
    print("② SSE 已连上，开始批量上传 %d 份 %s" % (args.count, args.type))

    if args.type == "pdf":
        blob = io.open(os.path.join(HERE, "..", "target", "assets", "vector-formula-table.pdf"), "rb").read()
        ctype = "application/pdf"
        name = "batch-%d.pdf"
    else:
        blob = ("# 批量探针政策\n\n退款审核通过后 3 个工作日内原路退回，"
                "运费补偿上限 8.8 元。\n").encode("utf-8")
        ctype = "text/markdown"
        name = "batch-%d.md"

    t0 = time.time()
    docs = []
    for i in range(args.count):
        up = req("POST", "/api/knowledge/documents", tok=tok,
                 files={"file": (name % i, ctype, blob)})
        docs.append(up["data"]["docId"])
    upload_done = time.time() - t0
    print("③ %d 份上传接口返回：%.1fs（平均 %.2fs/份）"
          % (args.count, upload_done, upload_done / max(1, args.count)))

    deadline = time.time() + 900
    while time.time() < deadline:
        ready = q("select count(*) from cs_knowledge_document where doc_id in (%s) and status='READY';"
                  % ",".join("'%s'" % d for d in docs))
        if ready == str(len(docs)):
            break
        time.sleep(2)
    total = time.time() - t0
    print("④ 全部解析完成：%.1fs（解析阶段 %.1fs，平均 %.1fs/份）"
          % (total, total - upload_done, (total - upload_done) / max(1, args.count)))
    print("   状态分布：%s" % q("select status||'='||count(*) from cs_knowledge_document "
                               "where doc_id in (%s) group by status;"
                               % ",".join("'%s'" % d for d in docs)).replace("\n", " "))

    # ★ 等一个周期（服务端每 5 秒推一次快照）⇒ 让「自愈」这条路径也有机会发生
    time.sleep(7)
    doc_events = [e for e in events if e[0] == "document"]
    snapshots = [e for e in events if e[0] == "snapshot"]
    ready_ids = set()
    for _, payload in doc_events:
        if isinstance(payload, dict) and payload.get("status") == "READY":
            ready_ids.add(payload.get("docId"))
    missing = [d for d in docs if d not in ready_ids]
    # ★ 事件明细：按 (帧类型, 状态) 计数 —— 一眼看出「是没收到」还是「收到的是别的状态」
    breakdown = {}
    for _, payload in doc_events:
        status = payload.get("status") if isinstance(payload, dict) else "?"
        breakdown[status] = breakdown.get(status, 0) + 1
    snap_sizes = [len(p) for _, p in snapshots if isinstance(p, list)]
    print("⑤ SSE 事件：document %d 条 %s｜snapshot %d 帧（每帧 %s 份）"
          % (len(doc_events), breakdown, len(snapshots), snap_sizes[:5]))
    print("   帧统计：%s" % {k: v for k, v in stats.items() if k != "samples"})
    if stats["samples"]:
        print("   ⚠ 异常帧样本：%s" % stats["samples"][:2])
    print("   ⇒ %s" % ("★ 没丢帧：每份文档的 READY 都推送到了" if not missing
                        else "✘ 丢了 %d 份的 READY 事件：%s" % (len(missing), missing[:5])))
    # ★ 兜底判定：即使单帧丢了，只要最后【快照帧】里全是最新的 READY，界面照样会自愈
    healed_all = False
    if snapshots and isinstance(snapshots[-1][1], list):
        snap_ready = {d.get("docId") for d in snapshots[-1][1] if d.get("status") == "READY"}
        healed = [d for d in missing if d in snap_ready]
        healed_all = not missing or len(healed) == len(missing)
        print("   ⇒ 快照兜底：缺 %d 帧单事件，其中 %d 份已被后续快照覆盖（界面会自愈）"
              % (len(missing), len(healed)))

    if not args.keep:
        for d in docs:
            try:
                req("DELETE", "/api/knowledge/documents/%s" % d, tok=tok)
            except Exception:
                pass
        time.sleep(1)
        for s in ("delete from cs_message where user_id='%s'" % uid,
                  "delete from cs_audit_log where user_id='%s'" % uid,
                  "delete from cs_session where user_id='%s'" % uid,
                  "delete from cs_user where user_id='%s'" % uid):
            subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres",
                            "-d", "customer_service", "-c", s],
                           capture_output=True, text=True, encoding="utf-8", errors="replace")
        print("⑥ 已清理")
    stop.set()
    # ★ 退出码看【界面最终是否正确】：单帧丢了但快照兜住了 ⇒ 算通过
    return 0 if (not missing or healed_all) else 1


if __name__ == "__main__":
    sys.exit(main())
