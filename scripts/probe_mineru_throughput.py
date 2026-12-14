#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 39：量 MinerU 服务端自己的【批量吞吐】（绕开应用层，隔离变量）。

为什么要有这个脚本
------------------
应用侧的批量耗时（154.5s / 20 份）里混了三段东西：
    上传接口 → MQ → 消费线程 → MinerU 轮询（每 5 秒一次）→ 切块 → 嵌入 → 入库
⇒ 光看端到端数字，分不清「 MinerU 慢」还是「轮询粒度粗」还是「MQ 消费慢」。

本脚本只压 MinerU 本身：一次提交 N 个任务，轮询到全部完成，
输出【每个文件的完成时刻】⇒ 立刻能看出：
    · 服务端并发是不是真的并行（完成时刻是不是分成几批）；
    · 单份解析的真实耗时（第一个完成 vs 最后一个完成）；
    · `--concurrency` 调到 4 到底有没有用。

用法：
    python scripts/probe_mineru_throughput.py --base http://127.0.0.1:8000 --tier basic --count 8
"""
import argparse
import hashlib
import json
import os
import sys
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_ASSET = os.path.join(HERE, "..", "target", "assets", "vector-formula-table.pdf")


def req(method, url, data=None, headers=None, timeout=900):
    r = urllib.request.Request(url, data=data, headers=headers or {}, method=method)
    with urllib.request.urlopen(r, timeout=timeout) as resp:
        return resp.read()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:8000")
    ap.add_argument("--tier", default="basic")
    ap.add_argument("--count", type=int, default=8)
    ap.add_argument("--file", default=DEFAULT_ASSET)
    args = ap.parse_args()
    base = args.base.rstrip("/")

    with open(args.file, "rb") as fh:
        blob = fh.read()
    sha = hashlib.sha256(blob).hexdigest()
    name = os.path.basename(args.file)
    print("① 服务 %s tier=%s 文件 %s（%d 字节）× %d 份"
          % (base, args.tier, name, len(blob), args.count))

    t0 = time.time()
    receipt = json.loads(req("POST", base + "/v1/tasks", json.dumps({
        "files": [{"file_name": name, "bytes": len(blob), "sha256sum": sha}] * args.count,
        "tier": args.tier,
        "ocr_mode": "auto",
        "output_formats": ["default"],
    }).encode("utf-8"), {"Content-Type": "application/json"}))
    task_id = receipt["task_id"]
    print("② 提交任务 taskId=%s（%.2fs）" % (task_id, time.time() - t0))

    files = receipt.get("files") or []
    for item in files:
        upload = item.get("upload") or {}
        if upload.get("url"):
            headers = dict(upload.get("headers") or {})
            headers["Content-Type"] = "application/pdf"
            req("PUT", upload["url"], blob, headers)
    print("③ 字节已上传（%d 个文件槽位）" % len(files))

    done = {}
    deadline = time.time() + 900
    while len(done) < args.count and time.time() < deadline:
        raw = json.loads(req("GET", base + "/v1/tasks/" + task_id))
        for item in raw.get("files") or []:
            status = item.get("status")
            if status in ("completed", "failed") and item.get("file_id") not in done:
                done[item["file_id"]] = (status, time.time() - t0)
        time.sleep(0.5)

    total = time.time() - t0
    times = sorted(v[1] for v in done.values())
    print("④ 完成 %d/%d，总耗时 %.1fs" % (len(done), args.count, total))
    if times:
        print("   各份完成时刻（秒）：%s" % ", ".join("%.1f" % t for t in times))
        print("   ⇒ 首份 %.1fs、末份 %.1fs、跨度 %.1fs（跨度远小于总耗时 ⇒ 并行是真的）"
              % (times[0], times[-1], times[-1] - times[0]))
    failed = [k for k, v in done.items() if v[0] == "failed"]
    if failed:
        print("   ⚠ 失败 %d 份" % len(failed))
    return 0 if len(done) == args.count else 1


if __name__ == "__main__":
    sys.exit(main())
