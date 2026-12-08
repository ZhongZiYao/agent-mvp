#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""本地假模型服务（OpenAI 兼容流式）—— 真机验收用，不烧 token。

用途：
  ① mode=tool_then_wrong —— 第一轮回一个 list_my_orders 工具调用，
     第二轮把【真值金额】故意写成错的（模拟站 17 实测到的「模型抄错金额」）；
  ② mode=tool_then_wrong_cut —— 同上，但正文只吐一半就断链（模拟「中途出错」）。

配置来自同目录的 fake-model.json：
  {"orders": [{"orderNo": "...", "amount": "299.00"}, ...]}
"""
import json
import os
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
CONFIG_PATH = os.path.join(HERE, 'fake-model.json')


def load_config():
    """读配置；文件不存在时退回一个能跑的空配置（别让脚本在缺文件时直接崩）。"""
    if not os.path.exists(CONFIG_PATH):
        return {'orders': [], 'mode': 'tool_then_wrong', 'wrongAmount': '0.00'}
    with open(CONFIG_PATH, encoding='utf-8') as f:
        return json.load(f)


class Handler(BaseHTTPRequestHandler):

    protocol_version = 'HTTP/1.1'

    def log_message(self, fmt, *args):
        sys.stderr.write("[fake-model] " + (fmt % args) + "\n")

    def do_POST(self):
        length = int(self.headers.get('Content-Length', 0))
        raw = self.rfile.read(length)
        try:
            payload = json.loads(raw.decode('utf-8'))
        except Exception:
            payload = {}
        cfg = load_config()
        self.last_messages = payload.get('messages', [])
        # 这一轮之前有没有工具结果 —— 有就说明模型已经被喂过工具输出，该给最终答复了
        has_tool_result = any(m.get('role') == 'tool' for m in self.last_messages)
        if not has_tool_result:
            self._tool_call(cfg)
        else:
            self._final_answer(cfg)

    # ── 第一轮：回一个工具调用 ─────────────────────────────────────────
    def _tool_call(self, cfg):
        mode = cfg.get('mode', 'tool_then_wrong')
        if mode == 'policy':
            # ★ 站 19：调政策检索工具（真实向量召回发生在后端）
            args = json.dumps({"query": cfg.get('query', '到账'), "topK": 3}, ensure_ascii=False)
            name = 'search_policy'
        else:
            args = json.dumps({"limit": 5}, ensure_ascii=False)
            name = 'list_my_orders'
        chunks = [
            {"id": "1", "object": "chat.completion.chunk", "created": 0, "model": "fake",
             "choices": [{"index": 0, "delta": {"role": "assistant", "tool_calls": [
                 {"index": 0, "id": "call_1", "type": "function",
                  "function": {"name": name, "arguments": args}}]},
                 "finish_reason": None}]},
            {"id": "1", "object": "chat.completion.chunk", "created": 0, "model": "fake",
             "choices": [{"index": 0, "delta": {}, "finish_reason": "tool_calls"}]},
        ]
        self._stream(chunks, done=True)

    # ── 第二轮：给出最终答复 ────────────────────────────────────────────
    def _final_answer(self, cfg):
        mode = cfg.get('mode', 'tool_then_wrong')
        if mode == 'policy':
            # ★ 把工具结果【原样回显】⇒ 能证明「召回到的政策块真的进了模型上下文」
            tool_text = ''
            for m in getattr(self, 'last_messages', []):
                if m.get('role') == 'tool':
                    tool_text = m.get('content', '')
            text = tool_text or '（没有拿到工具结果）'
            self._stream([{"id": "2", "object": "chat.completion.chunk", "created": 0,
                           "model": "fake",
                           "choices": [{"index": 0,
                                        "delta": {"role": "assistant", "content": text},
                                        "finish_reason": "stop"}]}],
                         done=True)
            return
        orders = cfg.get('orders') or []
        mode = cfg.get('mode', 'tool_then_wrong')
        if not orders:
            text = "暂时没有查到订单。"
        else:
            lines = []
            for o in orders:
                wrong = cfg.get('wrongAmount', '0.00')
                lines.append("- %s：已完成，%s 元，显示器支架" % (o['orderNo'], wrong))
            text = "您有 %d 笔订单：\n%s" % (len(orders), "\n".join(lines))
        if cfg.get('halfContent'):
            # 只给一半正文，然后掐断连接 ⇒ 「用户已经看到半截，之后上游挂了」
            text = text[:max(1, len(text) // 2)]
        self._stream([{"id": "2", "object": "chat.completion.chunk", "created": 0, "model": "fake",
                       "choices": [{"index": 0, "delta": {"role": "assistant", "content": text},
                                    "finish_reason": "stop"}]}],
                     done=True, cut=cfg.get('cutBytes'), fail_after=cfg.get('failAfter', False))

    # ── 流式吐 chunk ─────────────────────────────────────────────────
    def _stream(self, chunks, done=True, cut=None, fail_after=False):
        body = b''
        for c in chunks:
            body += ('data: ' + json.dumps(c, ensure_ascii=False) + '\n\n').encode('utf-8')
        if done:
            body += b'data: [DONE]\n\n'

        # 模式①：截断正文（Content-Length 说法一致 ⇒ 客户端读到的是「合法但残缺」的响应）
        if cut is not None and cut < len(body):
            body = body[:cut]
            self.send_response(200)
            self.send_header('Content-Type', 'text/event-stream')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            self.wfile.flush()
            self.close_connection = True
            return

        # 模式②：chunked 吐完正文后【直接 RST 断链】⇒ 客户端看到不完整的 chunked body
        #   （这是「上游吐了一半就挂掉」的形态：内容已经出网，随后连接被掐断）
        if fail_after:
            self.send_response(200)
            self.send_header('Content-Type', 'text/event-stream')
            self.send_header('Transfer-Encoding', 'chunked')
            self.end_headers()
            for c in chunks:
                data = ('data: ' + json.dumps(c, ensure_ascii=False) + '\n\n').encode('utf-8')
                self.wfile.write(('%x\r\n' % len(data)).encode('utf-8') + data + b'\r\n')
                self.wfile.flush()
            sock = self.connection
            try:
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack('ii', 1, 0))
                sock.close()
            except OSError:
                pass
            self.close_connection = True
            return

        self.send_response(200)
        self.send_header('Content-Type', 'text/event-stream')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        self.wfile.flush()


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 18080
    server = ThreadingHTTPServer(('127.0.0.1', port), Handler)
    sys.stderr.write('[fake-model] listening on 127.0.0.1:%d\n' % port)
    server.serve_forever()


if __name__ == '__main__':
    main()
