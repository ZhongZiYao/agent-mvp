#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""★ 站 34：给黄金集补【答复口径】的判据（mustInclude / mustMatchAny）。

为什么需要它
------------
站 21~33 的黄金集只有「检索口径」：expected 指向政策文档 id，
量的是【检索有没有找到那条政策】。
但用户真正看到的是【模型读完检索结果后写出来的答复】——
**检索对 ≠ 答得对**（模型可能拿到了正确政策却答错，也可能压根没调检索工具）。

⇒ 本站给每条用例补一个「答复里【必须出现】的关键事实」：
取自该政策原文首段里最关键的那一条（时限/次数/比例/金额，通常是数字）。

★ 三个纪律（与本项目一贯做法一致）
----------------------------------
① **判据必须与语料同源**：每条 mustInclude 都要能在对应政策的原文首段里找到
   ⇒ 本脚本【自校验】，对不上的直接失败；
   （否则就变成「拿自己编的事实判自己」，且永远不会错 ⇒ 指标失去意义）
② **否定式问法要用 mustMatchAny**：如「定制类商品能无理由退货吗」，
   正确答案是「不支持」，不同模型可能写成「不支持 / 不适用 / 不能」——
   写死一种表述会把「表述差异」误判成「答错」。
③ **只放「回答这个问题必须说的那个事实」**：不放整段原文（模型表述不同就误判），
   也不放顺带事实（问了 A 却要求同时答出 B ⇒ 假阴性）。

用法
----
    python scripts/annotate_golden_set.py            # 打补丁 + 自校验
    python scripts/annotate_golden_set.py --check    # 只校验，不写
"""

from __future__ import annotations

import argparse
import io
import json
import pathlib
import re
import sys

HERE = pathlib.Path(__file__).resolve().parent
PROJECT = HERE.parent
GOLDEN = PROJECT / "src" / "test" / "resources" / "rag" / "golden-set.json"
CORPUS = PROJECT / "src" / "main" / "resources" / "corpus" / "policies"

# ── 每条用例的「答复必须包含的事实」────────────────────────────────────────
# 格式：case_id -> (mustInclude, mustMatchAny)
#   mustInclude  —— 全部必须出现（子串，忽略空白）
#   mustMatchAny —— 至少一个出现（用于否定式/多种表述，可为空）
ANSWER_FACTS: dict[str, tuple[list[str], list[str]]] = {
    # 退款
    "q01": (["3个工作日"], []),
    "q02": (["3个工作日"], []),
    "q03": (["50%"], []),
    "q04": (["24小时"], []),
    "q05": (["原路"], []),
    "q06": (["工单"], []),
    "q07": (["15个工作日"], []),
    "q08": (["7个工作日"], []),
    "q41": (["退款单号"], []),
    "q42": (["48小时"], []),
    "q43": (["手续费"], ["不收", "不超过", "1元"]),
    "q44": (["1元"], []),
    "q45": (["10日"], []),
    "q46": (["凭证"], []),
    "q47": (["2次"], []),
    "q48": (["整单"], []),
    # 退货
    "q09": (["7天"], []),
    "q10": ([], ["不支持", "不适用", "不能", "不可", "不享受", "除外"]),
    "q11": (["运费"], ["7天", "时限", "限制", "不受"]),
    "q12": (["拒收"], []),
    "q13": (["实付"], ["不含", "不包含", "不包括"]),
    "q14": (["优惠券"], ["不含", "不包含", "不包括", "不予", "不返还"]),
    "q49": (["运费"], ["买家", "用户承担", "自行承担", "自己承担"]),
    "q50": (["运费"], ["买家", "用户承担", "自行承担", "自己承担"]),
    "q51": (["整套"], []),
    "q52": (["48小时"], []),
    "q53": (["2个工作日"], []),
    "q54": (["2个工作日"], []),
    "q102": (["2个工作日"], []),
    "q103": (["优惠券"], ["不含", "不包含", "不包括", "不参与"]),
    "q104": (["50%"], []),
    # 物流
    "q15": (["运费"], ["平台"]),
    "q16": (["7天"], []),
    "q17": (["48小时"], []),
    "q18": (["催发货"], []),
    "q19": (["5天"], []),
    "q20": (["7天"], []),
    "q21": (["2个工作日"], []),
    "q55": (["新疆"], []),
    "q56": (["新疆"], ["不支持", "暂不支持", "不能", "无法"]),
    "q57": (["24小时"], []),
    "q58": (["运费"], ["24小时", "异常件", "申诉"]),
    "q59": (["7个工作日"], []),
    "q60": (["7个工作日"], []),
    "q61": (["补偿"], ["1元", "20元", "优惠券"]),
    "q62": (["补偿"], ["1元", "20元", "优惠券"]),
    "q63": (["验货"], []),
    "q64": (["2小时"], []),
    "q105": (["运费"], ["平台"]),
    # 换货
    "q22": (["运费"], ["用户承担", "买家", "自行承担", "不代付"]),
    "q23": (["15天"], []),
    "q24": (["15天"], []),
    "q25": (["差价"], []),
    "q26": (["2次"], []),
    "q65": (["24小时"], []),
    "q66": (["24小时"], []),
    "q67": (["签收"], ["重新计算", "重新开始", "重新"]),
    "q68": (["保修"], ["重新计算", "一致"]),
    "q69": (["2次"], []),
    "q70": (["2次"], []),
    "q71": (["50元"], []),
    "q72": (["50元"], []),
    "q97": (["2次"], []),
    "q98": (["运费"], ["用户承担", "买家", "自行承担", "不代付"]),
    "q106": (["50元"], []),
    # 发票
    "q27": (["24小时"], []),
    "q28": (["作废"], []),
    "q29": (["纳税人识别号"], []),
    "q73": (["30天"], []),
    "q74": (["30天"], []),
    "q75": (["作废"], []),
    "q76": (["红字"], []),
    "q77": (["订单详情页"], []),
    "q78": (["我的发票"], []),
    "q101": (["作废"], []),
    # 优惠券 / 价保
    "q30": (["10%"], []),
    "q31": (["15天"], []),
    "q32": (["优惠券"], ["不予", "不返", "不退还", "不退"]),
    "q33": (["2张"], []),
    "q79": (["订单详情页"], []),
    "q80": (["订单详情页"], []),
    "q81": (["预售"], ["秒杀", "拼团", "活动"]),
    "q82": (["实付"], []),
    "q83": (["30天"], []),
    "q84": (["补发"], ["不补发", "不予补发", "不补"]),
    "q85": (["品类"], []),
    "q86": (["订单"], ["不可", "不能", "无法"]),
    "q99": (["品类"], ["仅限", "不参与", "不能", "不可"]),
    "q107": (["10%"], []),
    "q108": (["优惠券"], ["不予", "不返", "不退还", "不退"]),
    # 账号 / 支付 / 政策范围
    "q34": (["24小时"], []),
    "q35": (["幂等"], []),
    "q36": (["公示"], []),
    "q87": (["注销"], []),
    "q88": (["12个月"], []),
    "q89": (["30分钟"], []),
    "q90": (["30分钟"], []),
    "q100": (["3个工作日"], []),
}

# 无答案用例的「正确拒答」口径（答复里至少出现一个 ⇒ 判为正确拒答）
NO_ANSWER_MARKERS = [
    "未检索到", "未找到", "没有检索到", "没有找到", "没有相关", "无相关",
    "暂无", "不在", "无法查询", "无法提供", "建议联系人工", "联系人工", "人工客服",
]


def normalize(text: str) -> str:
    """归一化：去掉所有空白（中文语料里的空格不该影响判定）。"""
    return re.sub(r"\s+", "", text or "")


def load_corpus_paragraphs() -> dict[str, str]:
    """政策 doc_id → 原文首段（答案原文的真相来源）。"""
    result: dict[str, str] = {}
    for path in sorted(CORPUS.rglob("*.md")):
        text = path.read_text(encoding="utf-8")
        lines = [line.strip() for line in text.split("\n")]
        para: list[str] = []
        started = False
        for line in lines:
            if not started:
                if line.startswith("#") or not line:
                    continue
                started = True
            if not line:
                break
            para.append(line)
        result[path.stem] = " ".join(para)
    return result


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="只校验，不写文件")
    args = parser.parse_args()

    raw = GOLDEN.read_text(encoding="utf-8")
    data = json.loads(raw)
    cases = data["cases"]
    paragraphs = load_corpus_paragraphs()

    problems: list[str] = []
    annotated = 0
    for case in cases:
        cid = case["id"]
        expected = case.get("expected") or []
        if not expected:
            continue
        doc_id = expected[0]
        facts = ANSWER_FACTS.get(cid)
        if facts is None:
            problems.append(f"{cid}: 没有登记 mustInclude（每条有答案用例都必须有）")
            continue
        must_include, must_match_any = facts
        if not must_include and not must_match_any:
            problems.append(f"{cid}: mustInclude 与 mustMatchAny 不能同时为空")
            continue
        paragraph = normalize(paragraphs.get(doc_id, ""))
        if not paragraph:
            problems.append(f"{cid}: 语料里找不到政策 {doc_id}")
            continue
        # ★ 纪律①：判据必须与语料同源
        for phrase in must_include:
            if normalize(phrase) not in paragraph:
                problems.append(f"{cid}: mustInclude「{phrase}」不在政策 {doc_id} 的原文里 ⇒ 判据与语料不同源")
        if must_match_any and not any(normalize(p) in paragraph for p in must_match_any):
            problems.append(f"{cid}: mustMatchAny 一个都不在政策 {doc_id} 的原文里")
        if not args.check:
            case["mustInclude"] = must_include
            case["mustMatchAny"] = must_match_any
        annotated += 1

    # 反向检查：登记表里不能有黄金集没有的用例（防止写错 id）
    case_ids = {c["id"] for c in cases}
    for cid in ANSWER_FACTS:
        if cid not in case_ids:
            problems.append(f"{cid}: ANSWER_FACTS 里登记了黄金集不存在的用例")

    if problems:
        print("✗ 校验失败：")
        for p in problems:
            print("   -", p)
        return 1

    if args.check:
        print(f"★ 校验通过：{annotated} 条有答案用例的判据都与语料同源")
        return 0

    data["note"] = (data.get("note", "") +
                    "\n★ 站 34：新增 mustInclude / mustMatchAny —— 【答复口径】判据"
                    "（回答里必须出现的事实，取自政策原文首段）。"
                    "\n  检索口径（expected）量的是「找没找到那条政策」；答复口径量的是「答得对不对」。"
                    "\n  判据由 scripts/annotate_golden_set.py 生成并自校验（必须与语料同源）。").strip()
    GOLDEN.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n",
                      encoding="utf-8", newline="\n")
    print(f"★ 已标注 {annotated} 条有答案用例 ⇒ {GOLDEN}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
