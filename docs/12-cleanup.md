---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-07
status: active
summary: v1.7.0 收尾清理清单：删掉 T2-C/T2-D/T2-F/T3-E 四条从未命中的实验层与全部死代码，逐项记录「删了什么 / 为什么 / 影响哪些文件 / 怎么回退」，并给出删前删后的类数·代码行·APK 体积·扫描项数对比
env: Windows 11 / JDK 21 / LSPosed API 102 + legacy 双入口 / 无 Gradle 构建 / 无 git（本工程未初始化版本控制）
---

# 12 · 收尾清理（v1.7.0）

> **后续（v1.8.0）**：本文保留「T1-C 是备用保险」的表述，那是 1.7.0 当时的结论。
> 1.8.0 已把 T1-C **整层删除**（真机从未触发 + 成因假设是错的），见 **`13-drop-t1c.md`**。

> 一句话：**1.6.0 的功能一个没动，只删掉了「当年猜错留下的 4 条实验层」和它们带出来的死代码**，
> 扫描项 11 → 7，`output\` 只留终版，自检从 154 项涨到 **170 项全 PASS**（新增的 16 项全是
> 「已删的东西不许复活」的反向断言与项数断言）。

判断依据是真机日志 `logs\lsposed-20261207-1206\log\modules_2026-12-07T11-05-27.168457.log`：

| 层 | 真机命中情况 | 结论 |
| --- | --- | --- |
| **T1-A** `CarYardsActivity#onEventMainThread(ib.z)` + 2 个兄弟页 | 命中 | **保留（有效）** |
| **T1-B** `AYardPassFragment$d#onError(Req)` 的 1006 | 命中 | **保留（有效）** |
| **T1-C** 会话自愈（`SessionRefresh`，B 层内联） | `c.a#a(token)` 返回 `true`、从未触发自愈 | **保留（备用保险，代码一行没动）** |
| **T1-G** `mb.j#c()` 阻断后台超时重启 | `T1-G: 阻断后台超时重启 (top=CarYardsActivity…)` 多次命中 | **保留（真凶修复）** |
| TRACE 观测层（19 点，只读） / PROBE 环境探针 | 正常 | **保留** |
| **T2-C** `c.a#a(String)` 恒 true | **一次都没命中** | **删除** |
| **T2-D** `ac.m0#b()` 恒 false（强制 H5） | **一次都没命中** | **删除** |
| **T2-F** `mb.k#d()` 恒 false（视为已登录） | **一次都没命中** | **删除** |
| **T3-E** `mb.h#C0()` 置空（回首页门面） | **一次都没命中**，且**会破坏正常返回导航** | **删除** |

---

## 1. 前后对比（同一台机器、同一套工具链，`.\scripts\build.ps1 -Clean` 全流程）

| 指标 | 1.6.0（清理前） | 1.7.0（终版） | 变化 |
| --- | --- | --- | --- |
| 扫描项（`Targets.TARGETS`） | 11 | **7** | −4（T2-C / T2-D / T2-F / T3-E） |
| 业务层 | T1-A / T1-B / T2-C / T2-D / T2-F / T3-E / T1-G + PROBE + TRACE | **T1-A / T1-B / T1-C / T1-G + PROBE + TRACE** | 只剩真机验证有效的那几层 |
| 源码文件数 | 22 | 22 | 0（没有新增/删除**类文件**） |
| 源码非空行 | 8,635 | **8,499** | −136 |
| dex ClassDef（定义类） | 80 | 80 | 0（只删成员，没删类） |
| dex 字符串池 | 2,176 | **2,123** | −53（层号/条目 id/常量名/告警文案） |
| `classes.dex` | 160,088 B | **156,164 B** | −3,924 B（−2.5%） |
| **APK** | 111,753 B | **107,657 B** | **−4,096 B（−3.7%）** |
| `verify.py` 检查项 | 154 PASS | **170 PASS** | +16（反向断言 + 项数 + 无悬空引用 + mipmap） |

终版产物：`output\HZPT-RideCodeFix-1.7.0.apk`（107,657 B）
sha256 `8d5f0d23d605b41f9dcb40b149d0a7ed32d91eea1da48934801630251854c5f2`

---

## 2. 删除清单（逐项：删了什么 / 为什么 / 影响哪些文件 / 怎么回退）

> **回退总则**：本工程**没有 git**（工作区里没有 `.git`，见 §6），所以每条都给了可直接粘回去的
> 「还原块」。还原后**必须重建**（`.\scripts\build.ps1 -Clean`），`verify.py` 会立刻告诉你
> 有没有漏改（它会断言「已删标识符不许出现在源码与 dex 里」——所以还原时记得同步删掉
> `verify.py` §4/§7 里对应的反向断言，否则自检会红，这是**故意的**）。

### 2.1 T2-C `c.a#a(java.lang.String)Z` 恒 true（SDK token 校验旁路）

- **删了什么**：`Targets.LAYER_C`、`Targets.ENABLE_C`、`TARGETS` 里的 `"C.token.bypass"` 条目。
- **为什么**：真机一次都没命中；即便打开，它也只是「跳过本地 token 一致性校验」，
  会让 SDK 拿旧 KeyBean 继续取码，`serverPubKey` 为空时还会撞 `SDKErr1002`（docs/05 §4 已证伪）。
  A/B/T1-G 三层已经压住了现象，这条**已验证不需要**。
- **影响文件**：`src\java\com\hzpt\ridecode\Targets.java`（其余文件从未引用它）。
- **还原块**（粘回 `LAYER_TC` 之后 / `TARGETS` 里 `G.bg.splash.restart` 之前即可）：

```java
    /** SDK token 校验旁路层（默认关，有副作用）。 */
    public static final String LAYER_C = "T2-C";
    public static final boolean ENABLE_C = false;
```

```java
            Target.force(
                    "C.token.bypass",
                    LAYER_C,
                    "绕过 SDK token 一致性校验（默认关）",
                    "c.a", "a", new String[]{"java.lang.String"},
                    true, ENABLE_C, MODE_FORCE_TRUE,
                    "报告 §4-C：c/a.smali:3262 的 a(String)Z 是 1006 的判定点。默认关：掩盖根因。"),
```

### 2.2 T2-D `ac.m0#b()Z` 恒 false（强制走 H5）

- **删了什么**：`Targets.LAYER_D`、`Targets.ENABLE_D`、`TARGETS` 里的 `"D.h5.force"` 条目。
- **为什么**：一次都没命中；它属于「换实现路径」而不是「修当前路径」，前提是本地 Greendao 里
  H5 url（`fb.a.B`）非空，否则 `loadUrl("?token=…")` 直接白屏 —— 风险高于收益。
- **影响文件**：`Targets.java`。
- **还原块**：

```java
    public static final String LAYER_D = "T2-D";
    public static final boolean ENABLE_D = false;
```

```java
            Target.force(
                    "D.h5.force",
                    LAYER_D,
                    "强制走 H5 分支，绕开一码通 SDK（默认关）",
                    "ac.m0", "b", new String[0],
                    true, ENABLE_D, MODE_FORCE_FALSE,
                    "报告 §4-D：恒 false 后 AYardPassFragment#E3() 走 C4() → BridgeWebView。"
                            + "前提：fb.a.B 的 H5 url 非空，否则白屏。"),
```

### 2.3 T2-F `mb.k#d()Z` 恒 false（强制视为已登录）

- **删了什么**：`Targets.LAYER_F`、`Targets.ENABLE_F`、`TARGETS` 里的 `"F.login.always"` 条目。
- **为什么**：一次都没命中；`LoginState` 早就用 `!mb.k#d()` 判登录态，改它的返回值没有意义
  （真机日志里登录态判定一直是对的）。
- **影响文件**：`Targets.java`。
- **还原块**：

```java
    public static final String LAYER_F = "T2-F";
    public static final boolean ENABLE_F = false;
```

```java
            Target.force(
                    "F.login.always",
                    LAYER_F,
                    "强制视为已登录（默认关）",
                    "mb.k", "d", new String[0],
                    true, ENABLE_F, MODE_FORCE_FALSE,
                    "报告 §4-F：mb.k#d()Z 读 user_id，==0（未登录）时返回 true。默认关。"),
```

### 2.4 T3-E `mb.h#C0()V` 置空（回首页门面）—— **这条最危险，必须彻底消失**

- **删了什么**：
  1. `Targets.LAYER_E` / `Targets.ENABLE_E` / `Targets.KIND_E_BLANK_HOME` / `TARGETS` 里的 `"E.home.blank"` 条目；
  2. `HookImpl.eBlankHome(...)` 整个方法 + `beforeSkip` 里对应的 `case`；
  3. `ScanReport.toText()` 里「⚠️ 诊断模式：T3-E …」那一段启动告警；
  4. `Bootstrap.run()` 里「T3-E 已启用…」的启动期 WARN。
- **为什么**：一次都没命中；它会把**用户主动返回**也一起吞掉（正常返回导航被破坏），
  是个只能人工打开、打开就伤人的诊断开关。真凶（T1-G）已经定位并修好，它没有存在理由。
- **影响文件**：`Targets.java`、`HookImpl.java`、`ScanReport.java`、`Bootstrap.java`。
- **还原块**（4 处缺一不可，`KIND_E_BLANK_HOME` 的**数值必须是 3**、并把 `KIND_G_BG_RESTART` 让回 4）：

```java
    public static final String LAYER_E = "T3-E";
    public static final boolean ENABLE_E = false;
    public static final int KIND_E_BLANK_HOME = 3;     // 同时把 KIND_G_BG_RESTART 改回 4
```

```java
            Target.skip(
                    "E.home.blank",
                    LAYER_E,
                    "置空「回首页」门面（仅诊断，会破坏返回导航）",
                    "mb.h", "C0", new String[0],
                    true, ENABLE_E, KIND_E_BLANK_HOME,
                    "报告 §4-E：mb.h#C0()V 方法体只有 ARouter.build(\"/main/main\").navigation()。"),
```

```java
                case Targets.KIND_E_BLANK_HOME:
                    return eBlankHome(t, m);
```

```java
    private static boolean eBlankHome(Targets.Target t, Method m) {
        if (!isVoid(t, m)) {
            return false;
        }
        observe(t, "C0()", "-", "skip", "回首页门面已置空 —— 正常返回导航也会被吞（仅诊断用）");
        warnOnce(t, "blank", simpleName(t.className) + "#" + m.getName() + " 已被置空。");
        return true;
    }
```

### 2.5 死代码（成员级：无人引用，删了不改变任何行为）

| # | 删除项 | 所在文件 | 为什么它死了 | 回退方式 |
| --- | --- | --- | --- | --- |
| 1 | `Targets.byId(String)` | `Targets.java` | 全模块零调用（日志/诊断都直接用 `TARGETS` 遍历） | 需要时按 4 行循环重写 |
| 2 | `Targets.PREF_BACKGROUND_TIME` | `Targets.java` | 「只登记不读写」的常量，零引用；键名与语义已写在 G 层 note 里 | 加回 `public static final String PREF_BACKGROUND_TIME = "background_time";` |
| 3 | `Targets.PREF_SHOW_SPLASH_INTERVAL` | `Targets.java` | 同上 | 加回 `= "show_splash_interval_time";` |
| 4 | `Targets.TARGET_VERSION_CODE` / `TARGET_VERSION_NAME` | `Targets.java` | 零引用（「App 已更新」判定用的是 `PackageManager` 读到的真实版本）；基线事实改成注释 | 加回两个常量 |
| 5 | `ScanReport.entryOf(String)` | `ScanReport.java` | 零调用（旧「摘要 Toast 挑 A/B/C/D」的残留） | 按 id 遍历 `mEntries` 重写 5 行 |
| 6 | `ScanReport.selfChecks()` / `traceChecks()` / `envProbes()` | `ScanReport.java` | 三个列表访问器零外部调用（`toText()` 直接用字段） | 各加回 3 行 getter |
| 7 | `ScanReport.createdAtMs` | `ScanReport.java` | 零引用（报告生成时刻没人读） | 加回一行 `public final long` |
| 8 | `ScanReport.Entry` 的 **7 参数兼容构造器** | `ScanReport.java` | 零调用（现存调用点全是 9/11 参数版） | 按原签名加回，内部转调 9 参数版 |
| 9 | `ScanRunner.isRunning()` | `ScanRunner.java` | 零调用 | 加回 3 行 |
| 10 | `ScanRunner.Summary.titleText()` | `ScanRunner.java` | 零调用（标题由 `ScanDialog` 自己按状态着色后写） | 加回 3 行 |
| 11 | `ScanDialog.EARLY_DEATH_MS` | `ScanDialog.java` | 常量定义了但没参与比较（存活时间是直接打印的），零引用 | 加回常量 |
| 12 | `State.popupEnabled()` / `State.setPopupEnabled()` / `State.KEY_POPUP_ENABLED` | `State.java` | **与 ModulePrefs 重叠**：v1.5.0 起就只是 `ModulePrefs.scanPopup()/set()` 的空壳转发，且零调用 —— 按「重叠则合并到 ModulePrefs」处理，现在 `KEY_SCAN_POPUP` 是唯一定义 | 若要回退：删掉 `ModulePrefs` 中的门控并恢复转发（**不建议**，会回到两套开关） |

### 2.6 文案 / 计数 / 前缀收口（不是删代码，但同一批改动）

1. **扫描项数 11 → 7**：`Bootstrap`（`SCAN:` 日志说明）、`Hooker.targetCount` 注释、
   `ScanRunner`（`/ 11` → `/ 7`）、`ScanDialog`（`正在检查 3 / 7`）、`verify.py` 断言标签、`docs/09`。
2. **去掉所有已删层的名字**：`ScanReport.Entry.layer` 注释、`Targets.Target.layer` 注释、
   `docs/01` §13 表、`docs/02` §7.1 表、`docs/05` §4、`docs/06` §6 都改成
   「已验证不需要 / 已移除，原因见 docs/12」。
3. **日志前缀统一**（`adb logcat -s HZPT` 一眼分类）：

| 前缀 | 谁打的 | 例子 |
| --- | --- | --- |
| `SCAN:` | 扫描结论与扫描流水线 | `SCAN: ✅[T1-A] FOUND …`、`SCAN: —— 本轮共 7 项…`、`SCAN: target B.sdk.1006 => 已挂钩` |
| `TRACE:` | 观测层（只读） | `TRACE: #000123 T.home.C0 => … ENTER` |
| `T1-A:` / `T1-B:` / `T1-C:` / `T1-G:` | 四个业务层的命中与判定 | `T1-G: 阻断后台超时重启 (top=CarYardsActivity…)`、`T1-A observed … acting=skip` |
| `PROBE:` | 链路探针（`probe.splash.onCreate`） | 观测行同样以层号开头 |
| `entry:` | 设置页入口注入 | `entry: 方案 A 注入成功 · 行=…` |
| `panel:` | 模块设置面板 | `panel: 开关 blockBgRestartEnabled = true` |
| `bootstrap:` / `inject:` / `login:` / `prefs:` / `toast:` / `dialog:` / `scan:` / `history:` / `env:` / `hook:` / `legacy:` / `modern:` | 系统级流水线 | `inject: [1/3] …已挂钩` |

> 原先散落的无前缀行（`target …`、`hit …`、`挂钩失败 …`、`钩子体异常已放行 …`）已全部收进上面
> 的家族：扫描相关的进 `SCAN:`，钩子相关的以**层号**开头，入口相关的进 `bootstrap:`/`hook:`。

---

## 3. 一致性收口（任务 2 的验收点）

| 检查 | 做法 | 结果 |
| --- | --- | --- |
| 已删层名字是否还在 UI / 日志里 | 全仓 grep `T2-C|T2-D|T2-F|T3-E|ENABLE_[CDEF]|KIND_E_BLANK_HOME` | 只剩 **4 处文档性注释**（`Targets.java` 3 处：头注释/`MODE_FORCE_*` 说明/目标表说明；`HookImpl.java` 1 处：头注释），**代码与文案 0 处**；`verify.py` 对 dex 做反向断言（14 项） |
| 扫描项数断言 | `verify.py` §7 直接数 `Targets.java` 里成行的 `Target.skip/observe/force(` | 7，PASS |
| 无悬空引用 | `verify.py` §7 断言 13 个已删标识符在**源码**里彻底消失 | PASS |
| 非静态内部类（d8 8.2.2 会 NPE） | 逐文件 `^\s*(…)?class ` 扫描 | 全部 `static final class` / `interface`，0 个非静态内部类 |
| `Targets` 每条是否指向真实类/方法 | `cache\apktool-full` 复核 + 真机日志命中 | A 主项/B/G/PROBE 均命中；`A.doublebus` 按设计 MISSING（3.5.14 无此方法，optional）；`A.paybus`/`A.buscode` 存在 |
| 日志前缀统一 | 全仓 grep `Log.[iwe]\("` 后目视 | 0 条无前缀行 |

---

## 4. 刻意保留（**不是**死代码，别再删）

| 保留项 | 它现在看着「没人用」，但必须留的理由 |
| --- | --- |
| `Target.force(...)` + `MODE_FORCE_TRUE/FALSE/INT/STRING` + `Hooker.decide()` 那套 | 这是 `Targets` 的**填表契约**：`docs/01` §3 的「挂钩点怎么填」第 5 条讲的就是它。删了它，「恢复一条实验开关」会从「加 8 行表项」变成「改 3 个类的框架」——与本次收尾的目的相反。已在本版注释里写明「当前无条目使用、刻意保留」。 |
| `ScanReport.STATUS_DISABLED` / `REASON_DISABLED` / ⚪DISABLED 显示分支 | 常量关闭机制对 `ENABLE_A/B/G/PROBE/TRACE` **仍然有效**（只是当前全为 true），不是「只为已删层服务」。 |
| `Trace` 的 19 个追踪点、`T.bg.restart suppressed` | 取证层，只读；`T.bg.restart` 是 T1-G 阻断时补的**合成打点**（不在 `TRACE_POINTS` 里，属设计）。 |
| `PROBE` 探针、`SessionRefresh`、`TopActivity`、`Notifier`、`ModulePrefs`、`ScanRunner`/`ScanDialog`、`SettingsEntry`/`SettingsPanel`、双入口 + `HookApi` 门面 | 任务明令保留；而且它们各自是真机验证过的可见能力。 |

---

## 5. 想恢复某条实验性开关？照这个配方（3 步，别再发明流程）

1. **加常量 + 加表项**（以 T2-C 为例，见 §2.1 的还原块）：`LAYER_C` / `ENABLE_C=false` 是给人看的；
   真要**打开**就把它写成 `true`（构建期常量），或者干脆接一个 `ModulePrefs` 运行时开关。
2. **确认钩子语义**：
   - 「强制返回值」型（T2-C / T2-D / T2-F）→ `Target.force(..., MODE_FORCE_*)`，
     钩子体不用写（`Hooker.TargetCallback.decide()` 会校验返回类型，类型不符自动降级为观察）；
   - 「短路 void 方法」型（T3-E 这种）→ `Target.skip(..., KIND_*)` + 在 `HookImpl.beforeSkip`
     里加一个 `case` 和对应方法（**只允许对 void 方法短路**，铁律 2）。
3. **同步自检**：把 `verify.py` §7 的 `gone` 列表里对应名字**删掉**，并在 §4 的 `checks` 里
   加一条「层号字符串在包内」断言；否则自检会红（这正是防「删了一半又悄悄回来」的机制）。
   改完 `.\scripts\build.ps1 -Clean`，看 `verify` 是否全 PASS，再上真机看 `adb logcat -s HZPT`
   里该层有没有 `acting=skip` / `hit` 行。

> 提醒：`T3-E` 这类「置空回首页」的开关**默认必须是 false 且只能人工打开**——它会破坏正常返回导航。

---

## 6. 产物整理与回退依据（为什么没有 git 也能回退）

- **`output\` 只留终版**：`HZPT-RideCodeFix-1.7.0.apk` + `.sha256`。
- **历史产物全部保留**（不删，留证据）：`archive\builds-20261207\` 里有 1.0.0 / 1.1.0 / 1.1.1 /
  1.2.0 / 1.3.0 / 1.4.0 / 1.5.0 / **1.6.0** 的 apk 与 `.sha256`（1.6.0 是本次清理的**行为基线**，
  要对比「清理前后行为是否一致」，装它即可）。
- **本工程未初始化 git**：`hzpt-ridecode\` 与工作区根都没有 `.git`，所以不能用 `git revert`。
  回退依据 = 本文档 §2 的**逐条还原块** + `archive\builds-20261207\HZPT-RideCodeFix-1.6.0.apk`
  （行为对照）+ `docs\01/02/05/06/07` 里保留的原始分析（为什么当初会加这些层）。
- 想以后能 `git revert`：`git init && git add -A && git commit -m "v1.7.0 收尾基线"` 即可，
  但**要先确认 `cache\debug.keystore` 不进库**（`.gitignore` 至少写 `cache/ logs/ output/`）。

---

## 7. 这次清理**没有**改变什么（行为契约）

- A / B / T1-C / T1-G 的**判定逻辑一字未改**：`HookImpl.aEvent / bSdk1006 / gSuppressRestart` 的
  分支、阈值、`LoginState`/`TopActivity`/`ModulePrefs` 的门控顺序全同 1.6.0，只改了日志前缀。
- 扫描界面：仍是「扫描中一行进度 + 完成后只列失败项 + 可选未命中折叠」；只是总数从 11 变 7。
- 设置面板：仍是「状态 / 操作 / 四个开关 / 底部日志指引」，四个开关键名与默认值不变。
- 真机复核方式：装 `archive\builds-20261207\HZPT-RideCodeFix-1.6.0.apk` 与
  `output\HZPT-RideCodeFix-1.7.0.apk` 各跑一遍同一路径，`adb logcat -s HZPT` 里
  `T1-A/T1-B/T1-G` 的判定行应逐字一致（差异只在 `SCAN: —— 本轮共 7 项` 与层号前缀）。
