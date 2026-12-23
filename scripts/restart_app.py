#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 31：重启应用（重建向量索引）。

为什么要有这个脚本
------------------
站 31 的「重灌语料」是两步：

    ① scripts/SeedCorpus.java   —— 写**块行**（cs_knowledge），走站 30 的结构化切块管线
    ② 重启应用                  —— KnowledgeIngestRunner 用生产代码把块行灌进**向量表**

★ 为什么向量表不由 ① 写：向量表是**派生索引**，项目一贯的纪律是「启动时重建」。
把「切块」与「向量化」拆成两步 ⇒ 两段各自可单独量（切块效果 vs 检索效果），
也避免脚本自己拼一遍向量写入逻辑（那必然与线上漂移）。

用法：
    python scripts/restart_app.py            # 停掉旧的，起新的
    python scripts/restart_app.py --wait 180 # 起完等 180 秒（默认 90）
"""

from __future__ import annotations

import argparse
import os
import pathlib
import subprocess
import sys
import socket
import time
import urllib.request

PROJECT = pathlib.Path(__file__).resolve().parent.parent
JAVA = pathlib.Path(os.environ.get("JAVA_HOME", r"D:\Program Files\JAVA\jdk-21")) / "bin" / "java.exe"
LOGS = PROJECT / "logs"
PORT = int(os.environ.get("MVP_PORT", "8093"))

# ★ 本机开发用的环境变量：值都能用同名环境变量覆盖（别把真实密钥写进仓库）。
ENV_DEFAULTS = {
    "MVP_KNOWLEDGE_ENABLED": "true",
    # ★ 站 100 修正：**默认不接 RocketMQ**。
    #   为什么：接了 MQ 就注册了切块消费者 ⇒ 这个实例会【抢走别的实例的切块任务】
    #   ⇒ 而多实例通常各连各的库 ⇒ 抢到的任务在这个库里找不到文档 ⇒ 白跑；
    #   更糟的是：抢到的是【同一个库】时，任务会被这个实例处理，
    #   而它的向量路可能是关的（RAG=false）⇒ 文档【只有块行、没有向量】
    #   ⇒ 向量检索召不回它（★ 站 100 真的踩到了，详见 docs/notes/station100-*.md）。
    #   ⇒ 需要接 MQ 时显式 export：ROCKETMQ_NAME_SERVER=127.0.0.1:9876
    #   （不接 MQ 时切块自动退回【同步】执行，功能不缺，只是上传慢一点）
    # ★ 站 61：**不要**在这里写死模型配置 ——
    #   模型该由 .env / 环境变量 / application.yml 决定（默认是 MiniMax）。
    #   这里硬写会【盖掉 .env】：环境变量的优先级高于 spring.config.import 进来的 .env
    #   ⇒ 脚本起的实例跑的就不是你以为的那个模型（这条真踩过：脚本硬写 qwen3，
    #     而 .env 里早已把本地模型那两行注释掉了）。
    #   要跑本地模型就【显式导出】这两个变量（export MVP_MODEL_BASE_URL=... MVP_MODEL_MODEL=...）。
    "MVP_DATASOURCE_ENABLED": "true",
    "MVP_CHAT_LOG_STORE": "jdbc",
    "MVP_STATE_STORE": "redis",
    "REDIS_PASSWORD": "123456",
    "MVP_JWT_SECRET": "test-secret-for-local",
    # ★ 站 100 修正：**评测实例默认不参与知识写侧**。
    #   为什么：知识写侧会注册 RocketMQ 消费者（mvp.knowledge.enabled + rocketmq.name-server）
    #   ⇒ 与【别的实例共用同一个 topic 与消费者组】时，谁抢到任务谁处理；
    #   而本脚本的实例通常关着向量路（RAG=false）⇒ 抢到的任务【只写块行、不写向量】
    #   ⇒ 那份文档在向量检索里永远召不回（★ 真的踩到过，见站 100 文档的「事故与修复」）。
    #   ⇒ 评测只需要读侧（search_policy），写侧关掉即可；
    #   ⇒ 需要用它做上传/切块时显式 export MVP_KNOWLEDGE_ENABLED=true（并确认向量路是开的）。
    "MVP_KNOWLEDGE_ENABLED": "false",
    "MVP_MINERU_SELF_HOSTED": "true",
    "MVP_MINERU_TIER": "basic",
}


def kill_old() -> None:
    """按端口停掉旧进程（Windows: netstat 找 PID ⇒ taskkill）。"""
    try:
        out = subprocess.run(["netstat", "-ano"], capture_output=True, text=True).stdout
    except Exception:
        return
    pids = set()
    for line in out.splitlines():
        if f":{PORT}" in line and "LISTENING" in line:
            parts = line.split()
            if parts and parts[-1].isdigit():
                pids.add(parts[-1])
    for pid in pids:
        print("停掉旧进程 PID", pid)
        subprocess.run(["taskkill", "/F", "/PID", pid], capture_output=True)
    if pids:
        time.sleep(3)


def started(log_path: pathlib.Path) -> bool:
    """★ 应用是否已经启动完成（Spring 的 Started 那行日志）。

    ⚠️ 站 71 记的坑：原来的就绪探针打的是 ``/actuator/health``，
    而**本项目没有 actuator 端点** ⇒ 那个 URL 恒 404 ⇒ 探针恒假
    ⇒ 脚本每次都「等满 N 秒还没就绪」然后返回 1，
    可应用其实早就起来了（站 71 实测：应用 11.6 秒就绪，脚本等了 60 秒后还在报没就绪）。
    ⇒ 判据改成【日志里出现 Started 行】+【端口能连】，不依赖任何端点。
    """
    try:
        text = log_path.read_text(encoding="utf-8", errors="replace")
    except Exception:
        return False
    return "Started MvpApplication" in text


def port_open() -> bool:
    """端口能不能连上（不依赖 HTTP 端点存在）。"""
    try:
        with socket.create_connection(("127.0.0.1", PORT), timeout=3):
            return True
    except OSError:
        return False


def index_ready(log_path: pathlib.Path) -> bool:
    """★ 等向量索引就绪（KnowledgeIngestRunner 的那行日志）——
    端口可用 ≠ 索引好了：应用是先起 web 容器、后跑 ApplicationRunner 的。

    ⚠️ ⚠️ 站 71 的第二个坑：**RAG 关掉时这两行日志压根不会出现**
    （没有索引要重建、也没有政策库要报空）⇒
    用「向量索引就绪 / 政策库为空」当就绪判据，在 ``MVP_RAG_ENABLED=false`` 下恒假。
    ⇒ 现在【RAG 关时不看这两行】，只看「应用已启动 + 端口可连」。
    """
    if os.environ.get("MVP_RAG_ENABLED", "true").lower() in ("false", "0", "off"):
        return True
    try:
        text = log_path.read_text(encoding="utf-8", errors="replace")
    except Exception:
        return False
    tail = text[-4000:]
    return "向量索引就绪" in tail or "政策库为空" in tail


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--wait", type=int, default=90, help="起完等多少秒再看健康")
    args = parser.parse_args()

    if not (PROJECT / "target" / "java-args.txt").exists():
        sys.exit("找不到 target/java-args.txt —— 先跑 python scripts/make-java-args.py")

    kill_old()

    env = dict(os.environ)
    for key, value in ENV_DEFAULTS.items():
        env.setdefault(key, value)

    LOGS.mkdir(parents=True, exist_ok=True)
    # ★ 截断而不是追加：脚本要按日志里的「向量索引就绪」判断启动完成，
    #   留着上一轮的同一行会把「还没好」误判成「好了」。
    out = open(LOGS / f"app-{PORT}.out.log", "wb")
    err = open(LOGS / f"app-{PORT}.err.log", "wb")
    flags = 0
    if os.name == "nt":
        flags = subprocess.CREATE_NO_WINDOW

    print("启动应用（端口 %d），日志：logs/app-%d.out.log" % (PORT, PORT))
    subprocess.Popen([str(JAVA), "@target/java-args.txt", "com.example.mvp.MvpApplication",
                      f"--server.port={PORT}"],
                     cwd=str(PROJECT), env=env, stdout=out, stderr=err,
                     creationflags=flags)

    deadline = time.time() + args.wait
    index_log = LOGS / f"app-{PORT}.out.log"
    while time.time() < deadline:
        time.sleep(5)
        if started(index_log) and port_open() and index_ready(index_log):
            print("✔ 应用已就绪且向量索引已重建：http://127.0.0.1:%d" % PORT)
            return 0
    print("⚠ 等了 %d 秒还没就绪 —— 看 logs/app-%d.out.log" % (args.wait, PORT))
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
