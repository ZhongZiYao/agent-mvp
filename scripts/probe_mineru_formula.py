#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 38：直连 MinerU 服务测【公式识别】（绕过应用层，隔离变量）。

用法：
    python scripts/probe_mineru_formula.py --base http://127.0.0.1:8001 --tier standard
    python scripts/probe_mineru_formula.py --base http://127.0.0.1:8000 --tier basic
"""
import argparse
import hashlib
import json
import os
import sys
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
ASSET = os.path.join(HERE, "..", "target", "assets", "asset-table-formula.pdf")


def req(method, url, data=None, headers=None, timeout=600):
    r = urllib.request.Request(url, data=data, headers=headers or {}, method=method)
    with urllib.request.urlopen(r, timeout=timeout) as resp:
        return resp.read()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:8001")
    ap.add_argument("--tier", default="standard")
    ap.add_argument("--file", default=ASSET)
    args = ap.parse_args()
    base = args.base.rstrip("/")

    with open(args.file, "rb") as fh:
        blob = fh.read()
    sha = hashlib.sha256(blob).hexdigest()
    print("① 文件 %s（%d 字节） tier=%s" % (os.path.basename(args.file), len(blob), args.tier))

    body = json.dumps({
        "files": [{"file_name": os.path.basename(args.file), "bytes": len(blob), "sha256sum": sha}],
        "tier": args.tier,
        "ocr_mode": "auto",
        "output_formats": ["default", "latex"],
    }).encode("utf-8")
    receipt = json.loads(req("POST", base + "/v1/tasks", body,
                             {"Content-Type": "application/json"}))
    task_id = receipt["task_id"]
    print("② 提交任务 taskId=%s status=%s" % (task_id, receipt.get("status")))

    upload = (receipt.get("files") or [{}])[0].get("upload") or {}
    url = upload.get("url")
    if url:
        headers = dict(upload.get("headers") or {})
        headers["Content-Type"] = "application/pdf"
        req("PUT", url, blob, headers)
        print("③ 已上传字节（%d）" % len(blob))

    deadline = time.time() + 600
    state = None
    while time.time() < deadline:
        time.sleep(3)
        detail = json.loads(req("GET", base + "/v1/tasks/" + task_id))
        files = detail.get("files") or [{}]
        state = files[0].get("status")
        if state in ("completed", "failed"):
            break
    print("④ 任务终态：%s" % state)
    if state != "completed":
        print("   detail=%s" % json.dumps(detail, ensure_ascii=False)[:400])
        return 1

    result_url = (detail.get("files") or [{}])[0].get("result_url")
    if not result_url:
        print("   没有 result_url")
        return 1
    if result_url.startswith("/"):
        result_url = base + result_url
    raw = req("GET", result_url)
    if raw[:2] == b"PK":
        # ★ standard 档返回的是【ZIP】（markdown.md / middle_json.json / layout.json …）
        #   ⇒ 必须解压后读 markdown.md，否则会把二进制当文本（曾误判成「含 LaTeX」）。
        import io as _io
        import zipfile
        with zipfile.ZipFile(_io.BytesIO(raw)) as zf:
            names = zf.namelist()
            print("⑤ 结果是 ZIP：%s" % ", ".join(names[:8]))
            md = ""
            for name in names:
                if name.endswith("markdown.md") or name.endswith(".md"):
                    md = zf.read(name).decode("utf-8", "replace")
                    # ★ 存下来：手抄会出错（MinerU 真实输出必须落盘再对比）
                    save = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                        "..", "target", "assets", "mineru-real.md")
                    with open(save, "w", encoding="utf-8") as fh:
                        fh.write(md)
                    print("   已保存真实 markdown → target/assets/mineru-real.md")
                    print("   —— %s ——" % name)
                    print(md[:1800])
                    break
            all_text = md
            for name in names:
                if name.endswith(".json"):
                    all_text += zf.read(name).decode("utf-8", "replace")
    else:
        content = raw.decode("utf-8", "replace")
        all_text = content
        print("⑤ 解析结果（%d 字符）：\n%s" % (len(content), content[:1800]))
    has_latex = ("\\frac" in all_text) or ("$$" in all_text) or ("\\sum" in all_text) or ("\\text" in all_text)
    has_img = ("images/" in all_text) or (".jpg" in all_text)
    print("⑥ 公式判定：%s ｜ 图片引用：%s"
          % ("★ 含 LaTeX 公式" if has_latex else "✘ 没有 LaTeX（公式仍是图片）", "有" if has_img else "无"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
