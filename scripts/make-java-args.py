#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 28：生成 java 的 @argfile（classpath 太长时的救命符）。

★ 为什么需要它
  加了 Tika（30 个 jar / 28.5 MB）之后，classpath 字符串有 46 KB，
  超过 Windows 命令行上限（32 767 字符）⇒ 直接 `java -cp ...` 会报
  「nohup: failed to run command 'java': Argument list too long」。

★ 两个坑（都踩过）
  ① argfile 里【反斜杠是转义符】⇒ Windows 路径必须换正斜杠
     （本机的 Maven 仓库在 "D:\\Program Files\\..." 下，正好两个坑叠在一起）；
  ② argfile 每行是一个参数 ⇒ `-cp` 与它的值要分两行。

★ 拆成多模块后：classpath 由【mvp-app 的依赖】给出（-am 会把兄弟模块的产物一起算进来）
  ⇒ 命令必须带 -pl mvp-app -am。

用法：
    mvn -B -o -pl mvp-app -am dependency:build-classpath -Dmdep.outputFile=target/cp-run.txt -Dmdep.includeScope=runtime
    python scripts/make-java-args.py
    java @target/java-args.txt com.example.mvp.app.MvpApplication --server.port=8093
"""
import io
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PROJECT = os.path.dirname(HERE)
CP_FILE = os.path.join(PROJECT, 'target', 'cp-run.txt')
OUT_FILE = os.path.join(PROJECT, 'target', 'java-args.txt')


def main():
    if not os.path.exists(CP_FILE):
        sys.exit('找不到 %s —— 先跑 mvn dependency:build-classpath -Dmdep.outputFile=target/cp-run.txt' % CP_FILE)
    with io.open(CP_FILE, encoding='utf-8') as handle:
        cp = handle.read().strip()
    # ★ 反斜杠在 argfile 里是转义符 ⇒ 换正斜杠
    cp = cp.replace('\\', '/')
    classes = 'mvp-app/target/classes' if os.path.isdir(os.path.join(PROJECT, 'mvp-app', 'target', 'classes')) else ''
    value = classes + ';' + cp if classes else cp
    with io.open(OUT_FILE, 'w', encoding='utf-8', newline='\n') as handle:
        handle.write('-cp\n"%s"\n' % value)
    print('已生成 %s（%d 字节）' % (OUT_FILE, os.path.getsize(OUT_FILE)))


if __name__ == '__main__':
    main()
