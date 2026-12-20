#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 69：<b>本地只读 MCP server</b>（知识政策查询）—— 零依赖（只用标准库）。

为什么要有它：差距表 A1「MCP 工具接入」——工具面从【写死的 26 个】
变成【可扩展】：这个 server 用 MCP 协议对外提供政策查询，
接上它以后，新增一个外部工具**不用改本项目的 Java 代码**。

协议：MCP over stdio = 换行分隔的 JSON-RPC 2.0（每行一个 JSON 对象）。
实现的方法：initialize / notifications/initialized / tools/list / tools/call。

⚠️ 只读：没有任何写操作，也不会执行用户给的任何指令（工具只做关键词检索）。
"""

from __future__ import annotations

import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
CORPUS_PATH = os.path.join(HERE, "mcp_policy_corpus.json")

PROTOCOL_VERSION = "2024-11-05"

TOOLS = [
    {
        "name": "lookup_policy",
        "description": (
            "按关键词查平台政策原文（只读）。"
            "当用户问「退款到账要多久 / 退货时限 / 运费险 / 换货条件」时调用；"
            "返回的是政策原文摘录，不要自己编时效。"
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "keyword": {"type": "string", "description": "关键词，如「退款到账」「退货时限」"}
            },
            "required": ["keyword"],
        },
    }
]


def send(payload: dict) -> None:
    sys.stdout.write(json.dumps(payload, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def load_corpus() -> list:
    try:
        with open(CORPUS_PATH, "r", encoding="utf-8") as handle:
            data = json.load(handle)
        return data if isinstance(data, list) else []
    except Exception:
        return []


def search(keyword: str) -> list:
    """关键词检索：按关键词切分后逐词命中（标题/正文都算）。"""
    keyword = (keyword or "").strip()
    if not keyword:
        return []
    tokens = [t for t in keyword.replace("，", " ").replace("、", " ").split() if t]
    if not tokens:
        tokens = [keyword]
    hits = []
    for item in load_corpus():
        title = str(item.get("title", ""))
        content = str(item.get("content", ""))
        blob = title + " " + content
        score = sum(1 for token in tokens if token in blob)
        if score > 0:
            hits.append((score, item))
    hits.sort(key=lambda pair: pair[0], reverse=True)
    return [item for _, item in hits[:3]]


def handle(message: dict):
    method = message.get("method")
    mid = message.get("id")
    params = message.get("params") or {}

    if method == "initialize":
        # ★ 回客户端要的协议版本（协商），别硬回自己那个
        version = params.get("protocolVersion") or PROTOCOL_VERSION
        return {
            "jsonrpc": "2.0",
            "id": mid,
            "result": {
                "protocolVersion": version,
                "capabilities": {"tools": {}},
                "serverInfo": {"name": "agent-mvp-policy", "version": "1.0"},
            },
        }

    if method == "tools/list":
        return {"jsonrpc": "2.0", "id": mid, "result": {"tools": TOOLS}}

    if method == "tools/call":
        name = params.get("name")
        arguments = params.get("arguments") or {}
        if name != "lookup_policy":
            return {"jsonrpc": "2.0", "id": mid,
                    "error": {"code": -32601, "message": "unknown tool: %s" % name}}
        hits = search(str(arguments.get("keyword", "")))
        if hits:
            text = "\n".join("[%s] %s" % (item.get("doc_id", ""), item.get("content", "")) for item in hits)
        else:
            text = "（本地政策库里没有匹配到这条；不要编时效，按无政策处理）"
        return {
            "jsonrpc": "2.0",
            "id": mid,
            "result": {"content": [{"type": "text", "text": text}], "isError": False},
        }

    if mid is None:
        return None  # 通知类消息，不回
    return {"jsonrpc": "2.0", "id": mid,
            "error": {"code": -32601, "message": "unsupported method: %s" % method}}


def main() -> int:
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            message = json.loads(line)
        except Exception:
            continue
        try:
            response = handle(message)
        except Exception as exc:  # 服务器不能因为一条坏消息就退出
            response = {"jsonrpc": "2.0", "id": message.get("id"),
                        "error": {"code": -32603, "message": str(exc)}}
        if response is not None:
            send(response)
    return 0


if __name__ == "__main__":
    sys.exit(main())
