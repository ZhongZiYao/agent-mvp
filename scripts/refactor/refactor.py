# -*- coding: utf-8 -*-
"""模块化重构的执行器：检查 / 改名 / 搬迁。

用法：
    python scripts/refactor/refactor.py check          # 算模块图（验无环）+ 报未映射类
    python scripts/refactor/refactor.py rename         # 就地改包名（阶段 0，一次性全改）
    python scripts/refactor/refactor.py move <module>  # 把某模块的类从 mvp-app 搬到 <module>/
    python scripts/refactor/refactor.py plan           # 打印每个模块的文件清单
"""
import io, os, re, shutil, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mapping import MODULES, PKG_RULES, PREFIX_RULES, TEXT_REPL

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
BASE_PKG = "com.example.mvp"
APP = os.path.join(ROOT, "mvp-app")
SRC_MAIN = os.path.join(APP, "src", "main", "java")
SRC_TEST = os.path.join(APP, "src", "test", "java")
PKG_RE = re.compile(r"^package\s+([\w.]+)\s*;", re.M)
CLASS_RE = re.compile(r"(?:public\s+|final\s+|abstract\s+|sealed\s+|non-sealed\s+)*(?:class|interface|enum|record|@interface)\s+([A-Za-z_$][A-Za-z0-9_$]*)")
IMPORT_RE = re.compile(r"^import\s+(?:static\s+)?([\w.]+)\s*;", re.M)


def scan(base):
    """→ [(pkg, cls, path)]，pkg 为相对 BASE_PKG 的包名（根包为 <root>）"""
    out = []
    for dp, dn, fn in os.walk(base):
        for f in fn:
            if not f.endswith(".java"):
                continue
            path = os.path.join(dp, f)
            txt = io.open(path, encoding="utf-8").read()
            m = PKG_RE.search(txt)
            pkg = m.group(1) if m else "<root>"
            rel = pkg[len(BASE_PKG) + 1:].strip(".") if pkg.startswith(BASE_PKG) else pkg
            if not rel:
                rel = "<root>"
            cm = CLASS_RE.search(txt)
            cls = cm.group(1) if cm else f[:-5]
            out.append((rel, cls, path))
    return out


def resolve_main(pkg, cls):
    """→ (模块, 目标包)。★ 目标包 = 当前包（包名已在批次 1 按领域簇改好）。"""
    if pkg in PKG_RULES:
        return (PKG_RULES[pkg], "com.example.mvp." + pkg)
    for pfx, mod in PREFIX_RULES:
        if pkg.startswith(pfx):
            return (mod, "com.example.mvp." + pkg)
    raise KeyError("main 未映射: %s.%s" % (pkg, cls))


def resolve_test(pkg, cls, main_index):
    """测试类跟着它测的主类走（同模块、同包）。"""
    base = cls[:-4] if cls.endswith("Test") else cls
    hits = [k for k in main_index if k[1] == base]
    if len(hits) == 1:
        return resolve_main(*hits[0])
    try:
        mod, tp = resolve_main(pkg, cls)
        return (mod, tp)
    except KeyError:
        return None


def module_graph(main_files):
    index = {(p, c): path for p, c, path in main_files}
    by_class = {}
    for p, c, path in main_files:
        by_class.setdefault(c, []).append((p, path))
    edges = {}
    unmapped = []
    for p, c, path in main_files:
        mod, _ = resolve_main(p, c)
        txt = io.open(path, encoding="utf-8").read()
        for imp in IMPORT_RE.findall(txt):
            if not imp.startswith(BASE_PKG + "."):
                continue
            parts = imp.split(".")
            if len(parts) < 4:
                continue
            cls = parts[-1]
            owner = None
            for pp, ppth in by_class.get(cls, []):
                if imp == BASE_PKG + "." + pp + "." + cls or (pp == parts[-2] and imp == BASE_PKG + "." + pp + "." + cls):
                    owner = (pp, cls)
                    break
            if owner is None:
                continue
            dep, _ = resolve_main(*owner)
            if dep == mod:
                continue
            edges.setdefault(mod, set()).add(dep)
    return edges


def find_cycle(edges):
    color = {}
    stack = []
    def dfs(n):
        color[n] = 1
        stack.append(n)
        for m in sorted(edges.get(n, ())):
            if color.get(m) == 1:
                return stack[stack.index(m):] + [m]
            if color.get(m, 0) == 0:
                r = dfs(m)
                if r:
                    return r
        color[n] = 2
        stack.pop()
        return None
    for n in sorted(edges):
        if color.get(n, 0) == 0:
            r = dfs(n)
            if r:
                return r
    return None


def cmd_check():
    main_files = scan(SRC_MAIN if os.path.isdir(SRC_MAIN) else os.path.join(APP, "src", "main", "java"))
    test_files = scan(SRC_TEST if os.path.isdir(SRC_TEST) else os.path.join(APP, "src", "test", "java"))
    main_index = {(p, c) for p, c, _ in main_files}
    missing = []
    for p, c, _ in main_files:
        try:
            resolve_main(p, c)
        except KeyError:
            missing.append("main %s.%s" % (p, c))
    tmissing = []
    for p, c, _ in test_files:
        if resolve_test(p, c, main_index) is None:
            tmissing.append("%s.%s" % (p, c))
    edges = module_graph(main_files)
    print("=== 模块依赖边 ===")
    for m in sorted(edges):
        print("  %-14s → %s" % (m, ", ".join(sorted(edges[m]))))
    cyc = find_cycle(edges)
    print("\n=== 环检测 ===")
    print("  ★ 有环: " + " → ".join(cyc) if cyc else "  ✔ 无环")
    print("\n=== 模块体量（类数 / 行数） ===")
    stat = {}
    for p, c, path in main_files:
        mod, _ = resolve_main(p, c)
        n, l = stat.get(mod, (0, 0))
        stat[mod] = (n + 1, l + sum(1 for _ in io.open(path, encoding="utf-8", errors="ignore")))
    tstat = {}
    for p, c, path in test_files:
        r = resolve_test(p, c, main_index)
        if r is None:
            continue
        n, l = tstat.get(r[0], (0, 0))
        tstat[r[0]] = (n + 1, l + sum(1 for _ in io.open(path, encoding="utf-8", errors="ignore")))
    for m in MODULES:
        print("  %-14s main %3d 类 %6d 行 | test %3d 类 %6d 行" % (m, stat.get(m,(0,0))[0], stat.get(m,(0,0))[1], tstat.get(m,(0,0))[0], tstat.get(m,(0,0))[1]))
    if missing:
        print("\n⚠️ main 未映射 (%d):" % len(missing))
        for x in missing: print("   ", x)
    if tmissing:
        print("\n⚠️ test 未映射 (%d):" % len(tmissing))
        for x in tmissing: print("   ", x)
    return 0 if (not missing and not tmissing and not cyc) else 1


def cmd_plan():
    main_files = scan(SRC_MAIN if os.path.isdir(SRC_MAIN) else os.path.join(APP, "src", "main", "java"))
    test_files = scan(SRC_TEST if os.path.isdir(SRC_TEST) else os.path.join(APP, "src", "test", "java"))
    main_index = {(p, c) for p, c, _ in main_files}
    buckets = {}
    for p, c, path in main_files:
        mod, tp = resolve_main(p, c)
        buckets.setdefault(mod, []).append((c, p, tp))
    for mod in MODULES:
        items = buckets.get(mod, [])
        print("\n### %s（%d 类）" % (mod, len(items)))
        for c, p, tp in sorted(items, key=lambda x: x[1]):
            flag = "" if tp == "com.example.mvp." + p else "  ⇒ " + tp
            print("   %-14s %-42s%s" % (p, c, flag))


def cmd_rename():
    main_files = scan(SRC_MAIN)
    test_files = scan(SRC_TEST)
    main_index = {(p, c) for p, c, _ in main_files}
    fqn = {}
    for p, c, path in main_files:
        mod, tp = resolve_main(p, c)
        old = BASE_PKG + "." + p + "." + c if p != "<root>" else BASE_PKG + "." + c
        new = tp + "." + c
        if old != new:
            fqn[old] = new
    tfqn = {}
    for p, c, path in test_files:
        r = resolve_test(p, c, main_index)
        if r is None:
            continue
        mod, tp = r
        old = BASE_PKG + "." + p + "." + c if p != "<root>" else BASE_PKG + "." + c
        new = tp + "." + c
        if old != new:
            tfqn[old] = new
    # 1) 改包声明 + 搬文件（同包名改包名时文件路径也要动）
    for pkg, cls, path in main_files:
        mod, tp = resolve_main(pkg, cls)
        if tp == "com.example.mvp." + pkg:
            continue
        txt = io.open(path, encoding="utf-8").read()
        txt = PKG_RE.sub("package %s;" % tp, txt, count=1)
        newdir = os.path.join(SRC_MAIN, tp.replace(".", os.sep))
        os.makedirs(newdir, exist_ok=True)
        newpath = os.path.join(newdir, cls + ".java")
        io.open(newpath, "w", encoding="utf-8", newline="").write(txt)
        os.remove(path)
    for pkg, cls, path in test_files:
        r = resolve_test(pkg, cls, main_index)
        if r is None:
            continue
        mod, tp = r
        if tp == "com.example.mvp." + pkg:
            continue
        txt = io.open(path, encoding="utf-8").read()
        txt = PKG_RE.sub("package %s;" % tp, txt, count=1)
        newdir = os.path.join(SRC_TEST, tp.replace(".", os.sep))
        os.makedirs(newdir, exist_ok=True)
        newpath = os.path.join(newdir, cls + ".java")
        io.open(newpath, "w", encoding="utf-8", newline="").write(txt)
        os.remove(path)
    # 2) 全仓替换 FQN
    repl = dict(fqn)
    repl.update(tfqn)
    targets = []
    for dp, dn, fn in os.walk(ROOT):
        if any(seg in dp for seg in (".git", "node_modules", "target", "logs")):
            continue
        for f in fn:
            if f.endswith(".java"):
                targets.append(os.path.join(dp, f))
    changed = 0
    for path in targets:
        txt = io.open(path, encoding="utf-8").read()
        orig = txt
        for old in sorted(repl, key=len, reverse=True):
            if old in txt:
                txt = txt.replace(old, repl[old])
        for a, b in TEXT_REPL:
            txt = txt.replace(a, b)
        if txt != orig:
            io.open(path, "w", encoding="utf-8", newline="").write(txt)
            changed += 1
    print("改名完成：%d 个文件被改写（main 重命名 %d，test 重命名 %d）" % (changed, len(fqn), len(tfqn)))


def cmd_move(module):
    app_main = os.path.join(APP, "src", "main", "java")
    app_test = os.path.join(APP, "src", "test", "java")
    main_files = scan(app_main)
    test_files = scan(app_test)
    main_index = {(p, c) for p, c, _ in main_files}
    moved = 0
    for pkg, cls, path in main_files:
        mod, tp = resolve_main(pkg, cls)
        if mod != module:
            continue
        dest_dir = os.path.join(ROOT, module, "src", "main", "java", tp.replace(".", os.sep))
        os.makedirs(dest_dir, exist_ok=True)
        shutil.move(path, os.path.join(dest_dir, cls + ".java"))
        moved += 1
    for pkg, cls, path in test_files:
        r = resolve_test(pkg, cls, main_index)
        if r is None or r[0] != module:
            continue
        tp = r[1]
        dest_dir = os.path.join(ROOT, module, "src", "test", "java", tp.replace(".", os.sep))
        os.makedirs(dest_dir, exist_ok=True)
        shutil.move(path, os.path.join(dest_dir, cls + ".java"))
        moved += 1
    # 清理空目录（多趟：先删叶子，再删上层）
    for base in (app_main, app_test):
        for _ in range(6):
            removed = False
            for dp, dn, fn in os.walk(base, topdown=False):
                if not dn and not fn:
                    try:
                        os.rmdir(dp)
                        removed = True
                    except OSError:
                        pass
            if not removed:
                break
    print("已搬迁 %d 个文件到 %s" % (moved, module))


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else "check"
    if cmd == "check":
        sys.exit(cmd_check())
    elif cmd == "plan":
        cmd_plan()
    elif cmd == "rename":
        cmd_rename()
    elif cmd == "move":
        cmd_move(sys.argv[2])
    else:
        print("未知命令: " + cmd)
        sys.exit(2)
