#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 31：量「向量文本加不加文档标题」对相似度的影响。

为什么要量这个
--------------
站 31 的 Arm B（同一条政策、同样一句话，只是一个版本带标题前缀、一个不带）
在向量路上掉了 5 条（92→87），其中一条（q70「换了三次还能换吗」）
**所有候选都被绝对阈值 0.65 滤掉了 ⇒ 直接返回空**。
这不是「排序变差」，是「相似度整体下沉」。

★ 本脚本直接调本机 Ollama 的 bge-m3，算同一句话
  「原文」与「标题 + 原文」两种向量文本对同一个问句的余弦相似度，
  看看差异到底有多大、方向是哪一边。

用法：
    python scripts/probe_title_prefix.py
"""

from __future__ import annotations

import json
import math
import pathlib
import urllib.request

OLLAMA = "http://127.0.0.1:11434"
MODEL = "bge-m3:latest"

CASES = [
    {
        "query": "换了三次还能换吗",
        "title": "换货次数上限",
        "body": "同一订单最多换货 2 次，超出次数不再受理换货申请，可改为退货退款。",
    },
    {
        "query": "退款审核通过后钱多久能到账",
        "title": "退款到账时间",
        "body": "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。银行卡到账时间可能再延迟 1-2 个工作日。",
    },
    {
        "query": "降价了能退差价吗",
        "title": "价保规则",
        "body": "价保在商品签收后 15 天内有效，且需降价幅度超过 10% 才补差。参与限时秒杀、预售清仓的商品不参与价保。",
    },
]


def embed(text: str) -> list[float]:
    body = json.dumps({"model": MODEL, "input": text}).encode("utf-8")
    request = urllib.request.Request(OLLAMA + "/api/embed", data=body,
                                     headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=60) as resp:
        return json.loads(resp.read().decode("utf-8"))["embeddings"][0]


def cosine(a: list[float], b: list[float]) -> float:
    dot = sum(x * y for x, y in zip(a, b))
    na = math.sqrt(sum(x * x for x in a))
    nb = math.sqrt(sum(y * y for y in b))
    return dot / (na * nb)


def main() -> None:
    print("模型：%s｜绝对阈值 0.65（生产配置）\n" % MODEL)
    print("%-22s %-10s %-10s %-8s" % ("问句", "仅正文", "标题+正文", "差值"))
    for case in CASES:
        q = embed(case["query"])
        plain = cosine(q, embed(case["body"]))
        titled = cosine(q, embed(case["title"] + "\n\n" + case["body"]))
        print("%-22s %-10.4f %-10.4f %+8.4f%s" % (
            case["query"][:20], plain, titled, titled - plain,
            "   ← 加标题后跌破 0.65" if plain >= 0.65 > titled else ""))


if __name__ == "__main__":
    main()
