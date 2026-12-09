#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""★ 站 31：把「手写种子语料」从 SQL 行变成【政策文档文件】。

为什么需要这一步
----------------
站 21~30 的语料是 51 条 **SQL INSERT 出来的行**（一条政策一行，正文是手写的一句话），
它们**从来没有走过站 30 的结构化切块管线** ⇒ 黄金集 108 条量到的是**检索侧**，
切块侧一次也没被量过。

站 31 把语料的「源头」改成一份**可读的文档树**：

    src/main/resources/corpus/policies/<分类>/<doc_id>.md

每一份文件 = 一条政策 = 一个文档：

    # 退款到账时间

    退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。……

- **doc_id** = 文件名（自描述，不另建清单）
- **分类** = 所在目录名（账号 / 换货 / 物流 / 退款 / 退货 / 发票 / 优惠券 / 价保）
- **标题** = 文件里的一级标题（与旧种子行的 title 一致）
- **正文首段** = 旧种子行的 content **逐字保留** ⇒ 黄金集 108 条问句的答案不变

文件里 `## ` 开头的小节是**补充内容**（站 31 用来触发真实的切块），
`scripts/SeedCorpus.java --profile base` 会把它们剥掉，模拟「只有那一句」的旧语料。

用法
----
    python scripts/gen_corpus.py                      # 写进 src/main/resources/corpus/policies
    python scripts/gen_corpus.py --out target/corpus  # 写到别处（做对照用）
    python scripts/gen_corpus.py --check              # 只校验，不写文件

★ 数据来源是 **V4/V5 迁移文件本身**（不是现库）⇒ 任何时候都能重跑出同一份语料。
"""

from __future__ import annotations

import argparse
import pathlib
import re
import sys

REPO = pathlib.Path(__file__).resolve().parent.parent
MIGRATIONS = [
    REPO / "postgres" / "migrations" / "V4__knowledge_corpus_expansion.sql",
    REPO / "postgres" / "migrations" / "V5__knowledge_corpus_expansion_v2.sql",
]
DEFAULT_OUT = REPO / "src" / "main" / "resources" / "corpus" / "policies"


def parse_corpus() -> list[tuple[str, str, str, str, str]]:
    """从迁移文件里抽出 (doc_id, title, content, source, category)。

    ★ 为什么自己解析而不是连库 SELECT：语料的**源头**必须是版本化的迁移文件，
    连库拿到的是「当前库里长什么样」—— 那已经被站 31 的重灌改过了，
    再从库里生成语料就成了「用结果解释结果」。

    ★★ 为什么是【后一个迁移覆盖前一个】而不是「先到先得」：
    V5 是 V4 的 v2 扩容，**它对同一条政策做了修正**（实测
    {@code kb-exchange-freight} 在 V4 里是「……承担。同一订单在 30 天内最多换货 2 次……」，
    在 V5 里才改回「……承担，平台不代付；质量问题换货的运费另按对应规则处理。」）。
    Flyway 的执行顺序是 V4 → V5，同一 doc_id 靠唯一键 upsert ⇒
    **库里最终留的是 V5 的版本**。生成器若取 V4 的，就与库里的真实语料对不上。
    """
    rows: dict[str, tuple[str, str, str, str, str]] = {}
    order: list[str] = []
    for path in MIGRATIONS:
        text = path.read_text(encoding="utf-8")
        for tup in find_tuples(text):
            doc_id = tup[0]
            if doc_id not in rows:
                order.append(doc_id)
            rows[doc_id] = tup          # ★ 后面的迁移覆盖前面的
    return [rows[doc_id] for doc_id in order]


def find_tuples(text: str) -> list[tuple[str, str, str, str, str]]:
    """扫出 SQL 里所有 ('kb-...', '...', '...', '...', '...') 五元组。

    手写而不是用正则硬抠：正文里有中文标点、括号、百分号，
    只有真正扫一遍引号才知道元组在哪结束。
    """
    out: list[tuple[str, str, str, str, str]] = []
    i = 0
    n = len(text)
    while True:
        start = text.find("('kb-", i)
        if start < 0:
            break
        i = start + 1
        values: list[str] = []
        pos = start + 1  # 指向开引号
        while len(values) < 5:
            if pos >= n:
                break
            if text[pos] != "'":
                # 跳过空白与逗号
                pos += 1
                continue
            chunk, pos = read_quoted(text, pos)
            values.append(chunk)
        # ★ 必须是【恰好五个值紧跟一个右括号】：迁移里还有
        #   DELETE ... WHERE doc_id IN ('kb-shipping-insurance', 'kb-exchange')
        # 这种两元组 —— 不校验右括号，它会顺嘴吃下一个 INSERT 的值。
        if len(values) == 5:
            probe = pos
            while probe < n and text[probe].isspace():
                probe += 1
            if probe < n and text[probe] == ')':
                out.append((values[0], values[1], values[2], values[3], values[4]))
                i = probe
    return out


def read_quoted(text: str, pos: int) -> tuple[str, int]:
    """读一个 SQL 单引号字符串（'' 是转义的单引号）。返回 (内容, 结束位置)。"""
    assert text[pos] == "'"
    pos += 1
    buf: list[str] = []
    n = len(text)
    while pos < n:
        c = text[pos]
        if c == "'":
            if pos + 1 < n and text[pos + 1] == "'":
                buf.append("'")
                pos += 2
                continue
            return "".join(buf), pos + 1
        buf.append(c)
        pos += 1
    return "".join(buf), pos


def render(doc_id: str, title: str, content: str, source: str, category: str) -> str:
    """一份政策文档的正文。

    ★ 换行用 \\n（LF）：仓库里 .md 一律 LF（yml/pom 才用 CRLF）。
    """
    body = content.strip()
    return f"# {title}\n\n{body}\n"


def main() -> int:
    parser = argparse.ArgumentParser(description="生成站 31 的政策语料文档树")
    parser.add_argument("--out", default=str(DEFAULT_OUT), help="输出目录（默认 src/main/resources/corpus/policies）")
    parser.add_argument("--check", action="store_true", help="只校验已有文件是否与迁移一致，不写文件")
    args = parser.parse_args()

    rows = parse_corpus()
    if not rows:
        print("✗ 没从迁移文件里解析出任何政策行", file=sys.stderr)
        return 1

    out_root = pathlib.Path(args.out)
    categories: dict[str, int] = {}
    mismatches: list[str] = []
    written = 0

    for doc_id, title, content, source, category in rows:
        categories[category] = categories.get(category, 0) + 1
        target = out_root / category / f"{doc_id}.md"
        expected = render(doc_id, title, content, source, category)
        if args.check:
            if not target.exists():
                mismatches.append(f"{target} 不存在")
            elif target.read_text(encoding="utf-8") != expected:
                # 允许补充小节：只要求首段逐字一致
                actual = target.read_text(encoding="utf-8")
                if not actual.startswith(expected.split("\n\n")[0] + "\n\n" + body_of(expected)):
                    mismatches.append(f"{target} 的标题/首段与迁移不一致")
            continue
        target.parent.mkdir(parents=True, exist_ok=True)
        # ★★ 已存在的文件【只比对首段】：首段一致就<b>原样保留</b>（后面可能有站 31 补写的
        #   `## ` 补充小节，覆写会把实验语料清空）；首段不一致才重写（说明它被改坏了）。
        head = expected.split("\n\n", 1)[0] + "\n\n" + body_of(expected)
        if target.exists():
            existing = target.read_text(encoding="utf-8")
            if existing.startswith(head):
                continue
        target.write_text(expected, encoding="utf-8", newline="\n")
        written += 1

    if args.check:
        if mismatches:
            for m in mismatches:
                print("✗ " + m, file=sys.stderr)
            return 1
        print(f"✓ {len(rows)} 份政策文档与迁移一致（{len(categories)} 个分类）")
        return 0

    print(f"✓ 共 {len(rows)} 条政策，写入 {written} 份 → {out_root}")
    for cat in sorted(categories):
        print(f"   {cat}: {categories[cat]}")
    return 0


def body_of(expected: str) -> str:
    return expected.split("\n\n", 1)[1].rstrip("\n")


if __name__ == "__main__":
    raise SystemExit(main())
