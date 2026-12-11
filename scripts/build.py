#!/usr/bin/env python3
"""
project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
purpose : 无 Gradle 构建流水线。aapt2 compile/link → javac → d8 → zip 组装 → zipalign → apksigner。
input   : src/AndroidManifest.xml, src/res/**, src/java/**, src/assets/**, src/META-INF/xposed/**
          %LSPOSED_TOOLS% 下的 aapt2 / d8 / zipalign / apksigner / android.jar / xposed api jars
output  : output/HZPT-RideCodeFix-<ver>.apk  + logs/build-<stamp>.log
usage   : python scripts/build.py [--clean]      （或走 scripts/build.ps1，它会先导出工具变量）

纪律：
  * 工具路径一律来自 LSPOSED_TOOLS，缺失就报错退出，绝不写死。
  * Xposed API jar 只进 javac/d8 的 classpath，绝不进 APK（构建后由 verify.py 机器化证明）。
  * 版本号/时间戳在这里注入（BuildInfo.java + assets/build-info.txt），不用 Gradle。
"""
import hashlib
import json
import os
import shutil
import subprocess
import sys
import time
import zipfile

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(BASE, "src")
CACHE = os.path.join(BASE, "cache")
BUILD = os.path.join(CACHE, "build")
OUT = os.path.join(BASE, "output")
LOGS = os.path.join(BASE, "logs")

# ------------------------------------------------------------------ 版本（唯一来源）
#
# v1.0.0（2026-12-09）：**对外正式版**。内部迭代号 1.0.0–1.8.1（versionCode 1–12）全部作废，
# 正式版从 versionName 1.0.0 / versionCode 1 重新起算 —— 这是操作方明确要求的编号方式。
# 代价写在 docs/03 与 docs/14：手机上的 1.8.1（code 12）**不能覆盖升级**，必须先卸载旧模块。
MODULE_VERSION = "1.1.1"
MODULE_VERSION_CODE = "6"
MIN_SDK = "23"
TARGET_SDK = "33"
APK_BASENAME = "HZPT-RideCodeFix"

# 签名密钥（上架前改为专用密钥）：
#   - 固定放 keystore/hzpt.jks，**绝不放 cache/**：cache 可清，清了就再也发不了更新；
#   - 口令从环境变量 HZPT_KS_PASS 或 keystore/ks.pass 读，不写进源码；
#   - 构建不再自动生成密钥：静默换密钥 = 已装用户永远收不到更新。
KS_DIR = os.path.join(BASE, "keystore")
KS_PATH = os.environ.get("HZPT_KS_PATH") or os.path.join(KS_DIR, "hzpt.jks")
KS_ALIAS = os.environ.get("HZPT_KS_ALIAS", "hzpt")
KS_PASS = os.environ.get("HZPT_KS_PASS") or ""

FAILED = []
LOG_LINES = []


# ------------------------------------------------------------------ 工具解析

def tools():
    root = os.environ.get("LSPOSED_TOOLS")
    if not root:
        sys.exit("ERROR: 环境变量 LSPOSED_TOOLS 未设置。"
                 "\n  先执行: . \"C:\\Tools\\Lsposed\\env\\set-tools-env.ps1\""
                 "\n  或用 scripts\\build.ps1（它会自动导出）。")
    if not os.path.isdir(root):
        sys.exit("ERROR: LSPOSED_TOOLS 指向的目录不存在: %s" % root)

    env = {
        "aapt2": os.environ.get("AAPT2"),
        "d8": os.environ.get("D8"),
        "zipalign": os.environ.get("ZIPALIGN"),
        "apksigner": os.environ.get("APKSIGNER"),
        "android_jar": os.environ.get("ANDROID_JAR"),
        "xp_legacy": os.environ.get("XP_API_LEGACY"),
        "xp_api": os.environ.get("XP_API_102"),
        "xp_iface": os.environ.get("XP_IFACE_102"),
        "jdk_home": os.environ.get("JDK_HOME"),
    }
    # env 变量没导出时，回落到 tools.json（相对路径 + 绝对 jdk），仍然不写死任何路径。
    tj = os.path.join(root, "tools.json")
    if os.path.isfile(tj):
        with open(tj, "r", encoding="utf-8") as f:
            meta = json.load(f)
        fallback = {
            "aapt2": meta.get("aapt2"),
            "d8": meta.get("d8"),
            "zipalign": meta.get("zipalign"),
            "apksigner": meta.get("apksigner"),
            "android_jar": meta.get("android_jar"),
            "xp_legacy": meta.get("xposed_api_legacy"),
            "xp_api": meta.get("libxposed_api_102"),
            "xp_iface": meta.get("libxposed_interface_102"),
            "jdk_home": meta.get("jdk_home"),
        }
        for k, rel in fallback.items():
            if env.get(k):
                continue
            if not rel:
                continue
            env[k] = rel if os.path.isabs(rel) else os.path.join(root, *rel.split("/"))

    missing = [k for k, v in env.items() if not v or not os.path.exists(v)]
    if missing:
        sys.exit("ERROR: 工具缺失: %s\n（检查 LSPOSED_TOOLS=%s 与它的 tools.json）"
                 % (", ".join(missing), root))

    jdk_bin = os.path.join(env["jdk_home"], "bin")
    env["javac"] = os.path.join(jdk_bin, "javac.exe" if os.name == "nt" else "javac")
    env["keytool"] = os.path.join(jdk_bin, "keytool.exe" if os.name == "nt" else "keytool")
    for k in ("javac", "keytool"):
        if not os.path.exists(env[k]):
            sys.exit("ERROR: 找不到 %s（JDK_HOME=%s）" % (k, env["jdk_home"]))
    return env


# ------------------------------------------------------------------ 执行

def _mask(arg):
    """日志里不打印口令：apksigner 的 pass:xxx 与 keytool 的裸口令一律打码。"""
    s = str(arg)
    if s.startswith("pass:"):
        return "pass:***"
    if s == KS_PASS:
        return "***"
    return s


def run(cmd, step, cwd=None):
    masked = [_mask(c) for c in cmd]
    printable = " ".join('"%s"' % c if " " in c else c for c in masked)
    line = "\n>>> [%s]\n%s" % (step, printable)
    print(line)
    LOG_LINES.append(line)
    t0 = time.time()
    p = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, errors="replace")
    out = ((p.stdout or "") + (p.stderr or "")).strip()
    if out:
        print(out[:8000])
        LOG_LINES.append(out[:8000])
    dt = int((time.time() - t0) * 1000)
    if p.returncode != 0:
        FAILED.append(step)
        print("!!! [%s] FAILED exit=%s" % (step, p.returncode))
    else:
        print("--- [%s] ok (%d ms)" % (step, dt))
    return p.returncode


def walk(root, exts):
    out = []
    for dp, _dn, fn in os.walk(root):
        for f in fn:
            if f.startswith("."):
                continue
            if any(f.lower().endswith(e) for e in exts):
                out.append(os.path.join(dp, f))
    return sorted(out)


# ------------------------------------------------------------------ 生成物

def gen_build_info(stamp):
    """BuildConfig 的等价物：版本/时间戳在构建时写死进 Java，运行时无需读资源。"""
    gen_dir = os.path.join(BUILD, "gen", "io", "github", "winmerdx", "ridecode")
    os.makedirs(gen_dir, exist_ok=True)
    path = os.path.join(gen_dir, "BuildInfo.java")
    body = """/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : BUILD-TIME GENERATED by scripts/build.py -- do not edit by hand.
 * output  : 模块版本与构建时间戳（Gradle 的 BuildConfig 的等价物）
 */
package io.github.winmerdx.ridecode;

public final class BuildInfo {

    public static final String VERSION_NAME = "%s";

    public static final String VERSION_CODE = "%s";

    public static final String BUILD_STAMP = "%s";

    private BuildInfo() {
    }
}
""" % (MODULE_VERSION, MODULE_VERSION_CODE, stamp)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(body)
    return path


def stage_assets(stamp):
    """src/assets → build/assets，并补一个构建时生成的 build-info.txt。"""
    dest = os.path.join(BUILD, "assets")
    if os.path.isdir(dest):
        shutil.rmtree(dest, ignore_errors=True)
    os.makedirs(dest, exist_ok=True)
    src_assets = os.path.join(SRC, "assets")
    if os.path.isdir(src_assets):
        for name in os.listdir(src_assets):
            s = os.path.join(src_assets, name)
            d = os.path.join(dest, name)
            if os.path.isdir(s):
                shutil.copytree(s, d)
            else:
                shutil.copy2(s, d)
    with open(os.path.join(dest, "build-info.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write("module=%s\nversionName=%s\nversionCode=%s\nbuild=%s\nminSdk=%s\ntargetSdk=%s\n"
                % (APK_BASENAME, MODULE_VERSION, MODULE_VERSION_CODE, stamp, MIN_SDK, TARGET_SDK))
    return dest


def ensure_keystore(env):
    """签名密钥必须长期稳定：这里只校验，绝不自动生成。"""
    global KS_PASS
    if not os.path.isfile(KS_PATH):
        sys.exit(
            "ERROR: 找不到签名密钥: %s\n"
            "  首次构建先跑一次（口令自己定，存进密码管理器）:\n"
            "    keytool -genkeypair -keystore \"%s\" -storetype PKCS12 -alias %s ^\n"
            "      -keyalg RSA -keysize 4096 -validity 10000 -dname \"CN=winmerdx,O=winmerdx,C=CN\"\n"
            "  然后把口令写进 keystore/ks.pass（一行）或设 HZPT_KS_PASS。\n"
            "  警告：密钥一旦发布就不能更换，换 = 所有已装用户无法覆盖升级。"
            % (KS_PATH, KS_PATH, KS_ALIAS))
    if not KS_PASS:
        pass_file = os.path.join(KS_DIR, "ks.pass")
        if os.path.isfile(pass_file):
            with open(pass_file, "r", encoding="utf-8") as fh:
                KS_PASS = fh.read().strip()
    if not KS_PASS:
        sys.exit("ERROR: 找不到签名口令：设 HZPT_KS_PASS，或写 keystore/ks.pass。")
    return KS_PATH


# ------------------------------------------------------------------ 主流程

def main():
    clean = "--clean" in sys.argv
    env = tools()

    if clean and os.path.isdir(BUILD):
        shutil.rmtree(BUILD, ignore_errors=True)
    for d in ("res-compiled", "classes", "dex", "gen", "apk", "assets"):
        os.makedirs(os.path.join(BUILD, d), exist_ok=True)
    os.makedirs(OUT, exist_ok=True)
    os.makedirs(LOGS, exist_ok=True)

    stamp = time.strftime("%Y-%m-%d %H:%M:%S", time.localtime())
    print("=== hzpt-ridecode build ===")
    print("version   : %s (%s)" % (MODULE_VERSION, MODULE_VERSION_CODE))
    print("stamp     : %s" % stamp)
    print("tools     : %s" % os.environ.get("LSPOSED_TOOLS"))
    print("android   : minSdk=%s targetSdk=%s" % (MIN_SDK, TARGET_SDK))

    # 1) 生成 BuildInfo.java + assets/build-info.txt
    gen_build_info(stamp)
    assets_dir = stage_assets(stamp)

    # 2) aapt2 compile → *.flat
    res_root = os.path.join(SRC, "res")
    res_files = walk(res_root, (".xml", ".png", ".webp", ".9.png")) if os.path.isdir(res_root) else []
    if not res_files:
        sys.exit("ERROR: src/res 下没有资源")
    compiled_dir = os.path.join(BUILD, "res-compiled")
    for i in range(0, len(res_files), 40):
        chunk = res_files[i:i + 40]
        run([env["aapt2"], "compile", "-o", compiled_dir] + chunk, step="aapt2 compile")

    # 3) aapt2 link → base.apk（资源 + manifest + assets，还没有 dex）
    base_apk = os.path.join(BUILD, "apk", "base.apk")
    flats = sorted(
        os.path.join(compiled_dir, f) for f in os.listdir(compiled_dir) if f.endswith(".flat"))
    link = [env["aapt2"], "link",
            "-o", base_apk,
            "-I", env["android_jar"],
            "--manifest", os.path.join(SRC, "AndroidManifest.xml"),
            "--min-sdk-version", MIN_SDK,
            "--target-sdk-version", TARGET_SDK,
            "--version-code", MODULE_VERSION_CODE,
            "--version-name", MODULE_VERSION,
            "-A", assets_dir]
    link += flats                     # 位置参数是输入，不是 -R（-R 是 overlay）
    run(link, step="aapt2 link")

    # 4) javac（Xposed API 只在这里出现，且只在 classpath 上）
    sources = walk(os.path.join(SRC, "java"), (".java",))
    sources += walk(os.path.join(BUILD, "gen"), (".java",))
    javac_cp = os.pathsep.join([env["xp_legacy"], env["xp_api"], env["xp_iface"]])
    run([env["javac"],
         "-encoding", "UTF-8",
         "-source", "8", "-target", "8",
         "-bootclasspath", env["android_jar"],
         "-classpath", javac_cp,
         "-d", os.path.join(BUILD, "classes"),
         "-nowarn"] + sources,
        step="javac")

    # 5) d8 → classes.dex
    #
    # d8 的 classpath 只放 legacy jar（Java 7 class file, major 51）。
    # 两个 libxposed jar 是 major 61（Java 17）：build-tools 34 里的 d8 8.2.2 读它们会
    # 内部 NPE（"Cannot invoke String.length() because <parameter1> is null"），
    # 而且它**会主动解析** classpath 里的所有类 —— 只要把它们放进去，构建必挂。
    # 不放的代价只是两条 warning（默认接口方法无法 desugar）：
    #   - LSPosed 要求 Android 8.1+ (API 27)，ART 原生支持 default method，不需要 desugar；
    #   - 我们只 override 默认方法并调 super，绝不依赖 d8 生成的任何 desugar 产物。
    #
    # v1.5.0：**.class 先打成一个 jar 再交给 d8**。
    # 原因：Windows 上 d8.bat 走 cmd 的命令行（上限 ~8191 字符），v1.5.0 的类数已经超了，
    # 直接列文件会 "The command line is too long."。jar 只是 d8 的输入容器，
    # 解出来的 dex 与逐个传 .class 完全一致（d8 支持 jar/dir/class 三种输入）。
    d8_cp = env["xp_legacy"]
    class_files = walk(os.path.join(BUILD, "classes"), (".class",))
    classes_root = os.path.join(BUILD, "classes")
    classes_jar = os.path.join(BUILD, "classes.jar")
    if os.path.exists(classes_jar):
        os.remove(classes_jar)
    try:
        with zipfile.ZipFile(classes_jar, "w", zipfile.ZIP_DEFLATED) as zj:
            for cf in class_files:
                zj.write(cf, os.path.relpath(cf, classes_root).replace("\\", "/"))
    except Exception as e:                       # noqa: BLE001
        sys.exit("ERROR: 打 classes.jar 失败: %s" % e)
    print("      classes.jar: %d 个 .class" % len(class_files))
    run([env["d8"],
         "--release", "--min-api", MIN_SDK,
         "--lib", env["android_jar"],
         "--classpath", d8_cp,
         "--output", os.path.join(BUILD, "dex"), classes_jar],
        step="d8")

    if FAILED:
        return finish_fail()

    # 6) 组装：base.apk + classes.dex + META-INF/xposed/*（必须在 APK 根，不能塞 assets 下）
    unsigned = os.path.join(BUILD, "apk", "unsigned.apk")
    shutil.copy2(base_apk, unsigned)
    dex = os.path.join(BUILD, "dex", "classes.dex")
    if not os.path.isfile(dex):
        FAILED.append("classes.dex 缺失")
        return finish_fail()

    extra = [("classes.dex", dex)]
    xposed_dir = os.path.join(SRC, "META-INF", "xposed")
    if not os.path.isdir(xposed_dir):
        FAILED.append("src/META-INF/xposed 缺失")
        return finish_fail()
    # v1.1.1：staticScope=true 必须随包带 scope.list（作用域静态声明），
    # 三个描述符缺一个都会让 LSPosed 的行为退回到「用户手动勾选」或干脆不注入。
    for required_name in ("module.prop", "java_init.list", "scope.list"):
        if not os.path.isfile(os.path.join(xposed_dir, required_name)):
            FAILED.append("src/META-INF/xposed/%s 缺失" % required_name)
    if FAILED:
        return finish_fail()
    scope_file = os.path.join(xposed_dir, "scope.list")
    with open(scope_file, "r", encoding="utf-8") as f:
        scope_lines = [ln.strip() for ln in f.read().splitlines() if ln.strip()]
    if "com.dtdream.publictransit" not in scope_lines:
        FAILED.append("scope.list 里没有目标包名 com.dtdream.publictransit")
        return finish_fail()
    for name in sorted(os.listdir(xposed_dir)):
        extra.append(("META-INF/xposed/" + name, os.path.join(xposed_dir, name)))

    with zipfile.ZipFile(unsigned, "r") as z:
        existing = set(z.namelist())
    with zipfile.ZipFile(unsigned, "a", zipfile.ZIP_DEFLATED) as z:
        for arcname, local in extra:
            if arcname in existing:
                print("!! 跳过已存在条目: %s" % arcname)
                continue
            z.write(local, arcname)
            print("   + %s" % arcname)

    # 7) zipalign（签名前，必须）
    aligned = os.path.join(BUILD, "apk", "aligned.apk")
    run([env["zipalign"], "-f", "-p", "4", unsigned, aligned], step="zipalign")
    if FAILED:
        return finish_fail()

    # 8) apksigner
    keystore = ensure_keystore(env)
    if FAILED:
        return finish_fail()
    final = os.path.join(OUT, "%s-%s.apk" % (APK_BASENAME, MODULE_VERSION))
    if os.path.exists(final):
        os.remove(final)
    run([env["apksigner"], "sign",
         "--ks", keystore,
         "--ks-key-alias", KS_ALIAS,
         "--ks-pass", "pass:" + KS_PASS,
         "--key-pass", "pass:" + KS_PASS,
         "--min-sdk-version", MIN_SDK,
         # 不要 V4 签名（.idsig 只有 adb --incremental 安装用得上，留着只是噪音）
         "--v4-signing-enabled", "false",
         "--out", final, aligned],
        step="apksigner sign")
    if FAILED:
        return finish_fail()

    run([env["apksigner"], "verify", "--print-certs", final], step="apksigner verify")

    # 9) 摘要
    size = os.path.getsize(final)
    sha = hashlib.sha256(open(final, "rb").read()).hexdigest()
    print("\n=== BUILT ===")
    print("apk  : %s" % final)
    print("size : %d bytes (%.1f KB)" % (size, size / 1024.0))
    print("sha256: %s" % sha)
    with open(final + ".sha256", "w", encoding="utf-8", newline="\n") as f:
        f.write("%s  %s\n" % (sha, os.path.basename(final)))

    write_log(stamp, final, size, sha)
    return 1 if FAILED else 0


def finish_fail():
    print("\n!!! BUILD FAILED: %s" % ", ".join(FAILED))
    write_log(time.strftime("%Y-%m-%d %H:%M:%S", time.localtime()), None, 0, "")
    return 1


def write_log(stamp, apk, size, sha):
    os.makedirs(LOGS, exist_ok=True)
    name = time.strftime("%Y%m%d-%H%M%S", time.localtime())
    path = os.path.join(LOGS, "build-%s.log" % name)
    head = ["# project: hzpt-ridecode", "# purpose: 构建日志（build.py 自动生成）",
            "# version: %s (%s)" % (MODULE_VERSION, MODULE_VERSION_CODE),
            "# stamp  : %s" % stamp,
            "# apk    : %s" % (apk or "-"),
            "# size   : %d" % size,
            "# sha256 : %s" % (sha or "-"), ""]
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(head) + "\n".join(LOG_LINES) + "\n")


def write_status(code):
    """
    把退出码落盘。build.ps1 用它判断成败：
    沙箱下子进程 stdout 只能重定向到文件，PowerShell 的 Process.ExitCode 在这个组合里
    不可靠，所以用一个显式状态文件当契约（文件存在 + 内容为 0 = 成功）。
    """
    try:
        os.makedirs(CACHE, exist_ok=True)
        with open(os.path.join(CACHE, "build-status.txt"), "w", encoding="utf-8", newline="\n") as f:
            f.write(str(code))
    except Exception:                            # noqa: BLE001
        pass


if __name__ == "__main__":
    _code = main()
    write_status(_code)
    sys.exit(_code)
