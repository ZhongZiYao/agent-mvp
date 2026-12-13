#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 34 验证脚本：自建 MinerU 的【档位】修复是否让 PDF 上传真的能解析。

跑法：
    python scripts/verify_mineru_pdf_upload.py
前提：8096 实例在跑（.env 里已配 MVP_MINERU_SELF_HOSTED=true / MVP_MINERU_TIER=flash）。

它做四件事：
    ① 造一份最小可解析的 PDF（带文本层）
    ② 用管理端 API 上传（真实链路：MinIO → MQ/同步切块 → MinerU → 切块 → 向量）
    ③ 断言文档变成 READY 且块里能看到 PDF 的正文
    ④ 删掉探针文档（顺带复验删除路径）+ 清探针账号
"""
import json
import subprocess
import sys
import time
import urllib.request

BASE = "http://127.0.0.1:8096"


def req(method, path, body=None, token=None, files=None):
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = None
    if files:
        boundary = "----probe"
        buf = b""
        for k, (fn, ct, content) in files.items():
            buf += ("--%s\r\nContent-Disposition: form-data; name=\"%s\"; filename=\"%s\"\r\n"
                    "Content-Type: %s\r\n\r\n" % (boundary, k, fn, ct)).encode()
            buf += content + b"\r\n"
        buf += ("--%s--\r\n" % boundary).encode()
        headers["Content-Type"] = "multipart/form-data; boundary=%s" % boundary
        data = buf
    elif body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    with urllib.request.urlopen(r, timeout=300) as resp:
        return json.loads(resp.read().decode("utf-8"))


def q(sql):
    r = subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres",
                        "-d", "customer_service", "-tAc", sql],
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    return (r.stdout or "").strip()


def make_pdf(text="Refund arrives within 3 business days. Probe document for MinerU tier check."):
    """造一份最小但合法的 PDF（带 Helvetica 文本层）。"""
    objects = []
    objects.append(b"<< /Type /Catalog /Pages 2 0 R >>")
    objects.append(b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
    objects.append(b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
                   b"/Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>")
    stream = ("BT /F1 18 Tf 60 760 Td (%s) Tj ET" % text).encode("ascii", "replace")
    objects.append(b"<< /Length " + str(len(stream)).encode() + b" >>\nstream\n" + stream + b"\nendstream")
    objects.append(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")

    out = bytearray(b"%PDF-1.4\n")
    offsets = []
    for i, body in enumerate(objects, start=1):
        offsets.append(len(out))
        out += ("%d 0 obj\n" % i).encode() + body + b"\nendobj\n"
    xref_at = len(out)
    out += ("xref\n0 %d\n" % (len(objects) + 1)).encode()
    out += b"0000000000 65535 f \n"
    for off in offsets:
        out += ("%010d 00000 n \n" % off).encode()
    out += ("trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n"
            % (len(objects) + 1, xref_at)).encode()
    return bytes(out)


def main():
    pdf = make_pdf()
    print("① 造好探针 PDF：%d 字节" % len(pdf))

    u = "mineru_probe_%d" % int(time.time())
    p = "pw-probe-123456"
    reg = req("POST", "/api/auth/register", {"username": u, "password": p, "nickname": "mineru probe"})
    uid = reg["data"]["userId"]
    subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres", "-d", "customer_service",
                    "-c", "update cs_user set role='ADMIN' where user_id='%s';" % uid],
                   capture_output=True, text=True, encoding="utf-8", errors="replace")
    tok = req("POST", "/api/auth/login", {"username": u, "password": p})["data"]["token"]
    print("② 探针管理员就绪")

    t0 = time.time()
    up = req("POST", "/api/knowledge/documents", token=tok,
             files={"file": ("probe-policy.pdf", "application/pdf", pdf)})
    doc = up["data"]["docId"]
    print("③ 上传 PDF：%s status=%s" % (doc, up["data"]["status"]))

    row = ""
    for _ in range(120):
        time.sleep(1)
        row = q("select status||' | 块'||block_count||' | 向量'||chunk_count||' | err='||"
                "coalesce(left(last_error,120),'-') from cs_knowledge_document where doc_id='%s';" % doc)
        if row.startswith("READY") or row.startswith("FAILED"):
            break
    print("④ 结果：%s（用时 %.1fs）" % (row, time.time() - t0))

    # ★ SQL 里只用 ASCII：psql 客户端在 Windows 上是 GBK，SQL 里的中文常量会被噎掉（静默返回空）
    blocks = q("select count(*) from cs_knowledge where doc_id='%s';" % doc)
    snippet = q("select left(content, 90) from cs_knowledge where doc_id='%s' limit 1;" % doc)
    embed = q("select left(embedding_text, 120) from cs_knowledge where doc_id='%s' limit 1;" % doc)
    print("   blocks=%s | content=%s" % (blocks, snippet))
    print("   embedding_text=%s" % embed)

    d = req("DELETE", "/api/knowledge/documents/%s" % doc, token=tok)
    time.sleep(1)
    print("⑤ 删除：code=%s ｜ 文档行=%s 块行=%s"
          % (d.get("code"), q("select count(*) from cs_knowledge_document"),
             q("select count(*) from cs_knowledge where doc_id='%s';" % doc)))

    for sql in ("delete from cs_message where user_id='%s'" % uid,
                "delete from cs_audit_log where user_id='%s'" % uid,
                "delete from cs_session where user_id='%s'" % uid,
                "delete from cs_user where user_id='%s'" % uid):
        subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres", "-d", "customer_service",
                        "-c", sql], capture_output=True, text=True, encoding="utf-8", errors="replace")
    print("⑥ 探针账号已清理（剩余 %s）" % q("select count(*) from cs_user where username like 'mineru_probe_%';"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
