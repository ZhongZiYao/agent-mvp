#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 37：公式 / 表格 / 图片的【解析质量】实测。

造四份素材，走管理端上传（真实链路），把切出来的块原样打出来：

    ① asset-text.png        带文字的图片（图片 → MinerU OCR）
    ② asset-table-formula.pdf  真表格 + 真公式（MinerU 版面解析）
    ③ asset-table.md        Markdown 表格（走 markdown 切块层）
    ④ asset-table.html      HTML 表格（走 html 切块层）

跑法：
    python scripts/verify_parse_quality.py
前提：8096 实例在跑（.env 已配自建 MinerU + tier=flash）。
"""
import json
import os
import subprocess
import sys
import time
import urllib.request

BASE = "http://127.0.0.1:8096"
ASSET_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "target", "assets")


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
    with urllib.request.urlopen(r, timeout=600) as resp:
        return json.loads(resp.read().decode("utf-8"))


def q(sql):
    r = subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres",
                        "-d", "customer_service", "-tAc", sql],
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    return (r.stdout or "").strip()


def build_assets():
    """造四份素材（返回 [(名字, 文件名, MIME, 字节)]）。"""
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from reportlab.lib.pagesizes import A4
    from reportlab.pdfgen import canvas

    os.makedirs(ASSET_DIR, exist_ok=True)

    # ① 带文字的图片
    fig = plt.figure(figsize=(7, 2.2), dpi=150)
    fig.text(0.03, 0.60, "Refund arrives within 3 business days.", fontsize=17)
    fig.text(0.03, 0.28, "Shipping fee compensation cap is 8.8 yuan.", fontsize=17)
    png = os.path.join(ASSET_DIR, "asset-text.png")
    fig.savefig(png, bbox_inches="tight", facecolor="white")
    plt.close(fig)

    # ② 公式图（mathtext ⇒ 真正的数学排版）
    fig = plt.figure(figsize=(5, 1.5), dpi=220)
    fig.text(0.02, 0.55, r"$E = mc^2$", fontsize=26)
    fig.text(0.02, 0.12, r"$\frac{\partial \mathcal{L}}{\partial w_i} = \sum_j \delta_{ij} r_j$", fontsize=20)
    fml = os.path.join(ASSET_DIR, "asset-formula.png")
    fig.savefig(fml, bbox_inches="tight", facecolor="white")
    plt.close(fig)

    # ③ PDF：标题 + 网格表格 + 公式图
    pdf_path = os.path.join(ASSET_DIR, "asset-table-formula.pdf")
    c = canvas.Canvas(pdf_path, pagesize=A4)
    c.setFont("Helvetica-Bold", 16)
    c.drawString(60, 790, "Refund Settlement Rules")
    c.setFont("Helvetica", 10)
    c.drawString(60, 770, "The table below lists per-channel settlement windows.")
    rows = [["Channel", "Days", "Cap"], ["Alipay", "3", "-"], ["Bank card", "5", "-"],
            ["Wallet", "1", "1000"]]
    x0, y0, colw, rowh = 60, 700, 110, 24
    c.setFont("Helvetica-Bold", 11)
    for j, cell in enumerate(rows[0]):
        c.rect(x0 + j * colw, y0, colw, rowh)
        c.drawString(x0 + j * colw + 6, y0 + 8, cell)
    c.setFont("Helvetica", 11)
    for i, row in enumerate(rows[1:]):
        yy = y0 - (i + 1) * rowh
        for j, cell in enumerate(row):
            c.rect(x0 + j * colw, yy, colw, rowh)
            c.drawString(x0 + j * colw + 6, yy + 8, cell)
    c.drawImage(fml, 60, 520, width=340, height=100, mask="auto")
    c.setFont("Helvetica", 11)
    c.drawString(60, 495, "The formula above applies to every channel in the table.")
    c.showPage()
    c.save()

    # ④ Markdown：表格 + 公式 + 代码块
    md = """# Coupon Rules

Coupons are valid for 30 days from the date of claiming.

| Coupon type | Count | Stackable |
|---|---|---|
| Platform coupon | 1 | Yes |
| Shop coupon | 1 | Yes |

The stacking rule is:

$$\\text{max} = \\min(2, \\text{platform} + \\text{shop})$$

Example code:

```java
int max = Math.min(2, platform + shop);
```

# Settlement Windows

Per-channel settlement windows are listed below.

| Channel | Days | Cap |
|---|---|---|
| Alipay | 3 | - |
| Bank card | 5 | - |
| Wallet | 1 | 1000 |

The delay is computed as:

$$\\Delta t = \\max(0, \\text{days} - \\text{base})$$

Implementation:

```java
long delay = Math.max(0, days - base);
```

# Overdue Handling

Overdue refunds are escalated after the threshold.

| Threshold | Escalation | Ticket |
|---|---|---|
| 15 days | Automatic | Refund-timeout |
| 30 days | Manual | Refund-timeout |

The escalation policy is:

$$\\text{level} = \\left\\lfloor \\frac{t}{15} \\right\\rfloor$$

Example code:

```java
int level = (int) Math.floor(t / 15.0);
```
"""
    md_path = os.path.join(ASSET_DIR, "asset-table.md")
    with open(md_path, "w", encoding="utf-8") as fh:
        fh.write(md)

    # ⑤ HTML：表格
    html = """<html><body>
<h1>Refund Settlement Rules</h1>
<p>Per-channel settlement windows are listed below.</p>
<table border="1">
<tr><th>Channel</th><th>Days</th><th>Cap</th></tr>
<tr><td>Alipay</td><td>3</td><td>-</td></tr>
<tr><td>Bank card</td><td>5</td><td>-</td></tr>
<tr><td>Wallet</td><td>1</td><td>1000</td></tr>
</table>
</body></html>
"""
    html_path = os.path.join(ASSET_DIR, "asset-table.html")
    with open(html_path, "w", encoding="utf-8") as fh:
        fh.write(html)

    def read(p):
        with open(p, "rb") as fh:
            return fh.read()

    return [
        ("图片（带文字）", "asset-text.png", "image/png", read(png)),
        ("PDF（表格+公式）", "asset-table-formula.pdf", "application/pdf", read(pdf_path)),
        ("Markdown（表格+公式+代码块）", "asset-table.md", "text/markdown", read(md_path)),
        ("HTML（表格）", "asset-table.html", "text/html", read(html_path)),
    ]


def main():
    assets = build_assets()
    print("① 素材已生成：%s" % ", ".join(a[1] for a in assets))

    u = "quality_probe_%d" % int(time.time())
    p = "pw-probe-123456"
    reg = req("POST", "/api/auth/register", {"username": u, "password": p, "nickname": "quality probe"})
    uid = reg["data"]["userId"]
    subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres", "-d", "customer_service",
                    "-c", "update cs_user set role='ADMIN' where user_id='%s';" % uid],
                   capture_output=True, text=True, encoding="utf-8", errors="replace")
    tok = req("POST", "/api/auth/login", {"username": u, "password": p})["data"]["token"]

    for label, fname, mime, content in assets:
        print("\n" + "=" * 78)
        print("▶ %s（%s, %d 字节）" % (label, fname, len(content)))
        t0 = time.time()
        try:
            up = req("POST", "/api/knowledge/documents", token=tok,
                     files={"file": (fname, mime, content)})
        except urllib.error.HTTPError as e:
            body = e.read().decode("utf-8", "replace")
            print("   ✗ 上传被拒 HTTP %s：%s" % (e.code, body[:200]))
            continue
        doc = up["data"]["docId"]
        row = ""
        for _ in range(120):
            time.sleep(1)
            row = q("select status||' blocks='||block_count||' vec='||chunk_count||' err='||"
                    "coalesce(left(last_error,140),'-') from cs_knowledge_document where doc_id='%s';" % doc)
            if row.startswith("READY") or row.startswith("FAILED"):
                break
        if row.startswith("PENDING"):
            # ★ 同消费组被多个实例竞争消费 ⇒ 消息可能落在另一个实例上（本机 8088 也在消费）
            #   ⇒ 这里用【同步重切】在本进程把它处理掉，结果才拿得回来。
            print("   （异步 120s 仍未完成 —— 同消费组被别的实例抢走 ⇒ 改走同步重切）")
            try:
                rr = req("POST", "/api/knowledge/documents/%s/reindex?mode=sync" % doc, {}, tok)
                print("   同步重切：%s" % (rr.get("data") or {}).get("status"))
            except urllib.error.HTTPError as e:
                print("   同步重切失败：%s" % e.read().decode("utf-8", "replace")[:160])
            row = q("select status||' blocks='||block_count||' vec='||chunk_count||' err='||"
                    "coalesce(left(last_error,140),'-') from cs_knowledge_document where doc_id='%s';" % doc)
        print("   → %s（%.1fs）" % (row, time.time() - t0))
        # ★ dump 必须带标记：psql 把多行内容按行返回 ⇒ 直接 splitlines() 会把
        #   「一个含换行的块」伪装成多个块（本站踩过：以为表格被拆成一行一块，其实是 dump 骗人）
        blocks = q("select '@@B'||chunk_index||'@@'||coalesce(content,'') from cs_knowledge "
                   "where doc_id='%s' order by chunk_index;" % doc)
        if not blocks:
            print("   （没有切出块）")
        else:
            for part in blocks.split("@@B")[1:]:
                idx, _, body = part.partition("@@")
                print("   —— 块 %s ——" % idx)
                print("   " + (body or "(空)").replace("\n", "\n   ")[:900])
        req("DELETE", "/api/knowledge/documents/%s" % doc, token=tok)

    for sql in ("delete from cs_message where user_id='%s'" % uid,
                "delete from cs_audit_log where user_id='%s'" % uid,
                "delete from cs_session where user_id='%s'" % uid,
                "delete from cs_user where user_id='%s'" % uid):
        subprocess.run(["docker", "exec", "mvp-postgres", "psql", "-U", "postgres", "-d", "customer_service",
                        "-c", sql], capture_output=True, text=True, encoding="utf-8", errors="replace")
    print("\n② 探针文档与账号已清理（剩余 %s / 文档 %s）"
          % (q("select count(*) from cs_user where username like 'quality_probe_%';"),
             q("select count(*) from cs_knowledge_document;")))
    return 0


if __name__ == "__main__":
    sys.exit(main())
