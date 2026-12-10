---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-07
status: active
summary: 模块启动图标换成目标 App「乘车码」原始图标 —— 取 drawable-xxxhdpi/shortcut.png (512×512) LANCZOS 降采样成 5 密度 mipmap，删旧矢量 drawable/ic_launcher.xml，清单改 @mipmap/ic_launcher
env: Windows 11 / Pillow 12.3.0 (LANCZOS) / aapt2 build-tools 34.0.0 / 目标 App com.dtdream.publictransit 3.5.14(111)
---

# 08 · 模块图标：从「乘车码」快捷方式取原图

> 目标：LSPosed 管理器列表里那个图标，用它自己的「乘车码」图标，而不是手搓的矢量。
> 只换图标，Java 代码、版本号语义、作用域一概不动。产物 `output\HZPT-RideCodeFix-1.4.0.apk`。

## 1. 结论：用的是哪一个资源

| 项 | 值 |
| --- | --- |
| 资源 | `@drawable/shortcut` → `cache\apktool-res\res\drawable-xxxhdpi\shortcut.png` |
| 原始尺寸 | **512×512**，PNG，调色板模式（`P`，94 色），alpha 全不透明（`getextrema() == (255,255)`） |
| 内容 | 蓝色(`#0093FF`)满版底 + 白色公交车/扫码框图形（乘车码图标） |
| 来源依据 | `res\xml\shortcuts.xml`：`<shortcut android:icon="@drawable/shortcut" android:shortcutShortLabel="@string/pay_bus_code_title">` |
| sha256 | `08EA968DFF6012CCB5E0346BCBB2AA59C3E90F2365557B91D651A0656A1500F5` |

**为什么是它（三条理由，按强度排序）**

1. **它就是「乘车码」快捷方式声明的那个图标**。`shortcuts.xml` 里 `shortcutShortLabel=pay_bus_code_title`（乘车码）
   的 `icon` 属性直接指向 `@drawable/shortcut`，所以这不是"长得像"的替代品，是原始资源本身。
2. **它是全 App 里这张图的最高分辨率副本 —— 512×512**。同一个 `shortcut` 名字在
   `drawable-mdpi/hdpi/xhdpi/xxhdpi` 里**都不存在**，只有 `drawable-xxxhdpi` 一份（512px 是 108dp×4 ≈ 432px
   的 1.19 倍，已是超采样母图），够直接喂 192px 以下的全部密度，全程只做降采样，没有一处放大。
3. **不透明满版底**，正是旧式 launcher 图标（非 adaptive）的形态：交给 LSPosed 管理器 / 系统自己切圆角，
   符合"不加圆角不加边框"的要求。

### 被排除的候选（都查过了，写下来免得后人重查）

| 候选 | 实际情况 | 处置 |
| --- | --- | --- |
| `res\drawable-*\shortcut.{webp,xml}` | 不存在。`shortcut*` 全 res 只有 `drawable-xxxhdpi\shortcut.png` 与 `res\xml\shortcuts.xml` | — |
| `dt_widget_layout.xml` 的 `iv_shortcut` → `@drawable/bus_code` | 存在：`drawable-xxxhdpi\bus_code.png`，**192×192** RGBA，带圆角透明（透明像素 1236 个），图形与 shortcut.png 同一幅（192px 降采样后逐像素平均差 12.16/255，差异集中在抗锯齿边与圆角） | 备选。分辨率只有 shortcut 的 37.5% 线性，且圆角由图片自带（我们要求"不加圆角"），故不采用 |
| smali 搜 `R$drawable;->shortcut` / `INSTALL_SHORTCUT` | **零命中**（apktool-full 全量 smali 里都没有）。快捷方式不是运行时 `ShortcutManager` 动态建的，是 `shortcuts.xml` 静态声明 | 第 3 优先级路径无内容，跳过 |
| `@mipmap/ic_launcher`（兜底） | 目标 App 的 `res\mipmap-mdpi…xxxhdpi` **全是空目录**，一张都没有；App 自己的图标是 `android:icon="@drawable/logo"`（512×512 RGBA，255KB） | 兜底不可用。且 `logo` 是"杭州公共交通"整 App 图标，不是乘车码 |
| `drawable-anydpi-v24`（adaptive-icon 空壳风险） | 目录只 2 个文件，均与 shortcut 无关；`shortcut` 没有 XML 版本，不是自适应图标 → **没有"要顺 foreground/background 拆层"的情况** | — |

即：**第 1 优先级直接命中，且命中物就是全 App 最高质量副本，无需降级到 2/3/4。**

## 2. 转换（Pillow LANCZOS，只降不升）

母图 512×512 一次性载入 `RGBA`，逐密度 `resize(..., Image.LANCZOS)` 落盘。
**没有任何一档是从 48 放大出来的**，全部从 512 原图直接缩，避免二次重采样糊。

脚本 `cache\make-icons.py`（内容原样贴在这里，`cache\` 可清，公式不丢）：

```python
# project : hzpt-ridecode  /  usage: python cache\make-icons.py
import os
from PIL import Image

ROOT = r"C:\Users\winmer\Documents\ds4pj\hzpt-ridecode"
SRC = os.path.join(ROOT, "cache", "apktool-res", "res", "drawable-xxxhdpi", "shortcut.png")
DENSITIES = [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]
DOC_COPY = os.path.join(ROOT, "docs", "ic_launcher_master-512.png")

master = Image.open(SRC).convert("RGBA")
for bucket, px in DENSITIES:
    out_dir = os.path.join(ROOT, "src", "res", "mipmap-%s" % bucket)
    os.makedirs(out_dir, exist_ok=True)
    out = os.path.join(out_dir, "ic_launcher.png")
    if px > master.width:                      # 母图比目标小就保持原尺寸，不放大
        im = master.copy()
    else:
        im = master.resize((px, px), Image.LANCZOS)
    im.save(out, "PNG", optimize=True)
master.save(DOC_COPY, "PNG", optimize=True)
```

执行（沙箱禁止管道捕获 stdout，所以重定向到文件）：

```powershell
& "$py" cache\make-icons.py > cache\_make-icons.out.txt 2>&1
```

### 密度表（源文件侧）

| 目录 | 目标 | 实际 | 体积 | sha256 |
| --- | --- | --- | --- | --- |
| `src\res\mipmap-mdpi\ic_launcher.png` | 48 | 48×48 | 1905 | `53206821A2E24B36…E3030AB6E0` |
| `src\res\mipmap-hdpi\ic_launcher.png` | 72 | 72×72 | 2854 | `E93C6C606F23DBC6…92C41225` |
| `src\res\mipmap-xhdpi\ic_launcher.png` | 96 | 96×96 | 3744 | `C89764778D50D71B…1756906A` |
| `src\res\mipmap-xxhdpi\ic_launcher.png` | 144 | 144×144 | 5903 | `7933DCC2940A1051…7DA7E2B9` |
| `src\res\mipmap-xxxhdpi\ic_launcher.png` | 192 | 192×192 | 7809 | `AD0ACFB39D979032…2326D7DC` |
| `docs\ic_launcher_master-512.png`（**仅供核对，不进 APK**） | 512 | 512×512 | 15918 | `060FC06F4713A01B…C6BE205BC` |

> 尺寸链：**512 母图 → 192 / 144 / 96 / 72 / 48，全部 LANCZOS 单跳降采样**。
> 没有 512→192 之后再拿 192 去缩 144 的链式重采样。

### 关于「透明通道」

母图 `shortcut.png` 本身是**完全不透明**的（alpha 极值 255/255，透明像素 0 个），所以没有透明度可丢。
另外 aapt2 打包时对全不透明 PNG 做了 crunch，APK 内的这几个条目是 **RGB**（无 alpha 通道）——这是 aapt2 的
正常优化，不是我们丢了数据：源图本来就没有 alpha。**若以后换成带透明的图标（如 `bus_code.png`），alpha 会原样保留**，
脚本里 `convert("RGBA")` + LANCZOS 全程带 alpha 处理。

## 3. 清单接线 + 旧矢量清除

`src\AndroidManifest.xml` 的 `<application>`：

```diff
-        android:icon="@drawable/ic_launcher"
+        android:icon="@mipmap/ic_launcher"
+        android:roundIcon="@mipmap/ic_launcher"
         android:label="@string/app_name"
```

四条 `meta-data`（`xposedmodule` / `xposeddescription` / `xposedminversion` / `xposedscope`）**逐字未动**。

旧矢量 `src\res\drawable\ic_launcher.xml`（1324 B，sha256 `2A607564DE8C99D6…5B1F034D2`）已删除，
连空的 `src\res\drawable\` 目录一并清掉。删除前确认全工程只有清单第 27 行引用它，改向 `@mipmap/ic_launcher`
之后**全 src 无残留引用**（`Select-String ic_launcher` 只剩清单里的两行 mipmap 引用）。

## 4. 构建与自检（v1.4.0，未动版本号）

```powershell
\.\scripts\build.ps1 -Clean     # 实际调用：& .\scripts\build.ps1 -Clean > logs\_icon-build.txt 2>&1
```

> 两个坑，写下来：
> 1. 用 `powershell.exe`（5.1）跑会因 UTF-8 无 BOM 的中文注释 + GBK 代码页报 `Unexpected token '}'`；
>    **必须在 pwsh 7 里跑**。
> 2. `| Out-String` 之类管道会被沙箱拒（`\\.\pipe\... denied`），一律用 `>` 重定向到文件再 `Get-Content`。
>
> 另：`scripts\build.py` 的 `MODULE_VERSION` 本来就是 `1.4.0` / code `6`，本次**没有临时改版本号**，
> 因此也不需要"改回去"，产物直接写 `output\HZPT-RideCodeFix-1.4.0.apk`（覆盖旧产物）。

内置 `scripts\verify.py`：**PASS 115/115**。

### 五项断言（本次任务要求）

**① APK 内五个密度都在、尺寸正确** — 解开 APK 逐张实测：

```
res/mipmap-mdpi-v4/ic_launcher.png      48x48    1798 B
res/mipmap-hdpi-v4/ic_launcher.png      72x72    2709 B
res/mipmap-xhdpi-v4/ic_launcher.png     96x96    3522 B
res/mipmap-xxhdpi-v4/ic_launcher.png   144x144   5564 B
res/mipmap-xxxhdpi-v4/ic_launcher.png  192x192   7321 B
count = 5
```

（`-v4` 后缀是 aapt2 给 png 自动加的版本限定符，属正常；体积比源文件略小是 crunch 重编码。）

**② badging 指向新图标**

```
application-icon-160:'res/mipmap-mdpi-v4/ic_launcher.png'
application-icon-240:'res/mipmap-hdpi-v4/ic_launcher.png'
application-icon-320:'res/mipmap-xhdpi-v4/ic_launcher.png'
application-icon-480:'res/mipmap-xxhdpi-v4/ic_launcher.png'
application-icon-640:'res/mipmap-xxxhdpi-v4/ic_launcher.png'
application: label='HZPT 乘车码修复' icon='res/mipmap-mdpi-v4/ic_launcher.png'
```

`roundIcon` 同为 `@mipmap/ic_launcher`，resolve 到同一组 mipmap（badging 不单列 roundIcon，已在清单核对）。

**③ APK 里不再有旧 `res/drawable/ic_launcher.xml`**

```
res/drawable/ic_launcher.xml : ABSENT
any res/drawable/*ic_launcher*: none
```

**④ 其余条目未受影响**：`classes.dex`(108144B) / `assets/xposed_init` / `META-INF/xposed/{java_init.list,module.prop,scope.list}`
全在，`verify.py` 的 115 项（含"Xposed API 未打进包"、"scope 含目标包名"）全 PASS。

**⑤ 产物**

| 项 | 值 |
| --- | --- |
| 路径 | `output\HZPT-RideCodeFix-1.4.0.apk` |
| 大小 | **87177 B (85.1 KB)**（旧版 66365 B，+20.8KB 全是 5 张 PNG） |
| sha256 | `760FA8CFF84F051E1681A1863263DA38CFA237B0369477036704859557E594B1` |
| 侧车 | `output\HZPT-RideCodeFix-1.4.0.apk.sha256` 已同步为同一值 |
| 签名 | CN=Android Debug，verify OK（三个 `META-INF/xposed/*` 未受签名保护的 WARNING 是既有现象，非本次引入） |

## 5. 以后换图标怎么做

1. **找母图**：优先 `cache\apktool-res\res\drawable*\shortcut.*`（`shortcut` 只有 xxxhdpi 一份）；
   换别的快捷方式就改看 `res\xml\shortcuts.xml` 里对应 `<shortcut android:icon>`；
   小部件图标看 `res\layout\dt_widget_layout.xml` 的 `iv_shortcut`。
2. **确认它不是空壳**：`.xml` 若是 `<adaptive-icon>`，要顺 `foreground`/`background` 取真实 PNG；
   本项目 `shortcut` 是 PNG，无此问题。`.webp` 直接 `Image.open()` 即可（Pillow 原生支持，无需先转）。
3. **量尺寸**：`python -c "from PIL import Image;print(Image.open(r'路径').size)"`。母图 ≥192 才能供满五档；
   小于 192 时脚本会自动"保原尺寸给最高档"，不会放大出糊图。
4. **跑生成**：改 `cache\make-icons.py` 顶部 `SRC`，`python cache\make-icons.py`。
5. **构建自检**：`& .\scripts\build.ps1 -Clean`，然后照第 4 节的 ①②③ 三条命令复核
   （解包量尺寸 + `aapt2 dump badging` + 确认无 `res/drawable/ic_launcher.xml`）。
6. **别忘**：`docs\ic_launcher_master-512.png` 只是核对稿，**不要**放进 `src\res`——APK 里多一张 512 纯属浪费。

## 6. 本次改动的文件清单

| 文件 | 动作 |
| --- | --- |
| `src\res\mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}\ic_launcher.png` | 新增（5 个） |
| `src\res\drawable\ic_launcher.xml` | **删除**（旧矢量 1324 B） |
| `src\res\drawable\`（空目录） | 删除 |
| `src\AndroidManifest.xml` | 27–28 行：`icon` 改 `@mipmap/ic_launcher`，新增 `roundIcon` |
| `docs\ic_launcher_master-512.png` | 新增（核对稿，不进 APK） |
| `docs\08-icon.md` | 新增（本文） |
| `cache\make-icons.py` | 新增（生成脚本，cache 可清，代码已内联于本文 §2） |

未动：任何 `src\java\**`、`scripts\build.py`（`MODULE_VERSION` 未改）、`src\META-INF\**`、`src\assets\**`、
`src\res\values\**`、MailMaster。
