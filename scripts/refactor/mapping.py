# -*- coding: utf-8 -*-
"""模块化重构的「包 → 模块」映射表（单一真相）。

★ 阶段说明：
  ① 【阶段 0】按旧包名做的「类 → (模块, 目标包)」映射，已经在批次 1 里全部执行完
     （523 个类完成按领域簇的包名重命名）。
  ② 【本文件现在的形态】按【新包名】的模块归属 —— 包名前缀即模块，
     搬迁批次（批次 2~7）直接用它决定「这个类搬到哪个模块」。

★ 依赖方向是【全序】：core < identity < knowledge < business < agent < admin < app。
"""

MODULES = ["mvp-core", "mvp-identity", "mvp-knowledge", "mvp-business",
           "mvp-agent", "mvp-admin-api", "mvp-app"]

# ── 包名前缀 → 模块（模块内不再有子包结构，包名前缀即模块）───────────
PREFIX_RULES = [
    ("core.",     "mvp-core"),
    ("identity.", "mvp-identity"),
    ("knowledge.", "mvp-knowledge"),
    ("business.", "mvp-business"),
    ("agent.",    "mvp-agent"),
    ("admin.",    "mvp-admin"),
    ("app.",      "mvp-app"),
]

# ── 精确包名 → 模块（模块根包，例如 com.example.mvp.core 本身）─────────
PKG_RULES = {
    "core": "mvp-core",
    "identity": "mvp-identity",
    "knowledge": "mvp-knowledge",
    "business": "mvp-business",
    "agent": "mvp-agent",
    "admin": "mvp-admin",
    "app": "mvp-app",
}

# ── 文本替换（目前为空：包名重命名阶段已全部处理完）──────
TEXT_REPL = []
