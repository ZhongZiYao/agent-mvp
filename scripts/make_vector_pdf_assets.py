#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 38：造一份【公式与表格都是矢量】的 PDF（用来正确测公式识别）。

★ 为什么必须重造（站 38 实测踩到的坑）
--------------------------------------
站 37 的素材把公式用 matplotlib 渲染成 **PNG 再嵌进 PDF** ⇒
在 PDF 里它就是**一张位图** ⇒ 任何解析器都只能把它判成 ``type: image``，
**测的不是「公式识别能力」，是「图片识别能力」**。

⇒ 这里改用 matplotlib 的 ``PdfPages``：
- 公式 = **mathtext 矢量**（真·文字 + 路径，不是位图）
- 表格 = matplotlib 原生 ``ax.table``（真·带框线的表格）
⇒ 这样测出来的才是「版面分析能不能把公式判成 formula」。

用法：
    python scripts/make_vector_pdf_assets.py
    python scripts/probe_mineru_formula.py --base http://127.0.0.1:8001 --tier standard \
        --file target/assets/vector-formula-table.pdf
"""
import os
import sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.backends.backend_pdf import PdfPages

HERE = os.path.dirname(os.path.abspath(__file__))
OUT_DIR = os.path.join(HERE, "..", "target", "assets")


def build(path):
    with PdfPages(path) as pdf:
        # ── 第 1 页：公式 + 表格（都是矢量）────────────────────────
        fig = plt.figure(figsize=(8.27, 11.69))          # A4
        fig.text(0.08, 0.93, "Refund Settlement Rules", fontsize=18, fontweight="bold")
        fig.text(0.08, 0.90, "The table below lists per-channel settlement windows.",
                 fontsize=11)

        # 表格（matplotlib 原生表格 ⇒ 真的带框线）
        ax = fig.add_axes([0.08, 0.62, 0.84, 0.22])
        ax.axis("off")
        table = ax.table(cellText=[["Alipay", "3", "-"],
                                   ["Bank card", "5", "-"],
                                   ["Wallet", "1", "1000"]],
                         colLabels=["Channel", "Days", "Cap"],
                         loc="center", cellLoc="center")
        table.auto_set_font_size(False)
        table.set_fontsize(11)
        table.scale(1, 1.6)

        # 公式（mathtext ⇒ 矢量）
        fig.text(0.08, 0.50, r"Energy relation: $E = mc^2$", fontsize=15)
        fig.text(0.08, 0.43, r"Gradient: $\frac{\partial \mathcal{L}}{\partial w_i} = "
                             r"\sum_j \delta_{ij}\,r_j$", fontsize=15)
        fig.text(0.08, 0.36, r"Delay: $\Delta t = \max(0, \text{days} - \text{base})$", fontsize=15)
        fig.text(0.08, 0.30, "The formulas above apply to every channel in the table.",
                 fontsize=11)
        pdf.savefig(fig)
        plt.close(fig)

        # ── 第 2 页：纯公式（排除表格干扰）─────────────────────────
        fig = plt.figure(figsize=(8.27, 11.69))
        fig.text(0.08, 0.90, "Formula Only Page", fontsize=18, fontweight="bold")
        fig.text(0.08, 0.80, r"$a^2 + b^2 = c^2$", fontsize=20)
        fig.text(0.08, 0.70, r"$\int_0^\infty e^{-x^2}\,dx = \frac{\sqrt{\pi}}{2}$", fontsize=20)
        fig.text(0.08, 0.60, r"$\sum_{i=1}^{n} x_i = \frac{n(n+1)}{2}$", fontsize=20)
        pdf.savefig(fig)
        plt.close(fig)
    return path


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    path = os.path.join(OUT_DIR, "vector-formula-table.pdf")
    build(path)
    print("已生成：%s（%d 字节）" % (path, os.path.getsize(path)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
