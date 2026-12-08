#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""站 14 真机验收：审计内容 == 用户实际看到的脱敏输出（本地假模型，不烧 token）。

场景 A：正常收尾 —— 比对
   ① 用户看到的（delta 累积）② done 帧里的权威终稿 ③ cs_audit_log.detail ④ cs_message.content
场景 B：中途断流 —— 假模型只吐一半正文就掐断，比对
   ⑤ 用户已经看到的那半截 ⑥ cs_audit_log.detail（action=CHAT_REPLY_INTERRUPTED）
场景 C：模型抄错金额 —— 假模型故意把真值金额写成 0.00，验证接地修正
"""
import json
import os
import subprocess
import sys
import time
import urllib.request

BASE = os.environ.get('MVP_BASE', 'http://localhost:8094')
HERE = os.path.dirname(os.path.abspath(__file__))


def call(path, payload=None, token=None):
    h = {'Content-Type': 'application/json; charset=utf-8'}
    if token:
        h['Authorization'] = 'Bearer ' + token
    data = json.dumps(payload).encode('utf-8') if payload is not None else None
    r = urllib.request.Request(BASE + path, data=data, headers=h)
    with urllib.request.urlopen(r, timeout=180) as resp:
        return json.loads(resp.read().decode('utf-8'))


def psql(sql):
    """跑一条 psql 查询；换行替换成 ⏎ 再切分（否则多行正文会把结果切碎）。"""
    out = subprocess.run(['docker', 'exec', 'mvp-postgres', 'psql', '-U', 'postgres',
                          '-d', 'customer_service', '-At', '-F', '\x1f', '-c', sql],
                         capture_output=True, text=True, encoding='utf-8')
    rows = []
    for line in out.stdout.rstrip('\n').split('\n'):
        if not line:
            continue
        cols = line.split('\x1f')
        rows.append(cols)
    return rows


def q(text):
    """把换行换成 ⏎ 再查（正文里有换行，不处理会把结果切碎）。"""
    sql = ("select replace(replace(action, chr(10), '@@'), chr(13), '') || chr(9) || "
           "replace(replace(coalesce(detail, ''), chr(10), '@@'), chr(13), '') "
           "from cs_audit_log %s order by id;")
    return psql(sql % text)


def sse_frames(message, token):
    """完整读一条 SSE 流，返回 (delta 累积, done 帧负载, 帧数)。"""
    body = json.dumps({'sessionId': None, 'message': message}).encode('utf-8')
    req = urllib.request.Request(BASE + '/api/chat/stream', data=body, headers={
        'Content-Type': 'application/json; charset=utf-8',
        'Accept': 'text/event-stream',
        'Authorization': 'Bearer ' + token,
    })
    chunks, done, n = [], None, 0
    with urllib.request.urlopen(req, timeout=180) as resp:
        event = None
        for raw in resp:
            n += 1
            line = raw.decode('utf-8').rstrip('\n')
            if line.startswith('event:'):
                event = line[6:].strip()
            elif line.startswith('data:'):
                payload = line[5:].strip()
                if event == 'delta':
                    chunks.append(json.loads(payload).get('text', ''))
                elif event in ('done', 'error'):
                    done = (event, json.loads(payload))
    return ''.join(chunks), done, n


def main():
    # ── 0. 注册用户（播种器会给他造几笔演示订单）────────────────────────
    user = 'audit_probe_%d' % int(time.time() % 100000)
    auth = call('/api/auth/register', {'username': user, 'password': 'probe-pass-123',
                                       'nickname': '审计探针'})
    token, uid = auth['data']['token'], auth['data']['userId']
    time.sleep(1.5)
    orders = [{'orderNo': r[0], 'amount': r[1]} for r in
              psql("select order_no, amount from cs_order where user_id = '%s' order by order_no;" % uid)]
    print('用户 %s (%s)，演示订单 %d 笔：%s' % (user, uid, len(orders),
                                            [(o['orderNo'], o['amount']) for o in orders]))
    if not orders:
        print('!! 没有播种订单，无法验收金额接地')
        return 1

    # ── 1. 场景 A：正常收尾（假模型把金额抄错）──────────────────────────
    cfg = {'orders': orders, 'mode': 'tool_then_wrong', 'wrongAmount': '0.00'}
    with open(os.path.join(HERE, 'fake-model.json'), 'w', encoding='utf-8') as f:
        json.dump(cfg, f, ensure_ascii=False)

    visible, done, frames = sse_frames('我的订单有哪些', token)
    print('\n=== 场景 A：正常收尾（模型抄错金额）===')
    print('SSE 行数 = %d' % frames)
    print('用户看到的(delta 累积) = %r' % visible)
    print('done 帧 = %s' % (done[1] if done else None))
    session_a = done[1].get('sessionId') if done and done[0] == 'done' else None
    time.sleep(1.5)

    rows = psql("select action, replace(replace(coalesce(detail,''), chr(10), '@@'), chr(13), '') "
                "from cs_audit_log where session_id = '%s' order by id;" % (session_a or ''))
    print('\ncs_audit_log:')
    for r in rows:
        print('  action=%s  detail=%r' % (r[0], r[1].replace('@@', '\n')))
    msgs = psql("select replace(replace(coalesce(content,''), chr(10), '@@'), chr(13), ''), "
                "finish_reason from cs_message where session_id = '%s' "
                "and role = 'ASSISTANT' order by id;" % (session_a or ''))
    print('cs_message:')
    for r in msgs:
        print('  finish_reason=%s  content=%r' % (r[1], r[0].replace('@@', '\n')))

    same = []
    if done and done[0] == 'done':
        same.append(('delta 累积 != done 终稿（金额修正发生在终稿上）',
                     visible != done[1]['reply']))
        same.append(('done 终稿 == 审计 detail', done[1]['reply'] == rows[0][1].replace('@@', '\n')))
    if msgs:
        same.append(('done 终稿 == 消息表 content', done[1]['reply'] == msgs[0][0].replace('@@', '\n')))
        same.append(('金额已修正为真值', '0.00' not in msgs[0][0]))
    for label, ok in same:
        print('  %s : %s' % ('PASS' if ok else 'FAIL', label))

    # ── 2. 场景 B：中途断流 ────────────────────────────────────────────
    cfg['cutBytes'] = 120
    with open(os.path.join(HERE, 'fake-model.json'), 'w', encoding='utf-8') as f:
        json.dump(cfg, f, ensure_ascii=False)
    visible2, done2, frames2 = sse_frames('我的订单有哪些', token)
    print('\n=== 场景 B：中途断流 ===')
    print('SSE 行数 = %d，用户收到 = %r' % (frames2, visible2))
    print('done/error 帧 = %s' % (done2[1] if done2 else None))
    session_b = done2[1].get('sessionId') if done2 and done2[0] == 'done' else None
    time.sleep(2.5)
    rows_b = psql("select action, replace(replace(coalesce(detail,''), chr(10), '@@'), chr(13), '') "
                  "from cs_audit_log order by id desc limit 3;")
    print('cs_audit_log（最近 3 条）:')
    for r in rows_b:
        print('  action=%s  len=%d  detail=%r' % (r[0], len(r[1]), r[1].replace('@@', '\n')[:160]))
    msgs_b = psql("select replace(replace(coalesce(content,''), chr(10), '@@'), chr(13), ''), "
                  "finish_reason from cs_message order by id desc limit 3;")
    print('cs_message（最近 3 条）:')
    for r in msgs_b:
        print('  finish_reason=%s  content=%r' % (r[1], r[0].replace('@@', '\n')[:160]))

    # ── 3. 场景 C：只吐一半正文，上游直接掐断（chunked + RST）────────────
    cfg.pop('cutBytes', None)
    cfg['failAfter'] = True
    cfg['halfContent'] = True
    with open(os.path.join(HERE, 'fake-model.json'), 'w', encoding='utf-8') as f:
        json.dump(cfg, f, ensure_ascii=False)
    visible3, done3, frames3 = sse_frames('我的订单有哪些', token)
    print('\n=== 场景 C：上游吐了一半就掐断 ===')
    print('SSE 行数 = %d，用户收到 = %r' % (frames3, visible3[:200]))
    print('done/error 帧 = %s' % (done3[1] if done3 else None))
    time.sleep(3)
    rows_c = psql("select action, replace(replace(coalesce(detail,''), chr(10), '@@'), chr(13), '') "
                  "from cs_audit_log order by id desc limit 2;")
    print('cs_audit_log（最近 2 条）:')
    for r in rows_c:
        print('  action=%s  len=%d  detail=%r' % (r[0], len(r[1]), r[1].replace('@@', '\n')[:200]))
    msgs_c = psql("select replace(replace(coalesce(content,''), chr(10), '@@'), chr(13), ''), "
                  "finish_reason from cs_message order by id desc limit 2;")
    print('cs_message（最近 2 条）:')
    for r in msgs_c:
        print('  finish_reason=%s  content=%r' % (r[1], r[0].replace('@@', '\n')[:200]))
    if rows_c:
        detail_c = rows_c[0][1].replace('@@', '\n')
        print('  %s : %s' % ('PASS' if detail_c == visible3 else 'FAIL',
                              '用户已见的那半截 == 审计 detail（逐字节）'))
        print('  %s : %s' % ('PASS' if rows_c[0][0] == 'CHAT_REPLY_INTERRUPTED' else 'FAIL',
                              '中断的动作标成 CHAT_REPLY_INTERRUPTED'))
    return 0


if __name__ == '__main__':
    sys.exit(main())
