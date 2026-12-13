#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 34：<b>端到端（答复口径）评估</b> —— 真跑 Agent 链路，判【答得对不对】。

★ 为什么要有它（站 21~33 的盲区）
--------------------------------
黄金集一直只量「检索口径」：expected 指向政策 id，量的是
**检索有没有找到那条政策**。
但用户看到的是**模型读完检索结果后写出来的答复**——
「检索对 ≠ 答得对」：模型可能拿到了正确政策却答错，也可能压根没调检索工具，
还可能把另一条政策的数字串进来。

⇒ 本站对同一条 query 跑**真实链路**（HTTP → 真实 Agent → 真实工具 → 真实模型），
再判答复，分四象限：

    ① 引用对 + 事实对 = ✔ 真对（检索给了依据，模型也答到了点）
    ② 引用对 + 事实错 = ✘ 有依据但答错（模型/提示词的问题，不是检索的问题）
    ③ 引用错 + 事实对 = △ 事实对但没引用（可能是凭常识蒙对的 —— 要警惕）
    ④ 引用错 + 事实错 = ✘✘ 彻底失败

★ 判据从哪来
------------
`mustInclude` / `mustMatchAny` 写在黄金集里，由 `scripts/annotate_golden_set.py`
生成并【自校验】（每条短语必须真的出现在对应政策原文首段里 ⇒ 判据与语料同源）。

★ 两个口径都要
--------------
- **有答案用例**：答复包含 mustInclude 全部 + （若给了 mustMatchAny）至少一个 ⇒ 答对
- **无答案用例**：答复里出现「未检索到 / 建议联系人工」这类拒答信号 ⇒ 正确拒答

★ 副作用与清理
--------------
跑一次会写库（会话 / 消息 / 审计 / 长期记忆）。本脚本：
① 用独立探针账号（`e2e_probe_*`）⇒ 不碰用户自己的账号；
② 会话号统一前缀 `e2e-eval-` ⇒ 清理时按前缀删；
③ 默认跑完自动清理（`--keep` 可保留）。

用法
----
    python scripts/e2e_answer_eval.py --base-url http://127.0.0.1:8088
    python scripts/e2e_answer_eval.py --limit 10 --keep     # 先小规模试
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
import pathlib
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

HERE = pathlib.Path(__file__).resolve().parent
PROJECT = HERE.parent
GOLDEN = PROJECT / "src" / "test" / "resources" / "rag" / "golden-set.json"
DEFAULT_OUT = PROJECT / "docs" / "interview" / "station34-evals" / "e2e-report.json"

SESSION_PREFIX = "e2e-eval-"
PROBE_PREFIX = "e2e_probe_"

# 无答案用例的「正确拒答」信号
NO_ANSWER_MARKERS = [
    "未检索到", "未找到", "没有检索到", "没有找到", "没有相关", "无相关",
    "暂无", "不在", "无法查询", "无法提供", "建议联系人工", "联系人工", "人工客服",
]

# 答复里的「来源」标记：模型有三种写法（★ 实测 2026-12-13）
#   ① 来源：平台售后政策《退款到账时间》（退款/kb-refund-arrival.md）。   ← 来源不在括号里
#   ② （平台政策《退款账户变更》，来源：退款/kb-refund-account-change.md） ← 来源不在括号开头
#   ③ （来源：退款/kb-refund-partial.md）                              ← 来源在括号开头
# ⇒ 不能用「括号 + 来源」去切：只能【从「来源：」往后取一段窗口】。
SOURCE_WINDOW = re.compile(r"来源[：:]\s*([^。\n；;）)]{0,160})")

CORPUS_DIR = PROJECT / "src" / "main" / "resources" / "corpus" / "policies"


def load_policy_titles() -> dict[str, str]:
    """doc_id → 中文标题（模型常用标题引用，不一定给文件路径）。"""
    titles: dict[str, str] = {}
    if not CORPUS_DIR.is_dir():
        return titles
    for path in sorted(CORPUS_DIR.rglob("*.md")):
        first = path.read_text(encoding="utf-8").split("\n", 1)[0].strip()
        if first.startswith("#"):
            titles[path.stem] = first.lstrip("# ").strip()
    return titles


def detect_citations(answer: str, titles: dict[str, str]) -> list[str]:
    """答复里【引用了哪条政策】。

    ★ 为什么不能只认 ``kb-xxx``：
    【实测 2026-12-13】模型有两种引用写法 —— 给文件路径（``退款/kb-refund-arrival.md``）
    或只给中文标题（``平台售后政策「退款到账时间」``）。
    只认文件路径会把「模型引用了来源」误判成「没引用」
    ⇒ 那一版的「引用率 89.8%」是**判据偏窄造成的假象**，不是模型的锅。

    ★ 只在「来源」段里找：正文里的政策名（如「退款到账时间以支付渠道的处理速度为准」）
    是模型自己的行文，**不是引用**。
    """
    found: set[str] = set()
    for segment in SOURCE_WINDOW.findall(answer or ""):
        for doc_id in re.findall(r"kb-[a-z0-9-]+", segment):
            found.add(doc_id)
        # 标题匹配：长的先匹配，避免「价保规则」被「价保规则细则」这类包含关系误配
        for doc_id, title in sorted(titles.items(), key=lambda kv: -len(kv[1] or "")):
            if title and title in segment:
                found.add(doc_id)
    return sorted(found)


def normalize(text: str) -> str:
    """归一化：去掉所有空白 —— 语料里的空格不该影响判定。"""
    return re.sub(r"\s+", "", text or "")


def http_json(base_url: str, path: str, body: dict, token: str | None = None,
              timeout: int = 180) -> dict:
    payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(base_url + path, data=payload, headers=headers)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def register(base_url: str) -> tuple[str, str, str]:
    """注册一个探针账号 ⇒ (username, password, token)。"""
    username = PROBE_PREFIX + uuid.uuid4().hex[:10]
    password = "pw-" + uuid.uuid4().hex[:12]
    reply = http_json(base_url, "/api/auth/register",
                      {"username": username, "password": password, "nickname": "e2e probe"})
    if reply.get("code") != 0:
        raise RuntimeError("注册探针账号失败：" + json.dumps(reply, ensure_ascii=False))
    return username, password, reply["data"]["token"]


def ask(base_url: str, token: str, session_id: str, question: str) -> str:
    reply = http_json(base_url, "/api/chat",
                      {"sessionId": session_id, "message": question}, token)
    if reply.get("code") != 0:
        raise RuntimeError("对话失败：" + json.dumps(reply, ensure_ascii=False))
    return (reply.get("data") or {}).get("reply") or ""


def judge(case: dict, answer: str, titles: dict[str, str]) -> dict:
    """判一条用例 ⇒ {verdict, cited, missing, refused}"""
    cited = detect_citations(answer, titles)
    norm = normalize(answer)
    expected = case.get("expected") or []

    if not expected:
        refused = any(normalize(marker) in norm for marker in NO_ANSWER_MARKERS)
        return {"verdict": "正确拒答" if refused else "不该答却答了",
                "cited": cited, "missing": [], "refused": refused}

    must_include = case.get("mustInclude") or []
    must_match_any = case.get("mustMatchAny") or []
    missing = [p for p in must_include if normalize(p) not in norm]
    any_ok = (not must_match_any) or any(normalize(p) in norm for p in must_match_any)
    fact_ok = not missing and any_ok
    cite_ok = expected[0] in cited
    if fact_ok and cite_ok:
        verdict = "✔ 真对"
    elif fact_ok:
        verdict = "△ 事实对但没引用"
    elif cite_ok:
        verdict = "✘ 有依据但答错"
    else:
        verdict = "✘✘ 彻底失败"
    return {"verdict": verdict, "cited": cited, "missing": missing, "refused": False}


def run_case(base_url: str, case: dict, token: str, titles: dict[str, str]) -> dict:
    started = time.time()
    session_id = SESSION_PREFIX + case["id"]
    try:
        answer = ask(base_url, token, session_id, case["query"])
        error = ""
    except Exception as exc:                       # noqa: BLE001 - 单条失败不该中断整轮
        answer = ""
        error = "%s: %s" % (type(exc).__name__, exc)
    result = judge(case, answer, titles)
    result.update({
        "id": case["id"], "query": case["query"],
        "expected": case.get("expected") or [],
        "holdout": bool(case.get("holdout")),
        "answer": answer, "error": error,
        "seconds": round(time.time() - started, 1),
    })
    return result


def cleanup() -> None:
    """按会话号前缀与探针账号清干净（不留污染数据）。"""
    sql = (
        "delete from cs_message where session_id like '%s%%';" % SESSION_PREFIX +
        " delete from cs_audit_log where session_id like '%s%%';" % SESSION_PREFIX +
        " delete from cs_session where session_id like '%s%%';" % SESSION_PREFIX +
        " delete from cs_long_term_memory where user_id in "
        " (select user_id from cs_user where username like '%s%%');" % PROBE_PREFIX +
        " delete from cs_long_term_memory_cursor where user_id in "
        " (select user_id from cs_user where username like '%s%%');" % PROBE_PREFIX +
        " delete from cs_user where username like '%s%%';" % PROBE_PREFIX
    )
    subprocess.run(
        ["docker", "exec", "-i", "mvp-postgres", "psql", "-U", "postgres",
         "-d", "customer_service", "-v", "ON_ERROR_STOP=1", "-c", sql],
        check=False, capture_output=True, text=True)


def summarize(results: list[dict]) -> dict:
    answerable = [r for r in results if r["expected"]]
    no_answer = [r for r in results if not r["expected"]]
    buckets = {"✔ 真对": 0, "△ 事实对但没引用": 0, "✘ 有依据但答错": 0, "✘✘ 彻底失败": 0}
    for item in answerable:
        buckets[item["verdict"]] = buckets.get(item["verdict"], 0) + 1
    fact_right = buckets["✔ 真对"] + buckets["△ 事实对但没引用"]
    holdout = [r for r in answerable if r["holdout"]]
    tuning = [r for r in answerable if not r["holdout"]]

    def fact_ok(items: list[dict]) -> str:
        if not items:
            return "-"
        ok = sum(1 for r in items if r["verdict"] in ("✔ 真对", "△ 事实对但没引用"))
        return "%d/%d" % (ok, len(items))

    return {
        "answerable": len(answerable),
        "no_answer": len(no_answer),
        "fact_right": fact_right,
        "fact_right_rate": round(100.0 * fact_right / len(answerable), 1) if answerable else 0.0,
        "cited_right": buckets["✔ 真对"] + buckets["✘ 有依据但答错"],
        "buckets": buckets,
        "refused_ok": sum(1 for r in no_answer if r["refused"]),
        "refused_rate": round(100.0 * sum(1 for r in no_answer if r["refused"]) / len(no_answer), 1)
        if no_answer else 0.0,
        "holdout_fact": fact_ok(holdout),
        "tuning_fact": fact_ok(tuning),
        "errors": sum(1 for r in results if r["error"]),
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default="http://127.0.0.1:8088")
    parser.add_argument("--workers", type=int, default=3)
    parser.add_argument("--limit", type=int, default=0, help="只跑前 N 条（0 = 全部）")
    parser.add_argument("--out", default=str(DEFAULT_OUT))
    parser.add_argument("--keep", action="store_true", help="保留跑出来的会话与探针账号")
    parser.add_argument("--rejudge", help="用存档的答复重新判定（改了判据时不必重跑模型）")
    args = parser.parse_args()

    titles = load_policy_titles()
    golden = {c["id"]: c for c in json.loads(GOLDEN.read_text(encoding="utf-8"))["cases"]}

    # ★ --rejudge：判据改了（比如引用检测口径）时，【不必重跑模型】—— 直接拿存档的答复重判。
    #   这一条很重要：端到端一轮要 5~6 分钟、108 次模型调用；
    #   判据的迭代不该每次都烧一遍。
    if args.rejudge:
        old = json.loads(pathlib.Path(args.rejudge).read_text(encoding="utf-8"))
        for item in old["results"]:
            case = golden.get(item["id"])
            if case is None:
                continue
            item.update(judge(case, item.get("answer", ""), titles))
        old["summary"] = summarize(old["results"])
        out = pathlib.Path(args.out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(old, ensure_ascii=False, indent=2) + "\n",
                       encoding="utf-8", newline="\n")
        print_summary(old["summary"], out)
        return 0

    cases = [golden[c["id"]] for c in json.loads(GOLDEN.read_text(encoding="utf-8"))["cases"]]
    if args.limit:
        cases = cases[:args.limit]

    base_url = args.base_url.rstrip("/")
    accounts = [register(base_url) for _ in range(max(1, args.workers))]
    print("★ 已注册 %d 个探针账号，开始跑 %d 条用例（base-url=%s）"
          % (len(accounts), len(cases), base_url), flush=True)

    results: list[dict] = []
    started = time.time()
    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=len(accounts)) as pool:
            futures = []
            for index, case in enumerate(cases):
                token = accounts[index % len(accounts)][2]
                futures.append(pool.submit(run_case, base_url, case, token, titles))
            for done, future in enumerate(concurrent.futures.as_completed(futures), 1):
                item = future.result()
                results.append(item)
                print("  [%3d/%3d] %-5s %-28s %s (%.1fs)"
                      % (done, len(cases), item["id"], item["query"][:28],
                         item["verdict"], item["seconds"]), flush=True)
    finally:
        if not args.keep:
            cleanup()
            print("★ 已清理跑出来的会话 / 消息 / 审计 / 探针账号", flush=True)

    results.sort(key=lambda r: r["id"])
    summary = summarize(results)
    out = pathlib.Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps({"summary": summary, "results": results},
                               ensure_ascii=False, indent=2) + "\n",
                   encoding="utf-8", newline="\n")
    print_summary(summary, out)
    return 0


def print_summary(summary: dict, out: pathlib.Path) -> None:
    print("\n★ 端到端（答复口径）汇总")
    print("  有答案用例 %d 条：答复含正确事实 %d 条（%.1f%%）"
          % (summary["answerable"], summary["fact_right"], summary["fact_right_rate"]))
    for key, value in summary["buckets"].items():
        print("    %-18s %d" % (key, value))
    print("  无答案用例 %d 条：正确拒答 %d 条（%.1f%%）"
          % (summary["no_answer"], summary["refused_ok"], summary["refused_rate"]))
    print("  拆分：调过集 %s ｜ holdout %s"
          % (summary["tuning_fact"], summary["holdout_fact"]))
    print("  报告：%s" % out)


if __name__ == "__main__":
    sys.exit(main())
