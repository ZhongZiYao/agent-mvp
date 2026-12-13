#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 35 活体验证：MinIO 不可用时删除文档 ⇒ 结果必须【如实带出】文件没删掉。

跑法：
    python scripts/verify_delete_with_minio_down.py
前提：8096 实例在跑（带 .env 的 MQ 配置）。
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
            buf += ("--%s\r\nContent-Disposition: form-data; name=\"%s\"; filename=\"%s\"\r\nContent-Type: %s\r\n\r\n"
                    % (boundary, k, fn, ct)).encode()
            buf += content + b"\r\n"
        buf += ("--%s--\r\n" % boundary).encode()
        headers["Content-Type"] = "multipart/form-data; boundary=%s" % boundary
        data = buf
    elif body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    r = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    with urllib.request.urlopen(r, timeout=180) as resp:
        return json.loads(resp.read().decode("utf-8"))


def q(sql):
    r = subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres",
                        "-d", "customer_service", "-tAc", sql],
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    return (r.stdout or "").strip()


def minio_objects():
    r = subprocess.run(["docker", "exec", "mvp-minio",
                        "/opt/bitnami/minio-client/bin/mc", "ls", "--recursive", "local/mvp-knowledge"],
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    return [l for l in (r.stdout or "").splitlines() if l.strip()]


def main():
    u = "delprobe_%d" % int(time.time())
    p = "pw-probe-123456"
    reg = req("POST", "/api/auth/register", {"username": u, "password": p, "nickname": "del probe"})
    uid = reg["data"]["userId"]
    subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres", "-d", "customer_service",
                    "-c", "update cs_user set role='ADMIN' where user_id='%s';" % uid],
                   capture_output=True, text=True, encoding="utf-8", errors="replace")
    tok = req("POST", "/api/auth/login", {"username": u, "password": p})["data"]["token"]
    print("① 探针管理员就绪")

    content = "# 站35 删除探针\n\n这是一份用于验证删除路径的探针文档。\n".encode("utf-8")
    up = req("POST", "/api/knowledge/documents", token=tok,
             files={"file": ("del-probe.md", "text/markdown", content)})
    doc = up["data"]["docId"]
    print("② 上传：%s status=%s" % (doc, up["data"]["status"]))
    for _ in range(60):
        time.sleep(0.5)
        row = q("select status from cs_knowledge_document where doc_id='%s';" % doc)
        if row == "READY":
            break
    print("③ 切块完成：%s；MinIO 对象数=%d" % (row, len(minio_objects())))

    print("④ 停掉 MinIO（模拟对象存储不可用）")
    subprocess.run(["docker", "stop", "-t", "5", "mvp-minio"], capture_output=True, text=True)
    time.sleep(2)

    d = req("DELETE", "/api/knowledge/documents/%s" % doc, token=tok)
    data = d.get("data") or {}
    print("⑤ 删除结果：objectCleaned=%s" % data.get("objectCleaned"))
    print("   warning=%s" % data.get("warning"))
    print("   DB：cs_knowledge_document=%s cs_knowledge=%s cs_knowledge_vector=%s"
          % (q("select count(*) from cs_knowledge_document"),
             q("select count(*) from cs_knowledge"), q("select count(*) from cs_knowledge_vector")))

    print("⑥ 恢复 MinIO ⇒ 那个对象应该还在（这就是泄漏的那一份）")
    subprocess.run(["docker", "start", "mvp-minio"], capture_output=True, text=True)
    for _ in range(30):
        time.sleep(1)
        objs = minio_objects()
        if objs:
            break
    print("   MinIO 对象数=%d → %s" % (len(objs), objs))
    leftover = [o for o in objs if doc in o]

    if leftover:
        print("⑦ 手工清理残留对象（验证「能清但没人来清」）")
        for o in leftover:
            key = o.split("STANDARD ", 1)[-1].strip()
            subprocess.run(["docker", "exec", "mvp-minio", "/opt/bitnami/minio-client/bin/mc",
                            "rm", "--force", "local/mvp-knowledge/" + key],
                           capture_output=True, text=True, encoding="utf-8", errors="replace")
        print("   清理后 MinIO 对象数=%d" % len(minio_objects()))

    for sql in ("delete from cs_message where user_id='%s'" % uid,
                "delete from cs_audit_log where user_id='%s'" % uid,
                "delete from cs_session where user_id='%s'" % uid,
                "delete from cs_user where user_id='%s'" % uid):
        subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres", "-d", "customer_service",
                        "-c", sql], capture_output=True, text=True, encoding="utf-8", errors="replace")
    print("⑧ 探针账号已清理（剩余 %s）" % q("select count(*) from cs_user where username like 'delprobe_%';"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
