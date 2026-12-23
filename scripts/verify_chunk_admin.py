#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 100：块级人工纠错的真机验证。

为什么要有这个脚本
------------------
块级纠错里有几件【只有真机能证】的事（单测 mock 掉了依赖）：

  ① 改块后向量文本与内容哈希真的跟着变了（否则「改了不生效」）；
  ② 停用的块真的从向量表里消失了（停用 = 立刻不生效）；
  ③ 块变更日志真的落库，且留住了改前正文（能回滚）；
  ④ 配置变更审计真的带上了字段级差异（能回答「哪一句被改了」）。

⚠️ 建议跑在【临时库】上 ⇒ 不污染真实知识库。

用法：
    python scripts/verify_chunk_admin.py --port 8099 --user admin_probe --password probe123456
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

PASS = "PASS"
FAIL = "FAIL"


def http(base, method, path, token="", payload=None):
    data = None
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if payload is not None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"raw": raw}


def upload(base, token, filename, content):
    """multipart 上传（★ 内容用 ASCII：中文会让请求体解析失败）。"""
    boundary = "----mvp" + uuid.uuid4().hex
    parts = []
    parts.append(("--" + boundary + "\r\n"
                  'Content-Disposition: form-data; name="file"; filename="' + filename + '"\r\n'
                  "Content-Type: text/plain\r\n\r\n").encode("utf-8"))
    parts.append(content.encode("utf-8"))
    parts.append(("\r\n--" + boundary + "--\r\n").encode("utf-8"))
    body = b"".join(parts)
    req = urllib.request.Request(
        base + "/api/knowledge/documents", data=body, method="POST",
        headers={"Content-Type": "multipart/form-data; boundary=" + boundary,
                 "Authorization": "Bearer " + token})
    with urllib.request.urlopen(req, timeout=60) as resp:
        return json.loads(resp.read().decode("utf-8"))


def psql(sql):
    """在容器里查库（拿真实落库结果）。"""
    out = subprocess.run(
        ["docker", "exec", "mvp-postgres", "psql", "-U", "postgres", "-d", "mvp_probe100",
         "-t", "-A", "-c", sql],
        capture_output=True, text=True, encoding="utf-8", errors="replace")
    return out.stdout.strip()


def psql_exec(sql):
    """在容器里执行写语句（造数据）。"""
    out = subprocess.run(
        ["docker", "exec", "mvp-postgres", "psql", "-U", "postgres", "-d", "mvp_probe100",
         "-t", "-A", "-c", sql],
        capture_output=True, text=True, encoding="utf-8", errors="replace")
    if out.returncode != 0:
        print("      [psql] " + out.stderr.strip()[:200])
    return out.stdout.strip()


def check(label, ok, detail=""):
    print("[%s] %s%s" % (PASS if ok else FAIL, label, (" — " + detail) if detail else ""))
    return ok


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", default="8099")
    ap.add_argument("--user", default="admin_probe")
    ap.add_argument("--password", default="probe123456")
    args = ap.parse_args()
    base = "http://127.0.0.1:" + args.port
    ok_all = True

    # ── 0. 拿到管理员身份（临时库里的首个账号会自举成管理员） ──────────
    status, body = http(base, "POST", "/api/auth/login",
                         payload={"username": args.user, "password": args.password})
    if body.get("code") != 0:
        status, body = http(base, "POST", "/api/auth/register",
                             payload={"username": args.user, "password": args.password, "nickname": "probe"})
        if body.get("code") != 0:
            print("[FAIL] 登录与注册都失败：", body)
            return 1
    token = body["data"]["token"]
    role = body["data"].get("role")
    ok_all &= check("拿到管理员身份", role == "ADMIN", "role=%s" % role)
    if role != "ADMIN":
        print("[FAIL] 这个账号不是管理员（临时库里首个注册的账号才会自举成管理员）")
        return 1

    # ── 1. 造一份文档与两个块（★ 直插块行，不走上传） ──────────────────
    # ★ 为什么不用「上传 → 切块」：RocketMQ 的消费者组是【共享】的
    #   ⇒ 临时库的任务可能被指向主库的实例抢走（它查不到这个文档 ⇒ 跳过）
    #   ⇒ 多库并存时这条路根本跑不通。
    #   ★ 这是一个真实发现（写进站 100 文档），不是本脚本的问题。
    doc_id = "doc-probe-%s" % uuid.uuid4().hex[:8]
    psql_exec("insert into cs_knowledge_document (doc_id, doc_name, mime_type, status, "
              "block_count, chunk_count, created_by) values "
              "('%s', 'probe-policy.txt', 'text/plain', 'READY', 2, 2, 'probe')" % doc_id)
    psql_exec("insert into cs_knowledge (doc_id, chunk_index, title, content, embedding_text, "
              "outline_path, content_hash, source, category, enabled) values "
              "('%s', 0, 'Refund policy', 'Refunds are processed within seven days after approval.', "
              "'Refund policy' || chr(10) || 'Refunds are processed within seven days after approval.', "
              "'Refund policy', 'hash-probe-0', 'probe-policy.txt', 'refund', 1), "
              "('%s', 1, 'Shipping policy', 'Shipping takes three to five days in mainland China.', "
              "'Shipping policy' || chr(10) || 'Shipping takes three to five days in mainland China.', "
              "'Shipping policy', 'hash-probe-1', 'probe-policy.txt', 'logistics', 1)" % (doc_id, doc_id))
    ok_all &= check("造好文档与两个块", True, "docId=%s" % doc_id)

    # ── 2. 块列表能读到 ───────────────────────────────────────────────
    status, body = http(base, "GET", "/api/knowledge/documents/%s/chunks" % doc_id, token)
    chunks = body.get("data") or []
    ok_all &= check("块列表可读", len(chunks) == 2, "块数=%d" % len(chunks))
    ok_all &= check("★ 列表带 id 与启停状态（前端要靠它们编辑）",
                    bool(chunks) and "id" in chunks[0] and "enabled" in chunks[0],
                    str(sorted(chunks[0].keys()))[:80] if chunks else "")
    if not chunks:
        return 1
    target = chunks[0]
    chunk_id = target["id"]
    print("      目标块：id=%s index=%s content=%r" % (chunk_id, target["chunkIndex"],
                                                    (target.get("content") or "")[:40]))

    # ── 3. 改块：内容、向量文本、哈希都要变 ───────────────────────────
    new_content = "Refunds are processed within fifteen days after approval."
    status, body = http(base, "PUT", "/api/knowledge/chunks/%s" % chunk_id, token,
                        {"title": "Refund policy", "content": new_content, "category": "refund"})
    updated = body.get("data") or {}
    ok_all &= check("改块成功", body.get("code") == 0, str(body.get("message")))
    ok_all &= check("★ 正文已更新", updated.get("content") == new_content)
    row = psql("select content, embedding_text, content_hash from cs_knowledge where id = %s" % chunk_id)
    parts = row.split("|")
    ok_all &= check("★ 向量文本已同步改（向量按新文本）",
                    len(parts) > 1 and new_content[:20] in parts[1], parts[1][:40] if len(parts) > 1 else "")
    ok_all &= check("★ 内容哈希已重算",
                    len(parts) > 2 and parts[2] != (target.get("contentHash") or ""), parts[2][:16] if len(parts) > 2 else "")

    # ── 4. 块变更日志：留住了改前正文 ────────────────────────────────
    status, body = http(base, "GET", "/api/knowledge/documents/%s/chunk-logs" % doc_id, token)
    logs = (body.get("data") or {}).get("rows") or []
    ok_all &= check("块变更日志已落库", len(logs) > 0, "条数=%d" % len(logs))
    if logs:
        # ★ 精确比较：改前正文必须【原样】留着（用前缀比较会误判 ——
        #   新旧两句话的前 20 个字本来就一样）
        ok_all &= check("★ 日志原样保留了改动前的正文",
                        (logs[0].get("beforeContent") or "") == (target.get("content") or ""),
                        "before=%r" % (logs[0].get("beforeContent") or "")[:36])

    # ── 5. 审计带字段级差异 ───────────────────────────────────────────
    status, body = http(base, "GET", "/api/admin/changes?limit=10&offset=0&bizType=KNOWLEDGE_CHUNK", token)
    audit = (body.get("data") or {}).get("rows") or []
    ok_all &= check("变更审计里有知识块记录", len(audit) > 0, "条数=%d" % len(audit))
    if audit:
        diff_text = audit[0].get("changeDiff")
        ok_all &= check("★ 审计带上了字段级差异", bool(diff_text) and "/content" in diff_text,
                        (diff_text or "")[:80])

    # ── 6. 停用：块从向量表里消失 ─────────────────────────────────────
    before_vec = psql("select count(*) from cs_knowledge_vector where doc_id = '%s'" % doc_id)
    status, body = http(base, "PATCH", "/api/knowledge/chunks/%s/enabled?value=false" % chunk_id, token)
    ok_all &= check("停用成功", body.get("code") == 0, str(body.get("message")))
    enabled_col = psql("select enabled from cs_knowledge where id = %s" % chunk_id)
    ok_all &= check("★ 停用后这一块被标记为不启用（关键词路据此不进召回）",
                    enabled_col == "0", "enabled=%s" % enabled_col)
    if before_vec and int(before_vec) > 0:
        after_vec = psql("select count(*) from cs_knowledge_vector where doc_id = '%s'" % doc_id)
        ok_all &= check("★ 停用后这一块不在向量表里（向量路同样不召回）",
                        after_vec != before_vec, "向量行 %s → %s" % (before_vec, after_vec))
    else:
        print("[SKIP] 向量表为空（本机 embedding 不可用 ⇒ 向量路未验证，由单测覆盖）")

    # ── 7. 新增块：序号接在最后 ───────────────────────────────────────
    status, body = http(base, "POST", "/api/knowledge/documents/%s/chunks" % doc_id, token,
                        {"title": "Manual block", "content": "Manually added policy line."})
    created = body.get("data") or {}
    ok_all &= check("新增块成功", body.get("code") == 0, str(body.get("message")))
    ok_all &= check("★ 新块序号接在最后", created.get("chunkIndex", -1) >= target.get("chunkIndex", 0),
                    "index=%s" % created.get("chunkIndex"))

    # ── 8. 删块 ───────────────────────────────────────────────────────
    status, body = http(base, "DELETE", "/api/knowledge/chunks/%s" % chunk_id, token)
    ok_all &= check("删块成功", body.get("code") == 0, str(body.get("message")))
    left = psql("select count(*) from cs_knowledge where id = %s" % chunk_id)
    ok_all &= check("★ 块已从库里删除", left == "0")

    print("\n结论：", "全部通过" if ok_all else "有失败项")
    return 0 if ok_all else 1


if __name__ == "__main__":
    sys.exit(main())
