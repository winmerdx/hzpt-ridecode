#!/usr/bin/env python3
"""
project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
purpose : 构建后自检。把「我以为」变成「机器证明」。
input   : output/HZPT-RideCodeFix-*.apk（可传路径；默认取最新一个）
output  : 逐项 PASS/FAIL 报告；任何一项失败 exit 1
usage   : python scripts/verify.py [apk_path]

检查项（对应需求里的每一条）：
  1  aapt2 dump badging：包名 / versionCode / versionName / minSdk / targetSdk
  2  APK 内必须存在：classes.dex、assets/xposed_init、META-INF/xposed/module.prop、
     META-INF/xposed/java_init.list、META-INF/xposed/scope.list（且不得出现在 assets/META-INF 下）
  3  classes.dex **不定义** de/robv/android/xposed/* 与 io/github/libxposed/* 的任何类
     —— 这是「Xposed API 只 compileOnly、没打进 APK」的机器化证明。
     （注意：引用这些类型是正常的，LegacyEntry/ModernEntry 必须引用；判据是 ClassDef 而不是 TypeId。）
  4  本次新增的字符串字面量确实进了 dex（弹窗标题、TAG、prefs 名、目标包名、
     以及 v1.1.0 的真实挂钩点：onEventMainThread / 1006 / CarYardsActivity …）
  5  描述符内容逐字正确（module.prop 的 API 等级、两个入口类名）
  6  文件清单与大小
  7  版本自洽：badging 的 versionName/versionCode 与 scripts/build.py 的 MODULE_VERSION 一致
     （防止「改了代码没改版本号」或「改了版本号没重建」这类静默漂移）
  8  v1.7.0/v1.8.1 的反向断言：目标表 = 6 项；T2-C/T2-D/T2-F/T3-E 四条已删层在 dex 与源码里
     都不许留痕（层号 / 条目 id / ENABLE_* / KIND_E_BLANK_HOME / 诊断告警文案）
  9  v1.8.0 反向断言：T1-C 会话自愈整层删除 —— SessionRefresh 类、TC_CHECKS、ENABLE_TC、
     autoRecoverEnabled、saveKey / session refresh / 自愈链路 等字样在 dex 与源码里都不许留痕
 10  v1.0.0（对外正式版）：面板精简后的五行标题（框架版本/API 版本/目标版本/模块版本）、
      第三个开关 bgRestartToastEnabled 与其文案、重新扫描「面板不关 + 关闭回调刷新」，
      以及反向断言：`blockBgRestartEnabled` 这个「能关掉核心能力」的键必须彻底消失

依赖：只依赖标准库 + aapt2（走 %LSPOSED_TOOLS%）。dex 用内建解析器读，不依赖 dexdump。
"""
import os
import re
import struct
import subprocess
import sys
import zipfile

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(BASE, "output")
CACHE = os.path.join(BASE, "cache")

FAILS = []
CHECKS = 0


def ok(msg, extra=""):
    global CHECKS
    CHECKS += 1
    print("  [PASS] %s%s" % (msg, ("  · " + extra) if extra else ""))


def fail(msg, extra=""):
    global CHECKS
    CHECKS += 1
    FAILS.append(msg)
    print("  [FAIL] %s%s" % (msg, ("  · " + extra) if extra else ""))


def section(title):
    print("\n== %s ==" % title)


# ------------------------------------------------------------------ dex 解析

def _uleb128(data, p):
    result = 0
    shift = 0
    while True:
        b = data[p]
        p += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            break
        shift += 7
    return result, p


def _mutf8(data, p):
    out = bytearray()
    while True:
        b = data[p]
        if b == 0:
            break
        out.append(b)
        p += 1
    return out.decode("utf-8", "replace")


def parse_dex(data):
    """
    极简 dex 读取器：只需要 string_ids / type_ids / class_defs。
    返回 (strings, type_descriptors, class_descriptors)
    """
    if data[:4] != b"dex\n":
        raise ValueError("不是 dex 文件（magic=%r）" % data[:4])
    u4 = lambda off: struct.unpack_from("<I", data, off)[0]
    strings = []
    sid_size, sid_off = u4(0x38), u4(0x3C)
    for i in range(sid_size):
        p = u4(sid_off + i * 4)
        _, p = _uleb128(data, p)
        strings.append(_mutf8(data, p))
    tid_size, tid_off = u4(0x40), u4(0x44)
    types = [strings[u4(tid_off + i * 4)] for i in range(tid_size)]
    cd_size, cd_off = u4(0x60), u4(0x64)
    classes = [types[u4(cd_off + i * 32)] for i in range(cd_size)]
    return strings, types, classes


def desc_to_name(desc):
    """Lcom/x/Y; → com.x.Y（点号形式，和 Java 里的写法一致，便于断言与打印）"""
    if desc.startswith("L") and desc.endswith(";"):
        return desc[1:-1].replace("/", ".")
    return desc


# ------------------------------------------------------------------ 工具

def run_to_file(cmd, path):
    with open(path, "wb") as f:
        p = subprocess.run(cmd, stdout=f, stderr=subprocess.STDOUT)
    with open(path, "r", encoding="utf-8", errors="replace") as f:
        return p.returncode, f.read()


def tools_root():
    root = os.environ.get("LSPOSED_TOOLS")
    if not root:
        root = os.path.join(BASE, "tools")
    return root


def find_aapt2():
    a = os.environ.get("AAPT2")
    if a and os.path.isfile(a):
        return a
    cand = os.path.join(tools_root(), "android", "build-tools", "android-14", "aapt2.exe")
    return cand if os.path.isfile(cand) else None


def newest_apk():
    if not os.path.isdir(OUT):
        return None
    apks = [os.path.join(OUT, f) for f in os.listdir(OUT) if f.endswith(".apk")]
    if not apks:
        return None
    apks.sort(key=lambda p: os.path.getmtime(p))
    return apks[-1]


def expected_version():
    """从 scripts/build.py 读版本号（唯一来源），用于自洽断言。"""
    try:
        path = os.path.join(BASE, "scripts", "build.py")
        with open(path, "r", encoding="utf-8") as f:
            txt = f.read()
        v = re.search(r'MODULE_VERSION\s*=\s*"([^"]+)"', txt)
        c = re.search(r'MODULE_VERSION_CODE\s*=\s*"([^"]+)"', txt)
        if v and c:
            return v.group(1), c.group(1)
    except Exception:                            # noqa: BLE001
        pass
    return None, None


# ------------------------------------------------------------------ 主流程

def main():
    apk = sys.argv[1] if len(sys.argv) > 1 else newest_apk()
    if not apk or not os.path.isfile(apk):
        print("ERROR: 找不到 APK。先跑 scripts/build.ps1。")
        return 2

    print("=== hzpt-ridecode verify ===")
    print("apk : %s" % apk)
    print("size: %d bytes" % os.path.getsize(apk))

    # ---------------------------------------------------------- 1) badging
    section("1) aapt2 dump badging")
    aapt2 = find_aapt2()
    badging = ""
    if not aapt2:
        fail("找不到 aapt2（AAPT2 环境变量或 %LSPOSED_TOOLS%/android/build-tools/android-14）")
    else:
        tmp = os.path.join(CACHE, "_badging.txt")
        os.makedirs(os.path.dirname(tmp), exist_ok=True)
        _rc, badging = run_to_file([aapt2, "dump", "badging", apk], tmp)
        m = re.search(r"package: name='([^']*)' versionCode='([^']*)' versionName='([^']*)'", badging)
        if not m:
            fail("badging 里没有 package 行")
        else:
            pkg, vcode, vname = m.group(1), m.group(2), m.group(3)
            print("      package=%s versionCode=%s versionName=%s" % (pkg, vcode, vname))
            if pkg == "io.github.winmerdx.ridecode":
                ok("包名正确", pkg)
            else:
                fail("包名不是 io.github.winmerdx.ridecode", pkg)
            if vname and vcode:
                ok("版本号已注入", "%s (%s)" % (vname, vcode))
            else:
                fail("versionName/versionCode 缺失")

            # 版本自洽：badging 必须等于 scripts/build.py 的 MODULE_VERSION/CODE，
            # 且产物文件名要带这个版本号（防止「改代码没改版本」或「改了版本没重建」）。
            exp_name, exp_code = expected_version()
            if exp_name:
                if vname == exp_name and vcode == exp_code:
                    ok("版本号与 scripts/build.py 自洽", "%s (%s)" % (exp_name, exp_code))
                else:
                    fail("badging 版本与 build.py 不一致",
                         "apk=%s(%s) vs build.py=%s(%s)" % (vname, vcode, exp_name, exp_code))
                base = os.path.basename(apk)
                if exp_name in base:
                    ok("产物文件名含当前版本号", base)
                else:
                    fail("产物文件名不含当前版本号", base)
            else:
                fail("读不到 scripts/build.py 的 MODULE_VERSION（版本自洽没法证明）")

        m = re.search(r"sdkVersion:'(\d+)'", badging)
        if m and m.group(1) == "23":
            ok("minSdk=23", m.group(1))
        else:
            fail("minSdk 不是 23", m.group(1) if m else "缺失")

        m = re.search(r"targetSdkVersion:'(\d+)'", badging)
        if m and m.group(1) == "33":
            ok("targetSdk=33", m.group(1))
        else:
            fail("targetSdk 不是 33", m.group(1) if m else "缺失")

        if "launchable-activity" in badging:
            fail("APK 里有 launcher activity（本模块刻意不提供界面）")
        else:
            ok("无 launcher activity（模块无界面，符合设计）")

    # ---------------------------------------------------------- 2) 条目清单
    section("2) APK 条目")
    zf = zipfile.ZipFile(apk)
    names = set(zf.namelist())
    infos = {i.filename: i for i in zf.infolist()}

    for required in ("classes.dex", "assets/xposed_init",
                     "META-INF/xposed/module.prop", "META-INF/xposed/java_init.list",
                     # v1.1.1：作用域静态声明，必须和另外两个描述符同在 APK 根
                     "META-INF/xposed/scope.list"):
        if required in names:
            ok("存在 %s" % required, "%d bytes" % infos[required].file_size)
        else:
            fail("缺少 %s" % required)

    for wrong in ("assets/META-INF/xposed/module.prop", "assets/META-INF/xposed/java_init.list",
                  "assets/META-INF/xposed/scope.list"):
        if wrong in names:
            fail("描述符放错位置（必须在 APK 根的 META-INF 下）", wrong)
    if not any(n.startswith("assets/META-INF") for n in names):
        ok("META-INF/xposed 不在 assets 下（位置正确）")

    dexes = sorted(n for n in names if re.match(r"classes\d*\.dex$", n))
    if dexes == ["classes.dex"]:
        ok("单 dex（无 multidex，min-api 23 不需要）")
    else:
        fail("dex 数量异常", ",".join(dexes))

    # 五个密度的启动图标必须都在包里（模块没有 launcher Activity，但图标是模块列表里给人看的）
    icons = sorted(n for n in names if re.match(r"res/mipmap-[a-z]+-v4/ic_launcher\.png$", n))
    want_dens = ("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")
    got_dens = tuple(d for d in want_dens
                     if any(("-v4/ic_launcher.png" in i and d in i) for i in icons))
    if got_dens == want_dens:
        ok("五个 mipmap 图标全在包内（mdpi/hdpi/xhdpi/xxhdpi/xxxhdpi）", "%d 个 png" % len(icons))
    else:
        fail("mipmap 图标缺失", "缺: " + ",".join(d for d in want_dens if d not in got_dens))

    stray = [n for n in names if n.endswith(".class") or n.endswith(".jar")]
    if stray:
        fail("APK 里混入了 .class/.jar（API 可能被打进包）", ",".join(stray[:5]))
    else:
        ok("没有 .class/.jar 残留")

    # ---------------------------------------------------------- 3) dex 类定义
    section("3) classes.dex：Xposed API 未打进包")
    dex_bytes = zf.read("classes.dex")
    try:
        strings, types, classes = parse_dex(dex_bytes)
    except Exception as e:                      # noqa: BLE001
        fail("dex 解析失败: %s" % e)
        strings, types, classes = [], [], []

    if classes:
        names_defined = [desc_to_name(c) for c in classes]
        print("      定义类数=%d 类型引用数=%d 字符串数=%d"
              % (len(names_defined), len(types), len(strings)))

        for prefix, label in (("de.robv.android.xposed.", "legacy de.robv"),
                              ("io.github.libxposed.", "modern libxposed")):
            hit = [c for c in names_defined if c.startswith(prefix)]
            if hit:
                fail("%s 的类被打进 APK 了（必须 compileOnly）" % label, ",".join(hit[:5]))
            else:
                ok("%s 包内类定义数 = 0" % label)

        # 反向对照：这些类型必须被**引用**（否则入口类根本没编译进去）
        for prefix, label in (("Lde/robv/android/xposed/", "legacy API 引用"),
                              ("Lio/github/libxposed/", "modern API 引用")):
            n = len([t for t in set(types) if t.startswith(prefix)])
            if n > 0:
                ok("%s存在（%d 个 TypeId，说明入口类确实针对该 API 编译）" % (label, n))
            else:
                fail("%s为 0（入口类可能没进包）" % label)

        # 我们自己的类必须在
        own = ["io.github.winmerdx.ridecode.LegacyEntry", "io.github.winmerdx.ridecode.ModernEntry",
               "io.github.winmerdx.ridecode.Injector", "io.github.winmerdx.ridecode.HookApi",
               "io.github.winmerdx.ridecode.Hooker", "io.github.winmerdx.ridecode.Targets",
               "io.github.winmerdx.ridecode.ScanReport", "io.github.winmerdx.ridecode.State",
               "io.github.winmerdx.ridecode.Bootstrap",
               "io.github.winmerdx.ridecode.BuildInfo", "io.github.winmerdx.ridecode.Log",
               # v1.1.0 新增：业务钩子体 + 登录态三级降级
               "io.github.winmerdx.ridecode.HookImpl", "io.github.winmerdx.ridecode.LoginState",
               # v1.1.1 新增：注入结果 Toast（唯一不靠 adb 的即时反馈）
               "io.github.winmerdx.ridecode.Notifier",
               "io.github.winmerdx.ridecode.Notifier$ToastTask",
               # v1.3.0 新增：观测层（流程追踪，只记录不改行为）
               "io.github.winmerdx.ridecode.Trace",
               "io.github.winmerdx.ridecode.Trace$TraceHook",
               # v1.4.0 新增：栈顶 Activity 追踪（T1-G 的唯一输入；WeakReference，只读不改行为）
               "io.github.winmerdx.ridecode.TopActivity",
               "io.github.winmerdx.ridecode.TopActivity$RecordHook",
               "io.github.winmerdx.ridecode.TopActivity$ClearHook",
               # v1.5.0 新增：偏好层 + 可观察扫描流 + 重做的弹窗（ScanPopup 已被替换，见下面反向断言）
               "io.github.winmerdx.ridecode.ModulePrefs",
               "io.github.winmerdx.ridecode.ModulePrefs$Node",
               "io.github.winmerdx.ridecode.ScanRunner",
               "io.github.winmerdx.ridecode.ScanRunner$Summary",
               "io.github.winmerdx.ridecode.ScanRunner$Listener",
               "io.github.winmerdx.ridecode.ScanDialog",
               "io.github.winmerdx.ridecode.ScanDialog$Ui",
               "io.github.winmerdx.ridecode.ScanDialog$Bar",
               "io.github.winmerdx.ridecode.ScanDialog$MaxScroll",
               "io.github.winmerdx.ridecode.ScanDialog$Palette",
               "io.github.winmerdx.ridecode.ScanDialog$ShowTask",
               "io.github.winmerdx.ridecode.ScanDialog$ResumedHook",
               # v1.6.0 新增：设置页入口（钩 initView → 插「模块设置」行）+ 模块设置面板
               #             + 跨进程的「最近扫描」快照
               "io.github.winmerdx.ridecode.ScanHistory",
               "io.github.winmerdx.ridecode.SettingsEntry",
               "io.github.winmerdx.ridecode.SettingsEntry$InitViewHook",
               "io.github.winmerdx.ridecode.SettingsEntry$CreateHook",
               "io.github.winmerdx.ridecode.SettingsEntry$RowClick",
               "io.github.winmerdx.ridecode.SettingsPanel",
               "io.github.winmerdx.ridecode.SettingsPanel$Ui",
               "io.github.winmerdx.ridecode.SettingsPanel$RescanClick",
               "io.github.winmerdx.ridecode.SettingsPanel$CopyClick",
               "io.github.winmerdx.ridecode.SettingsPanel$CloseClick",
               "io.github.winmerdx.ridecode.SettingsPanel$ToggleSwitch",
               "io.github.winmerdx.ridecode.SettingsPanel$DismissListener",
               # v1.0.0：重新扫描改为「面板不关、扫描弹窗叠在上面」，关掉弹窗后回调它刷新
               #         「最近扫描」一行
               "io.github.winmerdx.ridecode.SettingsPanel$RefreshRecent",
               # v1.0.1 版本自愈：版本表（目标 App versionCode → 混淆类名）
               "io.github.winmerdx.ridecode.TargetTable",
               # v1.0.2 运行期自愈：dex 索引器 + 指纹解析器
               "io.github.winmerdx.ridecode.DexIndex",
               "io.github.winmerdx.ridecode.DexIndex$ClassInfo",
               "io.github.winmerdx.ridecode.SelfHeal"]
        missing = [c for c in own if c not in names_defined]
        if missing:
            fail("模块类缺失", ",".join(missing))
        else:
            ok("%d 个模块类全部在包内" % len(own))

        # v1.5.0 反向断言：旧文本弹窗必须**彻底消失**（类、内部类、类型引用都不许留）。
        # 只要还残留，就说明「新弹窗」是叠加出来的旧代码，而不是替换 —— 这是任务 3 的验收点。
        popup_classes = [c for c in names_defined if c.startswith("io.github.winmerdx.ridecode.ScanPopup")]
        popup_types = [t for t in set(types) if t.startswith("Lio/github/winmerdx/ridecode/ScanPopup")]
        if popup_classes or popup_types:
            fail("旧 ScanPopup 仍残留在 dex 里（该类应已被 ScanDialog 完全替换）",
                 ",".join(popup_classes[:5] + popup_types[:5]))
        else:
            ok("旧 ScanPopup 无残留（类定义 0、类型引用 0，已被 ScanDialog 替换）")

    # ---------------------------------------------------------- 4) 字符串抽查
    section("4) 本次新增字符串确实进了 dex")
    if strings:
        def has(sub):
            return any(sub in s for s in strings)

        checks = [
            ("HZPT", "日志 TAG"),
            ("模块未生效", "A/B 全 MISSING 时的醒目提示"),
            ("hzpt_ridecode", "目标 App prefs 文件名"),
            ("com.dtdream.publictransit", "目标包名"),
            ("lastShownStamp", "弹窗戳 key"),
            # ---- v1.1.0：真实挂钩点必须真的进了包（编译成功 ≠ 改动进包）
            ("onEventMainThread", "A 层（含兄弟页）挂钩方法名"),
            ("CarYardsActivity", "A 层目标类（乘车码宿主）"),
            ("AYardPassFragment$d", "B 层目标类（匿名回调，含 \$ 的二进制名）"),
            ("SDKErr1006", "B 层判定字面量"),
            ("1006", "错误码匹配"),
            ("cn.yimatong.bean.Req", "B 层参数类型"),
            ("ib.z", "A 层事件类型"),
            # v1.7.0：这三个类名**不再属于任何业务层**，只作为观测点/登录态反射名存在
            ("mb.h", "追踪点 T.home.C0 的目标类（回首页门面，只观察不拦截）"),
            ("mb.k", "登录态门面（LoginState 反射名 + ENV_PROBES 探针）"),
            ("c.a", "追踪点 T.sdk.checkToken 的目标类（1006 判定点，只观察不改）"),
            ("observed ", "观察优先：每次命中先打 observed 行"),
            ("acting=", "观察行里区分 skip/pass"),
            ("OPTIONAL-MISSING", "兄弟项缺失的显示词"),
            ("DISABLED", "常量关闭项的显示词"),
            ("T1-A", "层号（弹窗一行开头）"),
            ("T1-B", "层号"),
            ("登录态", "弹窗登录态行"),
            ("shared_prefs", "LoginState 第②级 prefs 路径"),
            # ---- v1.1.1：修掉 v1.1.0「注入第一步就抛异常」+ 即时 Toast 反馈
            ("android.content.ContextWrapper", "路径 1 目标类（attachBaseContext 的真正声明处）"),
            ("attachBaseContext", "路径 1 方法名字面量（对 Application 用 getDeclaredMethod 必抛）"),
            ("android.app.Instrumentation", "路径 2 目标类"),
            ("callApplicationOnCreate", "路径 2 方法名（每进程一次，参数即 Application）"),
            ("HZPT 模块已注入", "成功 Toast 文案"),
            ("HZPT 注入失败", "失败 Toast 文案"),
            ("lastScanEmpty", "扫描健康度 prefs key（全未命中 → 每次启动都弹）"),
            # ---- v1.2.0 引入的三个名字。v1.8.0 删掉 T1-C 后它们仍在使用：
            #      现在是 TRACE 观测点（T.sdk.init / T.yard.t3）与 T1-B 的类名后缀，
            #      所以必须仍然作为字符串常量存在于 dex 里。
            ("cn.yimatong.OneCard", "TRACE 点 T.sdk.init 的目标类（Class.forName 名）"),
            ("t3", "TRACE 点 T.yard.t3 的方法名"),
            ("AYardPassFragment", "TRACE 点 / T1-B 的类名后缀（$d 外层类）"),
            # ---- v1.3.0：观测层（TRACE）+ 弹窗健壮性。这些字符串是「观测版真的进包了」的证据。
            ("TRACE:", "观测层统一行前缀（所有追踪行都以它开头）"),
            ("SCAN:", "完整扫描文本的多行日志前缀（弹窗没显示也能读全）"),
            ("mb.h", "T.home.C0 目标类（回首页门面）"),
            ("android.app.Activity", "T.sys.finish / T.sys.onDestroy 目标类（框架级）"),
            ("android.content.Intent", "onNewIntent / getIntent 摘要的参数类型"),
            ("intent extras", "Intent extras 只打 key+类型（不打值）"),
            ("cn.yimatong.bean.apprequest.InitParams", "OneCard#init 的第一个参数类型"),
            ("cn.yimatong.listener.applistener.OnInitListener", "OneCard#init 的第二个参数类型"),
            ("宿主提前销毁", "v1.3.0 弹窗存活校验：宿主提前销毁时的日志"),
            ("未就位", "追踪点缺失时弹窗/日志里的提示词"),
            ("观测点就绪", "观测层安装总账日志"),
            # v1.5.0：既有的两处旧文案已随 ScanPopup 一起删除
            #   （「方法扫描结果 · 模块 …」标题、「我知道了」按钮、「已显示扫描结果弹窗」日志）
            #   由下面的 ScanDialog 新文案断言接替。
            # ---- v1.4.0：T1-G 后台超时重启抑制。这几个字符串是「G 层真的进包了」的证据：
            #      `mb.j` 是反射目标类，`background_time` / `show_splash_interval_time` 是
            #      目标 App 自己用的两个 prefs 键（G 层的证据锚点，本模块只登记不读写）。
            ("T1-G", "层号（弹窗 G 一行）"),
            ("阻断后台超时重启", "G 层标题 + 日志前缀"),
            ("mb.j", "G 层目标类（后台超时重启判定）"),
            # ---- v1.0.1 版本自愈：3.5.13 里同一实现的另一个名字 + 适配状态词
            ("lb.j", "G 层候选类名（3.5.13 的同一个 c()V，docs/16）"),
            ("lb.k", "登录门候选类名（3.5.13 的 lb.k#d()）"),
            ("hb.x", "T1-A 事件参数类型的 3.5.13 版本（版本表 eventParam）"),
            ("未适配", "版本表未命中时的显式状态词（不再假装适配了）"),
            ("别名兜底", "未适配版本的状态后缀"),
            ("adapt=", "扫描摘要行里的适配状态字段"),
            ("〔候选 ", "命中候选名时日志里标注实际用的名字"),
            # ---- v1.0.2 运行期自愈：dex 索引 + 指纹键
            ("onProfileSignOff", "登录门指纹：退出登录调用（lb.k/mb.k 都调它）"),
            ("heal.", "自愈结果的 prefs 键前缀"),
            ("hzpt-selfheal", "自愈线程名（日志里能看见）"),            ("background_time", "目标 App 记「上次进后台时间戳」的 prefs 键"),
            ("show_splash_interval_time", "目标 App 的重启阈值键（秒，服务端下发）"),
            ("已阻止后台超时重启（停留乘车码）", "G 层首次阻断的 Toast 文案"),
            ("T.bg.restart", "G 层阻断时补的 TRACE 打点 id"),
            ("com.dtchuxing.dt_car_yard.", "TopActivity 的码页包前缀判据"),
            # ---- v1.5.0：界面/偏好层重构。断言的是「用户真的能看到这些话」以及
            #      「四个偏好键真的作为常量进了包」（设置页要靠它们读写同一份 prefs）。
            ("方法扫描", "弹窗标题"),
            ("全部方法扫描通过", "扫描完成（全通过）的大号标题"),
            ("正在检查", "扫描中的大号进度文案（正在检查 3 / 7）"),
            ("项未通过", "扫描完成（有异常）的标题（N 项未通过）"),
            ("可选未命中", "可选未命中折叠行"),
            ("另有 ", "可选未命中折叠行的前缀（另有 N 项…）"),
            ("重新扫描", "弹窗按钮：原地重跑"),
            ("用时 ", "结果副标题里的耗时（… · 用时 42ms）"),
            ("准备中…", "扫描刚起步时的占位文案（不刷屏）"),
            ("类不存在：", "失败原因：ClassNotFoundException 分支"),
            ("方法不存在：", "失败原因：签名不匹配（后面接我们期望的签名）"),
            ("期望 ", "失败原因里附上的「期望签名」前缀（期望 CarYardsActivity#…）"),
            ("挂钩失败：", "失败原因：框架拒绝挂钩（附异常简写）"),
            ("常量关闭（ENABLE_*", "失败原因：常量关闭（ENABLE_* = false）"),
            ("App 可能已更新（当前 ", "失败项建议：带上目标 App 版本号供反馈"),
            # 偏好键：设置页（下一个任务）复用的就是这几个字面量
            ("scanPopupEnabled", "偏好键：启动时弹扫描结果"),
            ("injectToastEnabled", "偏好键：注入成功/失败 Toast"),
            ("bgRestartToastEnabled", "偏好键：「已阻止后台超时重启」提示 Toast"),
            # 扫描流 / 弹窗的运行期标识（排查时靠它们定位）
            ("SCAN: —— 本轮共 ", "每轮结束的一行汇总（弹窗关掉也能从日志读全）"),
            ("dialog: 已显示扫描弹窗", "弹窗真的 show 出来的成功日志"),
            ("prefs: ", "偏好层日志前缀"),
            # ---- v1.6.0：设置页入口 + 模块设置面板。断言的重点是
            #      「用户真的能看到这些字」以及「宿主身份/类名/锚点名字真的作为常量进了包」。
            ("模块设置", "设置页里新增那一行的标题 + 面板标题"),
            ("复制诊断信息", "面板按钮：状态+最近扫描明细 → 剪贴板"),
            ("启动时扫描弹窗", "开关标题（scanPopupEnabled）"),
            ("注入提醒 Toast", "开关标题（injectToastEnabled）"),
            ("日志：adb logcat -s HZPT", "面板底部的固定排障指引"),
            ("已复制", "「复制诊断信息」成功 Toast"),
            ("未扫描", "入口行的空态文案（一次都没扫描过）"),
            ("项异常", "入口行有失败项时的文案（1 项异常）"),
            ("走了方案 C", "兜底路径必须留日志说明（施工图要求）"),
            ("module_settings_entry", "行的幂等 tag（重复注入直接跳过）"),
            ("module_settings_overlay", "方案 C 叠卡的幂等 tag"),
            ("com.dtchuxing.user.ui.SystemSettingActivity", "设置页身份（挂钩目标类全名）"),
            ("com.dtchuxing.user.ui.view.PersonalEntryView", "行视觉来源：宿主原生行控件"),
            ("com.dtchuxing.dtcommon.ui.view.DTDivider", "行上方的原生分割线"),
            ("lastScanPassed", "扫描快照键：通过项数"),
            ("lastScanMeta", "扫描快照键：一行元信息"),
            # ---- v1.0.0（对外正式版）：面板精简 + 第四个开关 + 重新扫描不关面板。
            #      断言的是「用户真的能看到这些字」，以及新偏好键真的作为常量进了包。
            ("框架版本", "面板信息行标题（顺序第 1）"),
            ("API 版本", "面板信息行标题（顺序第 2）"),
            ("目标版本", "面板信息行标题（顺序第 3）"),
            ("模块版本", "面板信息行标题（顺序第 4；原「模块」改名）"),
            ("bgRestartToastEnabled", "偏好键：「已阻止后台超时重启」提示 Toast"),
            ("阻断重启提示 Toast", "开关标题（bgRestartToastEnabled）"),
            ("关掉弹窗就回到这里", "面板上「重新扫描」的新说明（关闭扫描弹窗 → 回到面板）"),
            ("扫描弹窗已经开着，关掉它就回到这里", "重新扫描遇到已开着的弹窗时的提示"),
            ("panel: 「最近扫描」已刷新", "扫描弹窗关闭后刷新面板信息行的日志"),
        ]
        for needle, why in checks:
            if has(needle):
                ok("字符串在包内: %s" % needle, why)
            else:
                fail("字符串缺失: %s" % needle, why)

        # 精确成员断言：这几个名字太短，子串匹配会被别的字符串「蒙对」，必须逐字命中。
        exact_checks = [
            ("t3", "TRACE 点 T.yard.t3 的方法名（精确）"),
            # ---- v1.3.0 观测层：这些都是**追踪点的方法名字面量**，短名必须逐字命中，
            #      否则「a」「init」这种会被别的长字符串蒙对，断言就失去意义。
            ("finish", "T.sys.finish 方法名（精确）"),
            ("C0", "T.home.C0 方法名（精确）"),
            ("onResume", "T.act.onResume / T.splash.onResume 方法名（精确）"),
            ("onStart", "T.act.onStart 方法名（精确）"),
            ("onStop", "T.act.onStop 方法名（精确）"),
            ("onDestroy", "T.act.onDestroy / T.sys.onDestroy 方法名（精确）"),
            ("onNewIntent", "T.act.onNewIntent 方法名（精确）"),
            ("getIntent", "Intent 摘要读取点（精确）"),
            ("d5", "T.act.d5 方法名（精确）"),
            ("X4", "T.act.X4 方法名（精确）"),
            ("e5", "T.act.e5 方法名（精确）"),
            ("b4", "T.yard.b4 方法名（精确）"),
            ("N4", "T.yard.N4 方法名（精确）"),
            ("init", "OneCard#init 方法名（精确）"),
            ("com.dtchuxing.", "T.sys.finish 的 instance 前缀过滤（精确）"),
            # ---- v1.4.0：G 层的方法名字面量（单字母，必须逐字命中，否则会被别的字符串蒙对）
            ("c", "T1-G 目标方法名 mb.j#c()（精确）"),
            # ---- v1.6.0：挂钩方法名与锚点 id 名。这两个必须是**精确**字面量：
            #      initView 是 getDeclaredMethod("initView") 的唯一依据（写错 = 钩子挂不上，
            #      设置页里不会有入口）；tv_logout 是日志里用来回指 public.xml 的名字常量。
            ("initView", "设置页挂钩方法名（精确；SystemSettingActivity#initView）"),
            ("tv_logout", "锚点 id 名（精确；public.xml 里 = 0x7f0906a9）"),
        ]
        for needle, why in exact_checks:
            if needle in strings:
                ok("字符串精确存在: %r" % needle, why)
            else:
                fail("字符串不精确存在: %r" % needle, why)

        # ---- v1.7.0 反向断言：T2-C / T2-D / T2-F / T3-E 四条实验层**必须彻底消失**。
        #      它们是早期「1006 是根因」这个错误假设的残留，真机日志里一次都没命中过；
        #      详见 docs/12-cleanup.md。判据是 dex 的字符串池（层号/条目 id/常量名/告警文案）。
        removed = [
            ("T2-C", "已删除层号（SDK token 校验旁路）"),
            ("T2-D", "已删除层号（强制走 H5）"),
            ("T2-F", "已删除层号（强制视为已登录）"),
            ("T3-E", "已删除层号（置空回首页门面）"),
            ("C.token.bypass", "已删除目标项 id"),
            ("D.h5.force", "已删除目标项 id"),
            ("F.login.always", "已删除目标项 id"),
            ("E.home.blank", "已删除目标项 id"),
            ("ENABLE_C", "已删除的构建期常量"),
            ("ENABLE_D", "已删除的构建期常量"),
            ("ENABLE_F", "已删除的构建期常量"),
            ("ENABLE_E", "已删除的构建期常量"),
            ("KIND_E_BLANK_HOME", "已删除的钩子语义常量"),
            ("诊断模式：T3-E", "已删除的启动期告警文案"),
        ]
        # ---- v1.8.0 反向断言：T1-C 会话自愈**整层删除**（docs/13-drop-t1c.md）。
        #      它是「1006 时重建一码通 SDK」的猜想实现：真机一次没触发过，而且成因假设是错的。
        removed += [
            ("T1-C", "已删除层号（会话自愈）"),
            ("SessionRefresh", "已删除的类名"),
            ("ENABLE_TC", "已删除的构建期常量"),
            ("TC_CHECKS", "已删除的自检文案表"),
            ("tc.fragment.", "已删除的自检项 id 前缀"),
            ("tc.onerror", "已删除的自检项 id"),
            ("autoRecoverEnabled", "已删除的偏好键"),
            ("session refresh", "已删除的自愈日志标识"),
            ("saveKey", "已删除的自愈依据字符串"),
            ("自愈链路", "已删除的面板/弹窗一节"),
            ("取码失败，请下拉刷新", "已删除的看门狗提示文案"),
            # ---- v1.8.1：双码页「结构哨兵」项删除（3.5.14 那个类根本没有 onEventMainThread）
            ("A.event.expiry.doublebus", "已删除的目标项 id"),
            ("dt_double_buscode", "已删除的目标类包名"),
            # ---- v1.0.0 定稿：阻断后台超时重启是核心能力，**不再有运行时开关**。
            #      内部版 1.5.0–1.8.1 的 `blockBgRestartEnabled` 键与读取方法必须彻底消失，
            #      否则面板上那个开关只是藏起来、代码里还留着能关掉核心功能的门。
            ("blockBgRestartEnabled", "已删除的偏好键（阻断后台超时重启不再是开关）"),
            ("blockBgRestart", "已删除的偏好读取方法名"),
            ("KEY_BLOCK_BG_RESTART", "已删除的偏好键常量名"),
        ]

        for needle, why in removed:
            hit = [x for x in strings if needle in x]
            if hit:
                fail("已删除的东西又进了包: %s" % needle, why + " · " + hit[0][:60])
            else:
                ok("已删除层无残留: %s" % needle, why)

        # OneCard 仍然必须能被反射到（TRACE 点 T.sdk.init 依赖它）：
        # 点号形式（Class.forName 用）或 dex 类型描述符形式（`Lcn/yimatong/OneCard;`）。
        if any(("cn.yimatong.OneCard" in s) or ("cn/yimatong/OneCard" in s) for s in strings):
            ok("OneCard 的反射名存在（点号或描述符形式）", "cn.yimatong.OneCard / Lcn/yimatong/OneCard;")
        else:
            fail("OneCard 的反射名缺失（点号与描述符形式都没有）")

    # ---------------------------------------------------------- 5) 描述符内容
    section("5) 描述符内容")
    try:
        xposed_init = zf.read("assets/xposed_init").decode("utf-8").strip()
        if xposed_init == "io.github.winmerdx.ridecode.LegacyEntry":
            ok("assets/xposed_init 指向 LegacyEntry")
        else:
            fail("assets/xposed_init 内容不对", xposed_init)
    except Exception as e:                      # noqa: BLE001
        fail("读 assets/xposed_init 失败: %s" % e)

    try:
        java_init = zf.read("META-INF/xposed/java_init.list").decode("utf-8").strip()
        if java_init == "io.github.winmerdx.ridecode.ModernEntry":
            ok("META-INF/xposed/java_init.list 指向 ModernEntry")
        else:
            fail("java_init.list 内容不对", java_init)
    except Exception as e:                      # noqa: BLE001
        fail("读 java_init.list 失败: %s" % e)

    try:
        prop = zf.read("META-INF/xposed/module.prop").decode("utf-8")
        kv = {}
        for line in prop.splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            kv[k.strip()] = v.strip()
        expect = {"minApiVersion": "102", "targetApiVersion": "102",
                  # v1.1.1：作用域改为模块静态声明（不再要求用户手动勾选应用）
                  "staticScope": "true", "exceptionMode": "protective",
                  "autoHotReload": "false"}
        bad = ["%s=%s(!=%s)" % (k, kv.get(k), v) for k, v in expect.items() if kv.get(k) != v]
        if bad:
            fail("module.prop 键值不符", ", ".join(bad))
        else:
            ok("module.prop 5 个键齐备且 staticScope=true（作用域静态声明）", str(kv))
        if all(ord(ch) < 128 for ch in prop):
            ok("module.prop 全 ASCII（Properties.load 用 ISO-8859-1 解码）")
        else:
            fail("module.prop 含非 ASCII 字符")
    except Exception as e:                      # noqa: BLE001
        fail("读 module.prop 失败: %s" % e)

    # scope.list：一行一个作用域包名，必须含目标包名（staticScope=true 的配套事实）
    try:
        scope_raw = zf.read("META-INF/xposed/scope.list").decode("utf-8")
        scope_lines = [ln.strip() for ln in scope_raw.splitlines() if ln.strip()]
        print("      scope.list = %r" % (scope_lines,))
        if "com.dtdream.publictransit" in scope_lines:
            ok("scope.list 含目标包名（作用域静态声明生效）", "com.dtdream.publictransit")
        else:
            fail("scope.list 里没有目标包名 com.dtdream.publictransit", str(scope_lines))
        if all(ord(ch) < 128 for ch in scope_raw):
            ok("scope.list 全 ASCII")
        else:
            fail("scope.list 含非 ASCII 字符")
    except Exception as e:                      # noqa: BLE001
        fail("读 scope.list 失败: %s" % e)

    # manifest meta-data（aapt2 dump xmltree）
    if aapt2:
        tmp = os.path.join(CACHE, "_xmltree.txt")
        os.makedirs(os.path.dirname(tmp), exist_ok=True)
        _rc, tree = run_to_file(
            [aapt2, "dump", "xmltree", "--file", "AndroidManifest.xml", apk], tmp)
        for needle in ("xposedmodule", "xposeddescription", "xposedminversion", "xposedscope"):
            if needle in tree:
                ok("manifest meta-data 存在: %s" % needle)
            else:
                fail("manifest 缺少 meta-data: %s" % needle)

    # ---------------------------------------------------------- 6) 清单
    section("6) 文件清单")
    total = 0
    for name in sorted(names):
        size = infos[name].file_size
        total += size
        print("      %10d  %s" % (size, name))
    print("      ----------")
    print("      %10d  （条目合计）" % total)
    print("      %10d  （APK 实际大小）" % os.path.getsize(apk))

    # ---------------------------------------------------------- 7) 源码一致性
    section("7) 源码一致性：目标表项数 / 已删标识符")
    src_dir = os.path.join(BASE, "src", "java", "io", "github", "winmerdx", "ridecode")
    try:
        with open(os.path.join(src_dir, "Targets.java"), "r", encoding="utf-8") as f:
            targets_txt = f.read()
        # 只数「表项本身」：工厂方法单独占一行（注释里提到 Target.force(...) 不算）
        n_items = len(re.findall(r"(?m)^\s+Target\.(?:skip|observe|force)\(\s*$", targets_txt))
        # 7 = A 主项 + 3 个 A 兄弟页 + B + G + PROBE（v1.7.0 删掉 C/D/F/E 四条后）
        if n_items == 6:
            ok("TARGETS 项数 = 6（A 主项 + 2 兄弟页 + B + G + PROBE）", "skip+observe+force 共 6 处")
        else:
            fail("TARGETS 项数不是 6", "实际 %d 处（改了表就同步改这里与 docs/09 的文案）" % n_items)

        src_all = ""
        for name in sorted(os.listdir(src_dir)):
            if name.endswith(".java"):
                with open(os.path.join(src_dir, name), "r", encoding="utf-8") as f:
                    src_all += "\n" + f.read()
        gone = ["ENABLE_C", "ENABLE_D", "ENABLE_F", "ENABLE_E", "KIND_E_BLANK_HOME",
                "LAYER_C", "LAYER_D", "LAYER_F", "LAYER_E",
                "C.token.bypass", "D.h5.force", "F.login.always", "E.home.blank",
                # ---- v1.8.0：T1-C 会话自愈整层删除（docs/13-drop-t1c.md）
                "ENABLE_TC", "LAYER_TC", "TC_CHECKS", "TcCheck", "TC_FRAGMENT_CLASS",
                "TC_FRAGMENT_CARD", "TC_FRAGMENT_TOKEN", "TC_INIT_METHOD", "TC_ONERROR",
                "KEY_AUTO_RECOVER", "autoRecover", "selfCheckSummary", "selfCheckRatio",
                "putSelfCheck", "mSelfChecks",
                # ---- v1.8.1：双码页哨兵项删除
                "A.event.expiry.doublebus", "dt_double_buscode",
                # ---- v1.0.0 定稿：阻断后台超时重启不再有运行时开关（核心能力，装上就生效）
                "blockBgRestartEnabled", "blockBgRestart", "KEY_BLOCK_BG_RESTART"]
        left = [g for g in gone if g in src_all]
        if left:
            fail("源码里还有已删层的标识符（悬空引用）", ",".join(left))
        else:
            ok("%d 个已删标识符在源码里彻底消失（无悬空引用）" % len(gone))

        # ---- v1.0.1 版本自愈：候选类名 + 版本表必须都在源码里（docs/16、docs/17）
        if ".withAliases(" in targets_txt and "lb.j" in targets_txt:
            ok("G 层登记了候选类名（withAliases 含 lb.j）")
        else:
            fail("G 层没有候选类名（版本自愈失效：混淆名一换就 MISSING）")
        try:
            with open(os.path.join(src_dir, "TargetTable.java"), "r", encoding="utf-8") as f:
                table_txt = f.read()
            need = ["CODE_313 = 110", "CODE_314 = 111",
                    '"lb.j"', '"mb.j"', '"lb.k"', '"mb.k"', '"hb.x"', '"ib.z"',
                    "eventParam"]
            missing_tbl = [n for n in need if n not in table_txt]
            if missing_tbl:
                fail("版本表内容不全", ",".join(missing_tbl))
            else:
                ok("版本表含 110/111 两版与四个混淆名", "TargetTable.java")
            if "known(" in table_txt and "label(" in table_txt:
                ok("版本表提供 known()/label()（未适配版本可被显式标注）")
            else:
                fail("版本表缺 known()/label()")
        except Exception as e:                  # noqa: BLE001
            fail("读 TargetTable.java 失败: %s" % e)

        # ---- v1.0.2 运行期自愈：索引器 + 指纹解析器 + 接线点都必须真的在
        try:
            with open(os.path.join(src_dir, "DexIndex.java"), "r", encoding="utf-8") as f:
                dex_txt = f.read()
            with open(os.path.join(src_dir, "SelfHeal.java"), "r", encoding="utf-8") as f:
                heal_txt = f.read()
            if "assets/npatch/origin.apk" in dex_txt and "0x1A" in dex_txt:
                ok("DexIndex 能解 npatch 内嵌包 + 解 const-string 指令")
            else:
                fail("DexIndex 缺 npatch origin 处理或 const-string 解码")
            if ("background_time" in heal_txt and "onProfileSignOff" in heal_txt
                    and "hzpt-selfheal" in heal_txt):
                ok("SelfHeal 带 G/L 两条指纹，并在独立守护线程里跑")
            else:
                fail("SelfHeal 指纹或线程缺失")
            if "SelfHeal.classNameFor(" in targets_txt and "SelfHeal.paramFor(" in targets_txt:
                ok("Targets 把自愈结果接进了候选链（类名 + 参数类型）")
            else:
                fail("Targets 没接自愈结果")
            with open(os.path.join(src_dir, "Hooker.java"), "r", encoding="utf-8") as f:
                hooker_txt = f.read()
            if "effectiveParamTypes" in hooker_txt:
                ok("Hooker 用「有效参数类型」解析方法（自愈可改写 A 层参数）")
            else:
                fail("Hooker 没用 effectiveParamTypes")
        except Exception as e:                  # noqa: BLE001
            fail("运行期自愈源码检查失败: %s" % e)
    except Exception as e:                      # noqa: BLE001
        fail("源码一致性检查失败: %s" % e)

    # ---------------------------------------------------------- 结论
    print("\n=== 结论 ===")
    if FAILS:
        print("FAIL：%d/%d 项未通过" % (len(FAILS), CHECKS))
        for f in FAILS:
            print("  - %s" % f)
        return 1
    print("PASS：%d/%d 项全部通过" % (CHECKS, CHECKS))
    return 0


def write_status(code):
    """退出码落盘（沙箱下 build.ps1 读不了子进程 ExitCode，用文件当契约）。"""
    try:
        os.makedirs(CACHE, exist_ok=True)
        with open(os.path.join(CACHE, "verify-status.txt"), "w", encoding="utf-8", newline="\n") as f:
            f.write(str(code))
    except Exception:                            # noqa: BLE001
        pass


if __name__ == "__main__":
    _code = main()
    write_status(_code)
    sys.exit(_code)
