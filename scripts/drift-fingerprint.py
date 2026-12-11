# project : hzpt-ridecode
# file    : scripts/drift-fingerprint.py
# created : 2026-12-10
# status  : active
# purpose : 「版本自愈」的离线定位器 —— 用**结构指纹**（不是混淆名）在目标 App 的源码/反编译产物里
#           找出本模块各个挂钩点在这一版里的类名/方法名，输出可直接抄进 TargetTable.java 的条目。
# input   : jadx 反编译输出目录（推荐），或用 --from-apk 现场反编译一个 APK
# output  : 控制台报告 + 可选的 TargetTable 片段（--table）
# depends : python3；--from-apk 时还需要 C:\Tools\Lsposed\decompiler\jadx\bin\jadx.bat
# usage   :
#   python scripts\drift-fingerprint.py cache\jadx-313
#   python scripts\drift-fingerprint.py --from-apk cache\origin-3.5.13.apk --out cache\jadx-313
#
# 指纹设计（与混淆名无关，只依赖「实现形态」与「不参与混淆的字符串/包名」）：
#   G  T1-G   : 类里出现 background_time + show_splash_interval_time（3.5.13 经由常量类引用，
#               所以脚本会把常量字段的值也算进去），且有零参 void 方法
#   L  login  : 类里有 boolean d()，且有静态零参工厂返回自身，另有 onProfileSignOff（退出登录）
#   A  T1-A   : 稳定类（CarYardsActivity / PayBusCodeActivity / BusCodeFragment）上的
#               onEventMainThread(X) —— 只有参数类型 X 会随版本变
#   B  T1-B   : AYardPassFragment$d#onError(cn.yimatong.bean.Req) —— SDK 包名不混淆，跨版本稳定
#   P  probe  : SplashActivity#onCreate(Bundle) —— launcher 页，稳定

import os
import re
import subprocess
import sys

JADX = r"C:\Tools\Lsposed\decompiler\jadx\bin\jadx.bat"

# T1-A 的宿主类名跨版本稳定（不在混淆范围），只有事件参数类型会变
A_HOSTS = [
    "com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity",
    "com.dtchuxing.buscode.ui.PayBusCodeActivity",
    "com.dtchuxing.dt_car_yard.ui.yard.widget.buscode.BusCodeFragment",
]

CONST_RE = re.compile(r'static\s+final\s+String\s+(\w+)\s*=\s*"([^"]+)"')
CLASS_RE = re.compile(r"(?m)^\s*(?:public\s+|final\s+|abstract\s+)*class\s+(\w+)")
PKG_RE = re.compile(r"(?m)^package\s+([\w.]+);")
METHOD_RE = re.compile(r"(?m)^\s*(?:public|protected|private)?\s*(?:static\s+)?"
                       r"(?:final\s+)?([\w.<>\[\],\s]+?)\s+(\w+)\s*\(([^)]*)\)")


def die(msg, code=2):
    print(msg)
    sys.exit(code)


def ensure_sources(path, apk_out):
    """返回 jadx 输出目录；必要时先用 jadx 反编译。"""
    if os.path.isdir(path):
        return path
    if not apk_out:
        die("用法：drift-fingerprint.py <jadx-output-dir> 或 --from-apk <apk> --out <dir>")
    if not os.path.exists(JADX):
        die("找不到 jadx：%s（可在 docs/04-tool-library.md 里查路径）" % JADX)
    print("反编译 %s → %s（首次可能要几分钟）…" % (path, apk_out))
    subprocess.check_call([JADX, "-d", apk_out, "--no-res", path])
    return apk_out


def load(dirpath):
    """读所有 .java：返回 [(fqcn, pkg, text)]"""
    out = []
    for root, _dirs, files in os.walk(dirpath):
        for fn in files:
            if not fn.endswith(".java"):
                continue
            p = os.path.join(root, fn)
            try:
                with open(p, "r", encoding="utf-8", errors="replace") as f:
                    text = f.read()
            except OSError:
                continue
            m = CLASS_RE.search(text)
            pkg = PKG_RE.search(text)
            name = m.group(1) if m else fn[:-5]
            out.append(((pkg.group(1) + "." + name) if pkg else name,
                        pkg.group(1) if pkg else "", text))
    return out


def find_constants(sources):
    """常量字段 → 值，以及「引用常量的类」反查。返回 {value: [(class, field)]}"""
    const_of = {}
    for fqcn, _pkg, text in sources:
        for field, value in CONST_RE.findall(text):
            const_of["%s.%s" % (fqcn.split(".")[-1], field)] = value
            const_of.setdefault("__fields__", {})
    reverse = {}
    for fqcn, _pkg, text in sources:
        for field, value in CONST_RE.findall(text):
            reverse.setdefault(value, []).append((fqcn, field))
    return const_of, reverse


def class_uses_constant(text, owner_simple, field):
    return re.search(r"\b%s\.%s\b" % (re.escape(owner_simple), re.escape(field)), text) is not None


def report(sources):
    hits = {}
    _consts, reverse = find_constants(sources)

    def evidence_values(fqcn, text):
        """类实际用到的『常量字符串』集合：直接字面量 + 引用到的 static final String 常量值。"""
        vals = set(re.findall(r'"([^"]+)"', text))
        for value, owners in reverse.items():
            for owner, field in owners:
                if class_uses_constant(text, owner.split(".")[-1], field):
                    vals.add(value)
        return vals

    # ---------------- G ----------------
    print("\n[G] T1-G 后台超时重启（指纹：background_time + show_splash_interval_time + 零参 void 方法）")
    g_cands = []
    for fqcn, pkg, text in sources:
        if "SplashManager" not in text and "background_time" not in text:
            continue
        vals = evidence_values(fqcn, text)
        if "background_time" in vals and "show_splash_interval_time" in vals:
            voids = [m.group(2) for m in METHOD_RE.finditer(text)
                     if m.group(1).strip() in ("void",) and not m.group(3).strip()]
            g_cands.append((fqcn, sorted(set(voids))))
    # 常量类也会命中（它只是持有这两个字符串）；真正的目标得有零参 void 方法
    g_cands.sort(key=lambda x: (0 if x[1] else 1, len(x[0])))
    for fqcn, voids in g_cands:
        hits.setdefault("G", []).append({"class": fqcn, "methods": voids})
        print("    类 : %s" % fqcn)
        print("    零参 void 方法: %s" % (", ".join(voids) or "（无 → 大概率只是常量持有类）"))

    # ---------------- L ----------------
    print("\n[L] 登录门（指纹：boolean d() + 静态工厂返回自身 + onProfileSignOff）")
    for fqcn, pkg, text in sources:
        if "onProfileSignOff" not in text:
            continue
        simple = fqcn.split(".")[-1]
        has_d = re.search(r"boolean\s+d\s*\(\s*\)", text) is not None
        has_factory = re.search(r"static\s+%s\s+\w+\s*\(\s*\)" % re.escape(simple), text) is not None
        if has_d and has_factory:
            hits.setdefault("L", []).append({"class": fqcn})
            print("    类 : %s（d()Z + 工厂 + 退出登录同在）" % fqcn)

    # ---------------- A ----------------
    print("\n[A] T1-A 过期事件出口（宿主类名稳定，只有参数类型会变）")
    for host in A_HOSTS:
        for fqcn, pkg, text in sources:
            if fqcn != host and not fqcn.endswith("." + host.split(".")[-1]):
                continue
            imports = dict((imp.split(".")[-1], imp)
                           for imp in re.findall(r"(?m)^import\s+([\w.]+);", text))
            for m in re.finditer(r"onEventMainThread\s*\(\s*([\w.]+)\s+\w+\s*\)", text):
                ptype = imports.get(m.group(1), m.group(1))
                hits.setdefault("A", []).append({"class": fqcn, "param": ptype})
                print("    %s#onEventMainThread(%s)" % (fqcn, ptype))

    # ---------------- B ----------------
    print("\n[B] T1-B 1006 生产点（SDK 包名不混淆）")
    for fqcn, pkg, text in sources:
        if "AYardPassFragment" in fqcn and re.search(r"onError\s*\(\s*cn\.yimatong\.bean\.Req", text):
            hits.setdefault("B", []).append({"class": fqcn, "method": "onError"})
            print("    类 : %s#onError(cn.yimatong.bean.Req)" % fqcn)

    # ---------------- P ----------------
    print("\n[P] 链路探针（SplashActivity，稳定）")
    for fqcn, pkg, text in sources:
        if fqcn.endswith(".SplashActivity") and "onCreate" in text:
            hits["P"] = {"class": fqcn}
            print("    类 : %s" % fqcn)
    return hits


def main():
    args = sys.argv[1:]
    if not args:
        die("用法：drift-fingerprint.py <jadx-output-dir> [--table]\n"
            "      drift-fingerprint.py --from-apk <apk> --out <jadx-dir> [--table]")
    try:
        sys.stdout.reconfigure(encoding="utf-8")
    except Exception:                             # noqa: BLE001
        pass
    path, out, table = None, None, "--table" in args
    i = 0
    while i < len(args):
        if args[i] == "--from-apk":
            path = args[i + 1]
            i += 2
        elif args[i] == "--out":
            out = args[i + 1]
            i += 2
        elif args[i] == "--table":
            i += 1
        else:
            path = args[i]
            i += 1
    src_dir = ensure_sources(path, out)
    sources = load(src_dir)
    print("读取 %d 个 java 文件（%s）" % (len(sources), src_dir))
    hits = report(sources)

    if table:
        print("\n--- 可抄进 TargetTable.java 的条目 ---")
        g = (hits.get("G") or [{}])[0].get("class", "?")
        l = (hits.get("L") or [{}])[0].get("class", "?")
        print('G     = "%s"   // 方法：%s' % (g, ",".join((hits.get("G") or [{}])[0].get("methods", []))))
        print('LOGIN = "%s"' % l)
        for a in hits.get("A", []):
            print('A.param(%s) = %s' % (a["class"].split(".")[-1], a["param"]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
