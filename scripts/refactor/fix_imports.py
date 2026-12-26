# -*- coding: utf-8 -*-
"""按编译错误自动补 import（拆包后同包隐式引用失效）。

用法：
    python scripts/refactor/fix_imports.py          # 跑一轮：编译 → 收集缺失符号 → 补 import

★ 为什么需要它：拆包前 {@code OrderService} 与 {@code InvoiceService} 同在
  {@code com.example.mvp.service} ⇒ 同包引用不需要 import；拆到
  {@code business.order} / {@code business.invoice} 之后，隐式引用就没了。
  ⇒ 编译器能精确指出每一个缺失的符号，这里把它变成自动补 import。
"""
import io, os, re, subprocess, sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
SRC_DIRS = []
for _mod in ("mvp-core", "mvp-identity", "mvp-knowledge", "mvp-business",
             "mvp-agent", "mvp-admin", "mvp-app"):
    SRC_DIRS.append(os.path.join(ROOT, _mod, "src", "main", "java"))
    SRC_DIRS.append(os.path.join(ROOT, _mod, "src", "test", "java"))
BASE = "com.example.mvp"
PKG_RE = re.compile(r"^package\s+([\w.]+)\s*;", re.M)
IMPORT_RE = re.compile(r"^import\s+(?:static\s+)?([\w.]+)\s*;", re.M)


def index_classes():
    """简单名 → 包路径（项目内的类）。"""
    index = {}
    for base in SRC_DIRS:
        for dp, dn, fn in os.walk(base):
            for f in fn:
                if not f.endswith(".java"):
                    continue
                p = os.path.join(dp, f)
                txt = io.open(p, encoding="utf-8").read()
                m = PKG_RE.search(txt)
                pkg = m.group(1) if m else BASE
                name = f[:-5]
                index.setdefault(name, []).append((pkg, p))
    return index


def add_import(path, fqn):
    txt = io.open(path, encoding="utf-8").read()
    imports = list(IMPORT_RE.finditer(txt))
    if not imports:
        m = PKG_RE.search(txt)
        pos = m.end() if m else 0
        txt = txt[:pos] + "\n\nimport " + fqn + ";" + txt[pos:]
        io.open(path, "w", encoding="utf-8", newline="").write(txt)
        return True
    line = "import " + fqn + ";"
    if line in txt:
        return False
    # 插到同前缀 import 里字典序正确的位置
    target = None
    for m in imports:
        if m.group(1) > fqn and m.group(1).startswith(BASE):
            target = m.start()
            break
    if target is None:
        last = imports[-1]
        target = last.end()
        txt = txt[:target] + "\n" + line + txt[target:]
    else:
        txt = txt[:target] + line + "\n" + txt[target:]
    io.open(path, "w", encoding="utf-8", newline="").write(txt)
    return True


def main():
    env = dict(os.environ)
    env["JAVA_HOME"] = env.get("JAVA_HOME", r"D:\Program Files\JAVA\jdk-21")
    maven_bin = r"D:\Program Files\JAVA\apache-maven-3.9.11\bin"
    env["PATH"] = env["JAVA_HOME"] + r"\bin;" + maven_bin + ";" + env.get("PATH", "")
    mvn = os.path.join(maven_bin, "mvn.cmd") if os.path.isfile(os.path.join(maven_bin, "mvn.cmd")) else "mvn"
    proc = subprocess.run([mvn, "-B", "-o", "-q", "test-compile", "-Djacoco.skip=true"],
                          cwd=ROOT, env=env, capture_output=True)
    # ★ Windows 控制台默认 GBK ⇒ 按 GBK 解码（UTF-8 会变乱码，正则就匹配不上了）
    def decode(raw):
        for enc in ("utf-8", "gbk"):
            try:
                return raw.decode(enc)
            except UnicodeDecodeError:
                continue
        return raw.decode("utf-8", errors="replace")
    out = decode(proc.stdout or b"") + "\n" + decode(proc.stderr or b"")
    if proc.returncode == 0:
        print("编译通过，无需补 import")
        return 0
    if os.environ.get("FIX_DEBUG"):
        print("returncode:", proc.returncode)
        print(out[:3000])
        return 0
    index = index_classes()
    pairs = []
    lines = out.splitlines()
    # ★ 与语言无关的解析：报错行形如 "[ERROR] <path>.java:[行,列] <消息>"，
    #   下一行形如 "[ERROR]   <标签>:   <种类> <符号名>"。
    for i, line in enumerate(lines):
        m = re.search(r"\[ERROR\] (.+\.java):\[\d+,\d+\]", line)
        if not m:
            continue
        path = m.group(1).strip()
        # 另一种形态：「程序包X不存在」—— X 直接写在报错行里
        pm = re.search(r"\u7a0b\u5e8f\u5305(\w+)\u4e0d\u5b58\u5728", line)
        if pm:
            pairs.append((path, pm.group(1)))
            continue
        for j in range(i + 1, min(i + 4, len(lines))):
            sm = re.match(r"\s*\[ERROR\]\s+\S+:\s+\S+\s+(\w+)\s*$", lines[j])
            if sm:
                symbol = sm.group(1)
                if "." not in symbol:      # 位置行是全限定名，跳过
                    pairs.append((path, symbol))
                break
    fixed = 0
    for path, symbol in pairs:
        path = path.replace("/", os.sep)
        # ★ Maven 输出的是 "/E:/Program Files/..."（多一个前导斜杠）⇒ 要剥掉
        if path.startswith(os.sep) and len(path) > 2 and path[2] == ":":
            path = path[1:]
        if not os.path.isfile(path):
            continue
        candidates = index.get(symbol)
        if not candidates:
            print("  ？ 找不到类定义：%s（%s）" % (symbol, path))
            continue
        pkg = candidates[0][0]
        own = PKG_RE.search(io.open(path, encoding="utf-8").read())
        own_pkg = own.group(1) if own else BASE
        if pkg == own_pkg:
            continue
        if add_import(path, pkg + "." + symbol):
            print("  + %s  ←  %s" % (os.path.basename(path), pkg + "." + symbol))
            fixed += 1
    print("本轮补了 %d 个 import" % fixed)
    return 0 if fixed else 1


if __name__ == "__main__":
    sys.exit(main())
