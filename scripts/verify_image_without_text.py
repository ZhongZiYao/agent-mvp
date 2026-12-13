#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 38b：上传【没有文字的图片】会怎样？（纯图片 / 极少文字 / 正常文字）

要回答的问题：图片 OCR 抽不出文字时，
  · 会切出块吗？块正文是空的吗？
  · 向量文本是空的吗？空文本会不会算出一条「无意义的向量」？
  · 检索时这条会不会变成噪声？

用法：python scripts/verify_image_without_text.py
前提：8096 实例在跑。
"""
import io
import json
import os
import subprocess
import sys
import time
import urllib.request

BASE = "http://127.0.0.1:8096"
ASSETS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "target", "assets")


def req(m, p, b=None, tok=None, files=None):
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
    return json.loads(urllib.request.urlopen(r, timeout=600).read().decode())


def q(sql):
    r = subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres",
                        "-d", "customer_service", "-tAc", sql],
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    return (r.stdout or "").strip()


def build_images():
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    os.makedirs(ASSETS, exist_ok=True)
    out = []
    # ① 纯图形、无任何文字
    fig = plt.figure(figsize=(4, 3), dpi=120)
    ax = fig.add_axes([0, 0, 1, 1])
    ax.set_facecolor("#4a6fa5")
    ax.set_xticks([]); ax.set_yticks([])
    p1 = os.path.join(ASSETS, "img-blank.png")
    fig.savefig(p1, facecolor="#4a6fa5")
    plt.close(fig)
    out.append(("纯图形无文字", p1))
    # ② 只有一个字符
    fig = plt.figure(figsize=(4, 3), dpi=120)
    fig.text(0.4, 0.45, "7", fontsize=40)
    p2 = os.path.join(ASSETS, "img-tiny.png")
    fig.savefig(p2, facecolor="white")
    plt.close(fig)
    out.append(("只有一个字符", p2))
    return out


def main():
    images = build_images()
    u = "imgprobe_%d" % int(time.time())
    p = "pw-probe-123456"
    reg = req("POST", "/api/auth/register", {"username": u, "password": p, "nickname": "img probe"})
    uid = reg["data"]["userId"]
    subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres", "-d", "customer_service",
                    "-c", "update cs_user set role='ADMIN' where user_id='%s';" % uid],
                   capture_output=True, text=True, encoding="utf-8", errors="replace")
    tok = req("POST", "/api/auth/login", {"username": u, "password": p})["data"]["token"]

    for label, path in images:
        blob = io.open(path, "rb").read()
        up = req("POST", "/api/knowledge/documents", tok=tok,
                 files={"file": (os.path.basename(path), "image/png", blob)})
        doc = up["data"]["docId"]
        row = ""
        for _ in range(180):
            time.sleep(1)
            row = q("select status||' b='||block_count||' v='||chunk_count||' err='||"
                    "coalesce(left(last_error,120),'-') from cs_knowledge_document where doc_id='%s';" % doc)
            if row.startswith("READY") or row.startswith("FAILED"):
                break
        print("\n▶ %s（%d 字节）→ %s" % (label, len(blob), row))
        blocks = q("select coalesce(content,'(null)') from cs_knowledge where doc_id='%s' order by chunk_index;" % doc)
        vecs = q("select coalesce(content,'(null)') from cs_knowledge_vector where doc_id='%s' order by chunk_index;" % doc)
        print("   块表 content：%s" % (blocks[:300].replace("\n", "\\n") if blocks else "(无块)"))
        print("   块表 embedding_text：%s" % (q("select coalesce(embedding_text,'(null)') from cs_knowledge where doc_id='%s' order by chunk_index;" % doc)[:300].replace("\n", "\\n") or "(无块)"))
        print("   向量表 content：%s" % (vecs[:300].replace("\n", "\\n") if vecs else "(无向量行)"))
        req("DELETE", "/api/knowledge/documents/%s" % doc, tok=tok)
        time.sleep(1)

    for s in ("delete from cs_message where user_id='%s'" % uid, "delete from cs_audit_log where user_id='%s'" % uid,
              "delete from cs_session where user_id='%s'" % uid, "delete from cs_user where user_id='%s'" % uid):
        subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres", "-d", "customer_service",
                        "-c", s], capture_output=True, text=True, encoding="utf-8", errors="replace")
    print("\n已清理")
    return 0


if __name__ == "__main__":
    sys.exit(main())
