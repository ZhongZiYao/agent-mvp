#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""★ 站 86：评测脚本的共享判定（【失败的请求不许静默跳过】）。

【为什么要有这个】
站 86 跑三次评测时，**run5 少了一条用例**（intent-15）——
原因不是评测逻辑，是**那次聊天请求失败了**（模型侧/网关侧的偶发错误），
脚本拿到空的 sessionId 就 `continue` 了 ⇒ 这条用例**人间蒸发**。

⇒ 后果有两条：
  1. **分母变了**（30 → 29）⇒ 门禁的「口径不一致」会拦（fail-closed ✓ 拦住了），
     但报告本身不会说「有一条根本没跑成」⇒ 排查要多绕一圈；
  2. 更糟的场景：**降级轮次**如果是被跳过的，它就不会计入任何口径
     ⇒ 指标看起来「更干净」了 ⇒ 失真。

⇒ 站 86 起：失败的请求**必须**被①记进报告 ②打印出来 ③让脚本以非 0 退出。
"""

from __future__ import annotations


def failed_case(reply):
    """这次聊天请求算不算失败（True = 失败，不计入评测）。"""
    if not isinstance(reply, dict):
        return True
    data = reply.get("data")
    if not isinstance(data, dict):
        return True
    code = reply.get("code")
    if code is not None and code != 0:
        return True
    return not data.get("sessionId")


def failure_reason(reply):
    """失败原因（一行，给人看的）。"""
    if not isinstance(reply, dict):
        return "响应不是对象"
    code = reply.get("code")
    message = reply.get("message")
    data = reply.get("data")
    if code is not None and code != 0:
        return "code=%s message=%s" % (code, message)
    if not isinstance(data, dict):
        return "响应里没有 data：%s" % (message,)
    if not data.get("sessionId"):
        return "响应里没有 sessionId（会话没建起来）：%s" % (message,)
    return ""
