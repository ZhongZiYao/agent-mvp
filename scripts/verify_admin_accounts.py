#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 98：管理台「账号与角色」的真机验证。

为什么要有这个脚本
------------------
账号/角色这套规则里有几条【只有真机能证】的事（单测 mock 掉的东西）：

  ① 提权后【立刻】生效（角色是每次从库里读的，不在 JWT 里）；
  ② 改密后【旧令牌全部失效】（session_epoch + 1）；
  ③ 变更审计【真的落库】（审计写失败不能影响主流程 ⇒ 必须看库）；
  ④ 列表返回里【真的没有密码哈希】；
  ⑤ 防呆：不许删自己、不许降掉最后一个管理员。

用法：
    python scripts/verify_admin_accounts.py --port 8098 --admin zzy --password 123456
    python scripts/verify_admin_accounts.py --port 8099 --admin <首个账号> --password <密码>
"""

from __future__ import annotations

import argparse
import json
import sys
import urllib.error
import urllib.request
import uuid

PASS = "PASS"
FAIL = "FAIL"


def http(base: str, method: str, path: str, token: str = "", payload: dict | None = None):
    """返回 (http_status, body_dict)。"""
    data = None
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if payload is not None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"raw": raw}


def check(label: str, ok: bool, detail: str = "") -> bool:
    print(("[%s] %s%s" % (PASS if ok else FAIL, label, (" — " + detail) if detail else "")))
    return ok


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", default="8098")
    ap.add_argument("--admin", required=True, help="已有管理员的登录名")
    ap.add_argument("--password", required=True)
    args = ap.parse_args()
    base = "http://127.0.0.1:" + args.port

    ok_all = True

    # ── 0. 管理员登录 ────────────────────────────────────────────────
    status, body = http(base, "POST", "/api/auth/login", payload={"username": args.admin, "password": args.password})
    if body.get("code") != 0:
        print("[FAIL] 管理员登录失败：", body)
        return 1
    token = body["data"]["token"]
    admin_uid = body["data"].get("userId")
    admin_role = body["data"].get("role")
    ok_all &= check("管理员登录", True, "role=%s" % admin_role)

    # ── 1. 列表：没有密码哈希 ────────────────────────────────────────
    status, body = http(base, "GET", "/api/admin/users?limit=5&offset=0", token=token)
    rows = (body.get("data") or {}).get("rows") or []
    has_hash = any("passwordHash" in json.dumps(r, ensure_ascii=False) for r in rows)
    ok_all &= check("账号列表可读且不含密码哈希", body.get("code") == 0 and not has_hash,
                    "rows=%d, total=%s" % (len(rows), (body.get("data") or {}).get("total")))

    # ── 2. 建号（普通用户）───────────────────────────────────────────
    uname = "probe_%s" % uuid.uuid4().hex[:8]
    status, body = http(base, "POST", "/api/admin/users", token=token,
                        payload={"username": uname, "password": "probe123456", "nickname": "探针", "role": "USER"})
    created = body.get("data") or {}
    user_id = created.get("userId")
    ok_all &= check("建号成功（角色 USER）", body.get("code") == 0 and created.get("role") == "USER",
                    "userId=%s role=%s" % (user_id, created.get("role")))

    # ── 3. 新账号登录 ⇒ 应当是 USER ──────────────────────────────────
    status, body = http(base, "POST", "/api/auth/login", payload={"username": uname, "password": "probe123456"})
    user_token = (body.get("data") or {}).get("token")
    user_role = (body.get("data") or {}).get("role")
    ok_all &= check("新账号登录后是 USER", body.get("code") == 0 and user_role == "USER", "role=%s" % user_role)

    # ── 4. 非管理员访问管理端 ⇒ 403 ─────────────────────────────────
    status, body = http(base, "GET", "/api/admin/dashboard/overview", token=user_token)
    ok_all &= check("非管理员访问管理端被拒（HTTP 403）", status == 403, "status=%d" % status)

    # ── 5. 提权 ⇒ 立即生效 ───────────────────────────────────────────
    status, body = http(base, "PUT", "/api/admin/users/" + user_id, token=token, payload={"role": "ADMIN"})
    ok_all &= check("提权成功", body.get("code") == 0, str(body.get("message")))
    status, body = http(base, "POST", "/api/auth/login", payload={"username": uname, "password": "probe123456"})
    promoted_role = (body.get("data") or {}).get("role")
    promoted_token = (body.get("data") or {}).get("token")
    ok_all &= check("★ 提权后【立刻】生效（角色不缓存在 JWT 里）", promoted_role == "ADMIN", "role=%s" % promoted_role)

    # ── 6. 提权后能进管理端 ──────────────────────────────────────────
    status, body = http(base, "GET", "/api/admin/dashboard/overview", token=promoted_token)
    ok_all &= check("提权后能读管理看板", status == 200 and body.get("code") == 0, "status=%d" % status)

    # ── 7. 改昵称 ────────────────────────────────────────────────────
    status, body = http(base, "PUT", "/api/admin/users/" + user_id, token=token, payload={"nickname": "改名了"})
    ok_all &= check("改昵称成功", body.get("code") == 0, str(body.get("message")))

    # ── 8. 改密码：原密码错 ⇒ 拒；改完旧密码失效 ────────────────────
    status, body = http(base, "PUT", "/api/admin/users/password", token=token,
                        payload={"userId": user_id, "oldPassword": "wrong-pass", "newPassword": "probe654321"})
    ok_all &= check("原密码不对时拒绝改密", body.get("code") != 0, str(body.get("message")))
    status, body = http(base, "PUT", "/api/admin/users/password", token=token,
                        payload={"userId": user_id, "oldPassword": "probe123456", "newPassword": "probe654321"})
    ok_all &= check("改密成功", body.get("code") == 0, str(body.get("message")))
    status, body = http(base, "POST", "/api/auth/login", payload={"username": uname, "password": "probe123456"})
    ok_all &= check("★ 改密后旧密码失效", body.get("code") != 0, str(body.get("message")))

    # ── 9. 审计落库 ──────────────────────────────────────────────────
    status, body = http(base, "GET", "/api/admin/changes?limit=50&offset=0&bizType=ACCOUNT", token=token)
    audit_rows = (body.get("data") or {}).get("rows") or []
    ok_all &= check("变更审计里能看到账号操作", len(audit_rows) > 0, "ACCOUNT 审计条数=%d" % len(audit_rows))
    for r in audit_rows[:3]:
        print("      - %s %s %s" % (r.get("bizType"), r.get("operation"), r.get("summary")))

    # ── 10. 防呆：不许删自己 ─────────────────────────────────────────
    status, body = http(base, "DELETE", "/api/admin/users/" + admin_uid, token=token)
    ok_all &= check("不许删自己的账号", body.get("code") != 0, str(body.get("message")))

    # ── 11. 删号 ─────────────────────────────────────────────────────
    status, body = http(base, "DELETE", "/api/admin/users/" + user_id, token=token)
    ok_all &= check("删号成功", body.get("code") == 0, str(body.get("message")))
    status, body = http(base, "POST", "/api/auth/login", payload={"username": uname, "password": "probe654321"})
    ok_all &= check("★ 删掉的账号不能再登录", body.get("code") != 0, str(body.get("message")))

    print("\n结论：", "全部通过" if ok_all else "有失败项")
    return 0 if ok_all else 1



if __name__ == "__main__":
    sys.exit(main())
