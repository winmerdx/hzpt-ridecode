---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-07
status: active
summary: 本项目顺带建立的跨项目公共工具库 C:\Tools\Lsposed 的说明（根目录由 %LSPOSED_TOOLS% 决定）
env: Windows 11 / PowerShell 7 / JDK 21
---

# 公共工具库（Tools/Lsposed）

## 它是什么

本机所有 Android 逆向 / LSPosed 模块构建要用的二进制工具，集中放在**一个**目录里，跨项目复用，避免每个项目各拷几百 MB。

- **根目录不写死**：一律通过环境变量 `LSPOSED_TOOLS` 引用（本机 `C:\Tools\Lsposed`，用户级变量，已登记）。
- **唯一索引**：`%LSPOSED_TOOLS%\README.md`（工具说明与调用样例）+ `%LSPOSED_TOOLS%\tools.json`（机器可读清单）。
- **引导脚本**：`%LSPOSED_TOOLS%\env\set-tools-env.ps1`，点一次导出 `$env:AAPT2 / $env:D8 / $env:ANDROID_JAR / $env:JADX / $env:XP_API_102 ...`。

本目录下的 `tools/` 是这套索引文件的**版本化副本**（写入工具库时从这里复制过去），便于审计与重建。
给 agent 看的操作手册在工具根目录：**`C:\Tools\README.md`**（导航表 + R1–R10 硬规则 + 配方 + 排障 + 环境自检），
它也是 `C:\Tools` 下唯一允许存在的文档（见该文件 R1）。

## 内容

| 分类 | 内容 | 来源 |
| --- | --- | --- |
| `android/build-tools/android-14/` | aapt2、aapt、d8、zipalign、APKSIGNER、dexdump | MailMaster 项目 `cache/tools`（已在其上成功出过多个真机验证包） |
| `android/platform/android-13/android.jar` | 编译用 Android 框架 jar（API 33） | 同上 |
| `decompiler/jadx/` | jadx CLI | 同上 |
| `decompiler/apktool.jar` | apktool 2.x（含 smali 反编译） | 同上 |
| `api/xposed-api-legacy-82.jar` | `de.robv.android.xposed`（legacy 入口用，compileOnly） | 同上 |
| `api/libxposed/api-102.0.0.jar`、`interface-102.0.0.jar` | libxposed **API 102**（modern 入口用，compileOnly） | 从 MailMaster gradle 缓存的 aar 中提取 |
| — | JDK 21 | 系统安装 `C:\Program Files\Java\jdk-21`（不复制） |

未收录：`gradle`、`android-sdk`、`cmdline-tools`。本项目构建**不需要 Gradle**（aapt2 + javac + d8 + zipalign + APKSIGNER 直出 APK），需要时再单独加。

## 用法（新项目照抄这三行）

```powershell
$env:LSPOSED_TOOLS                      # 根目录；为空则报错，不要回退写死路径
. "$env:LSPOSED_TOOLS\env\set-tools-env.ps1"
& $env:AAPT2 dump badging app.apk
```

## 已知环境限制（踩过的坑）

1. **本工作区沙箱禁止通过管道捕获子进程 stdout**（`aapt2`/`java` 直接 `|` 会报 `named pipe ... denied`）。
   → 用 `cmd /c ""<exe>" args > out.txt 2>&1"` 重定向到文件再读；Python `subprocess.run(capture_output=True)` 正常。
2. **d8 8.2.2 读 libxposed jar（class 文件 major 61）会内部 NPE** → d8 的 `--classpath` 只给 legacy xposed-api.jar，libxposed jar 只用于 `javac`。
3. **keystore 不在工具库里**：签名密钥由各项目自己生成（`keytool -genkeypair`），不跨项目共享，避免升级安装签名冲突。

## 铁律：工具目录只读，产物一律落在项目内（v1.8.1 起）

`%LSPOSED_TOOLS%`（`C:\Tools\Lsposed`）和 **`C:\Tools\platform-tools`**（adb / fastboot）是
**跨项目共享的工具目录，只读不写**。任何命令都**不得**把产物写进去：

| 禁止 | 正确做法 |
| --- | --- |
| `adb shell screencap -p > C:\Tools\platform-tools\shot.png` | 重定向到 `cache\`（临时）或 `logs\`（留证） |
| `adb logcat ... > C:\Tools\platform-tools\log.txt` | 同上；文件名带版本与时间戳 |
| 在 `C:\Tools\platform-tools` 里 `adb pull xxx` | 先 `cd` 到项目目录（`adb pull` 落当前目录） |
| 在工具目录里跑 `apktool d app.apk` | 输出目录显式指定到 `cache\`（默认写当前目录） |
| 在工具目录里建临时脚本 / keystore / 中间文件 | 脚本进 `scripts\`，临时件进 `cache\`，密钥留项目内 |

**为什么**：工具目录一旦混进产物，就分不清「哪个是官方组件、哪个是某次调试的残留」，
升级 platform-tools 时容易连带删错或覆盖；而且别的项目会继承这些垃圾。
本工作区的「对话会被删除、文件要能自解释」这条规则在这里同样适用 —— 产物必须留在有 README 的项目里。

**自检命令**（应只看到官方组件：`adb.exe`、`fastboot.exe`、`*.dll`、`NOTICE.txt`、`source.properties`、`etc1tool`、`hprof-conv`、`make_f2fs*`、`mke2fs*`、`sqlite3`、`libwinpthread-1.dll`）：

```powershell
Get-ChildItem C:\Tools\platform-tools -Force | Sort-Object LastWriteTime -Descending
```

多出任何 `.txt` / `.png` / `.log` / `.apk` / 目录，就说明有人往里写过东西 —— 删掉并把输出路径改到项目内。

## 维护

- 只增不删：升级就新建版本子目录（如 `build-tools/android-15`），旧版本留到确认无项目依赖。
- 不改 `tools.json` 的 key（跨项目契约）。
- `%LSPOSED_TOOLS%\tmp` 可随时清空。
