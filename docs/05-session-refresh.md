---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-07
status: stale
summary: 杭州公共交通 3.5.14「SDKErr1006」的静态成因分析（KeyBean/appToken 对齐语义 + OneCard 生命周期）。§1–§2 的静态证据仍然成立；§3 起的 T1-C「主动刷新会话」施工图**已于 v1.8.0 随整层删除**（见 13-drop-t1c.md）
env: Windows 11 / apktool 2.x（smali 直读）；只读静态分析，未改 APK、未安装、未连设备
---

# 05 — SDKErr1006 的静态成因 · ~~会话刷新挂钩设计（T1-C）~~

> ⚠ **本文的状态：§1–§2 仍然成立，§3 起的施工图已废弃。**
>
> **v1.8.0 已把 T1-C 会话自愈整层删除**（`13-drop-t1c.md`）。原因不是代码写错，而是**前提错了**：
> 本文 §1.1 那句「杀进程重开之所以"就好"，是因为新进程必然新建 `OneCard`」是**误读**。
> 用户的实际观测是：**冷启动直达码页会失败（跳回首页）；先正常启动过一次、再进码页就能出码**。
> 得到码的原因是「这次进程里 SDK 已经初始化过」，不是「把进程干掉」。
> 真机日志也印证了这一点：1006 判定点 `c.a#a(token)` 返回 `true`（token 从来是一致的），
> 所以「重建 OneCard 让 KeyBean 与 token 重新对齐」这条自愈一次都没触发过。
>
> 保留下来的价值：§1–§2 的静态证据（1006 的三个产生点、KeyBean 无 TTL、`OneCard` 只被
> `AYardPassFragment.b4()` 懒创建）仍然是理解这条链路的最好材料，`docs/02`、`docs/07` 仍在引用。

> §1–§5 是**静态分析 + 方案设计**；§6 是 v1.2.0 的**实现对照**（施工图 → 实际代码 → 差异）。
> 全部路径相对项目根 `C:\Users\winmer\Documents\ds4pj\hzpt-ridecode`，行号以 `cache/apktool-full/` 下 apktool 反编译产物为准。
> 与 `docs/02-analysis.md`（下称"02"）的关系：**02 的入口链路与失败出口仍然成立**；本文修正 02 的三处错误结论（见 §2.0），并给出 02 明确留白的"时间维度成因"。

---

## 1. 结论

### 1.1 一句话

**`SDKErr1006` 的判定式是"落盘 KeyBean 里的 `appToken`（= 上一次 `OneCard.init` 成功时的 token 快照）是否 `equals` 当前传入的 `user_token`"——它不是登录态判断，而是"上一次对齐之后的 token 是否变过"的判断；而一码通 SDK 在整个 App 里唯一的一次性状态修复入口是 `OneCard` 的构造函数里那一句 `KeyManager.saveKey()`，App 又只在 `AYardPassFragment.b4()` 里懒创建 `OneCard`（`f == null` 才 new）。所以只要 `OneCard` 实例、进而 KeyBean 的本地密钥态在进程生命周期内失效一次，这个进程就再也不会自愈；杀进程重开之所以"就好"，是因为新进程必然新建 `OneCard` → 重跑 `saveKey()` + 全新 `b4()`→`t3()`→`init()` 阶梯，把 KeyBean 与当前 `user_token` 重新对齐。**

一句话版本：**不是"活久了 token 过期"，而是"活久了 SDK 的本地密钥态坏了、而修复它只发生在进程/页面重建的那一刻"。**

### 1.2 三段归因（按可证程度排序）

| # | 论断 | 可证程度 |
| --- | --- | --- |
| a | 1006 = `KeyBean.appToken != 传入 token`（或 KeyBean 文件不存在/JSON 解析为 null）；KeyBean **无 TTL 字段**，文件名 `serverPub.txt` 是**编译期常量**，不存在"按时间/按进程重算" | **静态已证**（§2.1） |
| b | KeyBean 只在 `init` 成功时被覆盖写入，写入值 = 那一次 `InitParams.getToken()`；全 APK 只有 `AYardPassFragment#t3()` 会调 `init`，只有 `b4()` 会 `new OneCard` → **App 侧不存在任何启动期/后台/推送期的对齐逻辑** | **静态已证**（§2.2） |
| c | "进程活久了才坏"的具体触发：`OneCard` 是 fragment 字段、随 fragment 存活；`onResume` 复活复用同一实例（不再 new，不再 `saveKey()`），而热态下 `getQrCodeStatus` 可被本地密钥态满足、不再走网络也不再走 `t3()` 重初始化，于是第一次触到 token 比对的就是 `getQrCode` → 落到会 `finish()` 的 `$d#onError` | **推断（有强证据）**（§2.3、§5-2/§5-3） |

---

## 2. 证据链

### 2.0 先修正 02 的三处结论（本文重跑后的差异）

| 02 的位置 | 02 的说法 | 本文结论（证据） |
| --- | --- | --- |
| 02 §3.2 末尾"正常从首页进时，App 已经在 `SplashActivity#R4()` → `checkPermissionAndInitSDK` 做过初始化" | Splash 会初始化一码通 SDK | **错。全 APK 只有一处 `new OneCard`、一处 `OneCard.init`，都在乘车码页内**（§2.2 证据 E2-1/E2-2）。Splash 与登录流程**完全不碰**一码通 SDK，所以"从首页进"和"从快捷方式进"在 SDK 会话态上**没有任何区别**——真正的差别只在 §2.3 的进程/实例生命周期 |
| 02 §6.2 最后一行"`mb.a#U()/V()/T()/W()` 由服务端下发，冷启动直达时可能为空" | appId/appKey 等可能为空 | **错，全是硬编码常量**（§2.2 证据 E2-4）：`U()="123123123123"`、`V()="3B3ACEE9…C432"`、`W()="6CF750E2…26F1"`、`T()="BUS_APP"`。`InitParams` 永远构造得出来，不必再查 |
| 02 §2.3 流程图"`getQrCodeStatus` onError → `t3()`" | 状态查询失败的 1006 会走 `$b#onError` 自愈 | **部分错**：`c.a#a(String,OneCard$e)`（=`getServerCardStatus` 路径）命中 1006 时**只上报日志，不回调 `onError`**（§2.1 证据 E1-5）。即"1006 在状态阶段被静默吞掉"，不会触发 `t3()` 自愈——这是故障不可自愈的直接原因之一 |

### 2.1 `SDKErr1006` 的定义：只有三个产生点，且都在 `c.a` 的**网络**路径里

**E1-1｜判定式全文**（`cache/apktool-full/smali/c/a.smali:3262-3476`，`public final a(Ljava/lang/String;)Z`）

```smali
3262 .method public final a(Ljava/lang/String;)Z
3266     iget-object v0, p0, Lc/a;->a:Landroid/content/Context;
3268     sget-object v1, Lcn/yimatong/app/FileConstant;->serverPubkey:Ljava/lang/String;
3270     invoke-static {v0, v1}, Lcn/yimatong/business/KeyManager;->isExists(...)Z
3276     if-eqz v0, :cond_12            # ← KeyBean 文件不存在
3277     const/4 v1, 0x0
...
3296     if-nez v0, :cond_0              # ← JSON 解析成 null（3262 之后的 GsonUtil.fromJson）
3298     return v1                      #    → 返回 false
3302     invoke-virtual {v0}, Lcn/yimatong/bean/KeyBean;->getAppToken()Ljava/lang/String;
3306     invoke-virtual {v2, p1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
3310     if-nez p1, :cond_1             # ← appToken != 传入 token
3312     return v1                      #    → 返回 false
...
3316-3467  (若 B.b.e/b/f/c/d/g/i/h 为空，则从 KeyBean 回填这些静态字段)
3470     const/4 p1, 0x1
3472     return p1                     # → true
3474     :cond_12
3475     return v1
3476 .end method
```

三个失败出口：① KeyBean 文件不存在；② JSON 解析为 null；③ `appToken != token`。**没有时间戳、没有 TTL、没有签名有效期比对。**

**E1-2｜1006 的三个产生点，全部在 `c.a` 的私有网络方法内**

| 行 | 所在方法 | 对应 SDK 语义 | 命中后行为 |
| --- | --- | --- | --- |
| `smali/c/a.smali:2793-2824` | `a(String, Lcn/yimatong/OneCard$c;)` | `OneCard$c` 实现 `OnAutoDataListener`，其 `EnclosingMethod = OneCard;->getQrCodeData(...)` → **取码链路** | `2804 setCode("SDKErr1006")` → `2809 setMsg("用户已切换或未初始化，请重新初始化")` → **`2815 p2.onError(v0)` 有回调** |
| `smali/c/a.smali:3001-3029` | `a(String, Lcn/yimatong/OneCard$e;)` | `OneCard$e` 实现 `OnCardStatusListener`，`EnclosingMethod = OneCard;->getServerCardStatus(...)` → **卡状态链路** | `3012 setCode("SDKErr1006")` → `3022-3027` 只拼错误日志并上传 → `3029 return-void`，**无 `onError` 回调** |
| `smali/c/a.smali:2675` | `a(ErrorLogBean, String)` | 错误日志上传前的前置校验 | 仅影响日志上传 |

> 关键：`c.a#a(String)Z` 的**全部调用者只有这 3 处**（全工程检索 `Lc/a;->a(Ljava/lang/String;)Z` 命中数 = 3）。因此 **"本地查询卡状态"这条路径在结构上不可能产出 1006**；能产出 1006 的必然是发起了网络请求。

**E1-3｜两个 1006 分支的行为差异（这就是"能自愈"与"必死"的分界）**

```smali
# 取码链路：有回调 → 落到 AYardPassFragment$d#onError → finish
smali/c/a.smali:2815    invoke-virtual {p2, v0}, Lcn/yimatong/OneCard$c;->onError(Lcn/yimatong/bean/Req;)V
smali/c/a.smali:2822    invoke-virtual {p0, p1, p2, v1, v0}, Lc/a;->a(String,String,String,String)V   # 上报

# 卡状态链路：无回调 → 静默 return
smali/c/a.smali:3022    const-string p2, "findCardStatus"
smali/c/a.smali:3027    invoke-virtual {p0, p1, p2, v0, v1}, Lc/a;->a(String,String,String,String)V
smali/c/a.smali:3029    return-void        # ← 注意：3022 的 new-instance p2 覆盖了入参 p2（监听器），永不回调
```

**E1-4｜KeyBean 没有 TTL 字段，文件名是编译期常量**

```smali
# smali/cn/yimatong/bean/KeyBean.smali:7-25 —— 全部 10 个字段，均为 String，无 long/时间/timestamp
.field public appKey:Ljava/lang/String;      .field public appPriKey:Ljava/lang/String;
.field public appToken:Ljava/lang/String;    .field public authCode:Ljava/lang/String;
.field public channel:Ljava/lang/String;     .field public codePirKey:Ljava/lang/String;
.field public codePubKey:Ljava/lang/String;  .field public exChangeKeyPriSM2:Ljava/lang/String;
.field public serverPubKey:Ljava/lang/String; .field public uToken:Ljava/lang/String;

# smali/cn/yimatong/app/FileConstant.smali:23
.field public static serverPubkey:Ljava/lang/String; = "serverPub.txt"
```

且全 APK 对该字段**只有 `sget-object`（7 处），0 处 `sput-object`** → 文件名不会被运行期改写，不存在"密钥文件按进程/时间重命名"导致恒失败的可能（若那样冷启动也必失败，与实测矛盾）。

**E1-5｜KeyBean 的清空器存在，但只有一个触发点**

```smali
# smali/cn/yimatong/util/Utils.smali:267-294  —— 把 appToken/codePubKey/codePirKey 置 null 后回写
.method public static clearAppTokenAndCodeKey(Landroid/content/Context;)V
270     invoke-static {p0}, Lcn/yimatong/business/KeyManager;->getKeyBean(Landroid/content/Context;)Lcn/yimatong/bean/KeyBean;
278     invoke-virtual {v0, v1}, Lcn/yimatong/bean/KeyBean;->setAppToken(Ljava/lang/String;)V      # v1 = null
280     invoke-virtual {v0, v1}, Lcn/yimatong/bean/KeyBean;->setCodePubKey(Ljava/lang/String;)V
282     invoke-virtual {v0, v1}, Lcn/yimatong/bean/KeyBean;->setCodePirKey(Ljava/lang/String;)V
290     invoke-static {p0, v1}, Lcn/yimatong/business/KeyManager;->saveText(...)V
```

唯一调用点：`smali/c/a.smali:1235`，位于 `a(RequestBean, OnCardStatusListener, String)`（查询卡状态）里 `Error1002 / Error50003` 分支内 —— 即**服务端拒绝这张卡时，SDK 会主动把本地 appToken 清成 null**。注意这会制造出"`getAppToken()` 返回 null → `null.equals(token)`"的状态，是 E1-1 里 `3306` 的 NPE 风险来源之一。

**E1-6｜`cn.yimatong` 核心方法体被网易易盾虚拟化（静态不可读的硬边界）**

```smali
# smali/cn/yimatong/OneCard.smali:141-185 —— 方法体只剩一个 opcode 分派
.method public static bridge synthetic -$$Nest$mdoRecursion(...)V
146     new-array v0, v0, [Ljava/lang/Object;   # v0=7
150     aput-object p0, v0, v1
...
164     invoke-static {p0}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;   # opcode 0x7
182     invoke-static {v0}, Lcom/netease/nis/sdkwrapper/Utils;->rL([Ljava/lang/Object;)Ljava/lang/Object;
```

`OneCard.getQrCode / getQrCodeStatus / getLocalQCodeStatus / getServerCardStatus / init / removeAllCache`、`KeyManager.isExists/getText/saveText/saveKey/getKeyBean` 全部是这种形态。**因此"本地 vs 服务端"的选择策略、以及 `saveKey()` 到底写什么，静态无法读出**——本文凡涉及这两点均标注为推断，并列入 §5 真机清单。

### 2.2 唯一的初始化点：只在乘车码页内，且随页面实例重建

**E2-1｜全 APK 只有一处 `new OneCard`**

`smali_classes5/com/dtchuxing/dt_car_yard/ui/yard/widget/hzbuscode/AYardPassFragment.smali:1023-1070`（`public final b4()V`）

```smali
1029     iput-boolean v0, p0, ->o:Z         # o = false（退出 H5 兜底态）
1032     invoke-virtual {p0}, BaseMvpFragment;->showLoading()V
1042     iget-object v0, p0, ->f:Lcn/yimatong/OneCard;
1044     if-nez v0, :cond_0                 # ★ 只有 f == null 才重建 SDK 实例
1047     new-instance v0, Lcn/yimatong/OneCard;
1049     invoke-virtual {p0}, Fragment;->getContext()Landroid/content/Context;
1053     invoke-direct {v0, v1}, Lcn/yimatong/OneCard;-><init>(Landroid/content/Context;)V
1055     iput-object v0, p0, ->f:Lcn/yimatong/OneCard;
1059     :cond_0
1061     iget-object v1, p0, ->g:Ljava/lang/String;      # ★ 传入的 token = 字段 g
1067     invoke-virtual {v0, v1, v2}, Lcn/yimatong/OneCard;->getQrCodeStatus(String,OnQCodeStatusListener;)V
```

**E2-2｜全 APK 只有一处 `OneCard.init`，在 `t3()` 里**

```smali
# AYardPassFragment.smali:1530-1602  public final t3()V
1534     new-instance v0, Lcn/yimatong/bean/apprequest/InitParams;
1543-1547 invoke-virtual {mb.a.N()}, Lmb/a;->U()  → setAppId(...)
1550-1552 iget-object v1, p0, ->g  →  setAuthCode(g)
1555-1557 iget-object v1, p0, ->g  →  setToken(g)        # ★ KeyBean.appToken 的未来值
1560-1579 mb.a#V() → setAppPirKey;  mb.a#T() → setChannel
1582-1590 mb.a#W() → setAppDataSignKey
1593     iget-object v1, p0, ->f:Lcn/yimatong/OneCard;   # ★ 用已有实例，不重建 → 不会重跑 saveKey()
1599     invoke-virtual {v1, v0, v2}, Lcn/yimatong/OneCard;->init(InitParams,OnInitListener;)V
```

**E2-3｜KeyBean 的写入时机 = `init` 成功的回调**

`smali/cn/yimatong/OneCard$a$a.smali:53-166`（`onInitSuccess(Lcn/yimatong/bean/Req;)V`，`EnclosingMethod = OneCard$a;->onSuccess`）

```smali
56      new-instance p1, Lcn/yimatong/bean/KeyBean;
62      sget-object v0, Lb/b;->e  →  setServerPubKey(v0)
70      sget-object v0, Lb/b;->f  →  setUToken(v0)
76-80   InitParams.getToken()              →  setAppToken(v0)     # ★★ appToken 就是这次的 token
86-90   InitParams.getAuthCode()           →  setAuthCode(v0)
96-100  InitParams.getChannel()            →  setChannel(v0)
110     sput-object v0, Lb/b;->h:I         # 静态 channel
120     sput-object v0, Lb/b;->i:I         # ★ 静态 token 快照
130-136 KeyManager.saveText(ctx, FileConstant.serverPubkey, GsonUtil.toJson(p1))   # ★ 落盘
164     OneCard.getQrCodeData(InitParams.getToken(), new OneCard$a$a$a(...))       # 立刻再取一次码
```

**E2-4｜InitParams 的 appId/appKey/channel/signKey 是硬编码常量（02 §6.2 的"可能为空"可以划掉）**

```smali
# smali_classes5/mb/a.smali
603 .method public T()  → const-string v0, "BUS_APP"
611 .method public U()  → const-string v0, "123123123123"
619 .method public V()  → const-string v0, "3B3ACEE970964292883798740468C432"
627 .method public W()  → const-string v0, "6CF750E205C7A4E7122BD5EC03730E151BD73FAF68D55A0BE27F2C9F21CB26F1"
```

**E2-5｜`OneCard` 构造器里那句"一次性修复"（本结论的支点）**

```smali
# smali/cn/yimatong/OneCard.smali:229-278
229 .method public constructor <init>(Landroid/content/Context;)V
238     iput-object v0, p0, ->mHandler
242     iput v0, p0, ->initRecursionDepth:I     # = 1
246-250 new-instance Lc/a;  iput-object → mHttpManager
252     invoke-static {}, Lcn/yimatong/business/KeyManager;->saveKey()V      # ★★ 每次新建 OneCard 都会跑
254     invoke-static {p1}, Lcn/yimatong/util/Utils;->isHaveNetWork(Landroid/content/Context;)V
256-274 SPUtil.getString(ctx,"baseApi") → 若非空 sput Lb/b;->k + Lb/a;->a()
```

**E2-6｜`OneCard` 实例是 fragment 字段，`b4()` 只在 null 时重建 → 同一 fragment 活多久，它就有多久**

字段表 `AYardPassFragment.smali:22-51`：`f:Lcn/yimatong/OneCard;`、`g:Ljava/lang/String;`、`k:Z`（取到过码）、`n:I`（重试计数）、`o:Z`（H5 兜底中）、`l:CountDownTimer`、`m:J = 0x4e20`（20 s）。

### 2.3 自愈阶梯与"热态不复位"（时间相关性的落点）

**E3-1｜页面首进：`onViewCreated` 抓一次 token，然后 `E3()` 选路**

```smali
# AYardPassFragment.smali:1339-1367
1349     const-string p1, "user_token"
1351     const-string p2, ""
1354     invoke-static {p1, p2}, Lac/i0;->f(String,String;)Ljava/lang/String;    # 读 SharedPreferences
1358     iput-object p1, p0, ->g:Ljava/lang/String;                            # ★ 只读这一次
1361     invoke-virtual {p0}, ->E3()V                                          # 渲染 + 选路
1364     invoke-virtual {p0}, ->B3()V                                          # 起 8 s/1 s 倒计时器
```

`E3()`（`:398-640`）第 402 行 `ac.m0#b()` 决定走 SDK 还是纯 H5（`ac/m0.smali:104` 读 SP `ymtSdkPercent` + `user_id` + 静态白名单）；走 SDK 分支时 `:604 invoke-virtual b4()`。

**E3-2｜完整自愈阶梯（App 自己的重试，全部可在 hook 里复用）**

| 方法 | 行 | 签名 | 作用 |
| --- | --- | --- | --- |
| `b4()` | `:1023` | `public final b4()V` | `showLoading` +（必要时 new OneCard）+ `getQrCodeStatus(g, $b)` |
| `$b#onSuccess` | `$b.smali:71-87` | — | → `f2()` → **`N4()`** |
| `$b#onError` | `$b.smali:37-69` | — | → `i2()` → **`t3()`**（无条件重初始化） |
| `t3()` | `:1530` | `public final t3()V` | 组 `InitParams` + `OneCard.init(..., $c)` |
| `$c#onSuccess` | `$c.smali:208-249` | — | 若 `o==true`（H5 态）只 dismiss；否则 `J2()` → **`b4()`**（再来一轮） |
| `$c#onError` | `$c.smali:37-206` | — | 联网：隐藏二维码、显示 WebView、`o=true`、`X2()`→**`C4()`**（H5 兜底）；断网：`Z2()`→`r3()` 网络提示 |
| `N4()` | `:834` | `public final N4()V` | `CountDownTimer.start()` + `getQrCode(g, $d)` |
| `$d#onError` | `$d.smali:37-195` | — | 1008→`r3()`；**1006 && 联网 → post `ib.z(true)` → finish**；其它 → 上报 + 显 H5 + `C4()` |
| `$d#onSuccess` | `$d.smali:197-333` | — | `k=true`，画二维码 Bitmap |
| `y4()` | `:1631` | `public y4()V` | **手动/事件刷新的总入口**：`n<3` → `b4()`；否则 `removeAllCache()` + `t3()` + `C4()`，`n++` |
| `C4()` | `:376` | `public final C4()V` | `WebView.post(wa/c)` → `u4()` 载 H5 |
| `r3()` | `:1369` | `public final r3()V` | 网络提示页 |

**E3-3｜`onResume` 复用同一 `OneCard`：热态的关键一行**

```smali
# AYardPassFragment.smali:1300-1337
1304     invoke-super {p0}, BaseMvpFragment;->onResume()V
1307     iget-boolean v0, p0, ->k:Z          # k = 本页曾经取到过码
1309     if-eqz v0, :cond_0
1319     iget-boolean v0, p0, ->o:Z          # 不在 H5 兜底态
1321     if-nez v0, :cond_0
1324-1330 (b/c 两个 View 非空)
1333     invoke-virtual {p0}, ->b4()V         # ★ 拿字段 g 重新走 b4 → 但 f 非空 → 不重建 OneCard
```

由于 `CarYardsActivity` 清单里 `launchMode` 缺省（`standard`）、微件用 `FLAG_ACTIVITY_CLEAR_TOP`、第三方快捷方式带 `NEW_TASK`，**任务栈里已有本页时点快捷方式 = 把同一个 Activity/Fragment 唤回前台 = 只走 `onResume`**。这条路径上：`g` 是旧的、`f` 是旧的、`saveKey()` 不会重跑、`t3()` 不会跑。

**E3-4｜`token` 之外唯一会写 KeyBean 的地方（取码成功时把 code 密钥回写）**

```smali
# smali/cn/yimatong/OneCard$c.smali:78-121  onSuccess
87-95   KeyManager.getText(ctx, FileConstant.serverPubkey) → GsonUtil.fromJson → KeyBean
101-103 setCodePirKey(Lb/b;->d)     105-107 setCodePubKey(Lb/b;->c)
121     KeyManager.saveText(ctx, FileConstant.serverPubkey, json)
```
注意它**只写 codePirKey/codePubKey，不动 appToken**。

**E3-5｜失败出口（与 02 §3.1 一致，此处仅保留最小证据）**

```smali
# AYardPassFragment$d.smali:104-135
104     invoke-virtual {p1}, Lcn/yimatong/bean/Req;->getCode()Ljava/lang/String;
108     const-string v1, "SDKErr1006"
110     invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
118     invoke-static {}, Lac/k0;->q0()Z            # 是否联网
125-133 new-instance Lib/z; (true) → Lun/c;->o(Object)   # post 到 EventBus
# CarYardsActivity.smali:861-885
870     sput-boolean p1, Leb/a;->b:Z                # false
873-877 sget R$string->information_out_time ; toast「信息已过期」
882     invoke-virtual {p0}, Landroid/app/Activity;->finish()V
```

**E3-6｜为什么"读不到日志"：`ac/z` 是 release 空实现**

```smali
# smali_classes5/ac/z.smali:37-58  public static a(String,String)V
41      sget v0, Lac/z;->g:I     # 默认 6（:19）
43-45   const/4 v1, 0x2 ; if-gt v0, v1, :cond_0
47-56   (只做 TextUtils.isEmpty 判断，然后 return)      # ★ 全方法无一处 android.util.Log
```
页面里所有 `Lac/z;->a("makeqrcode", "初始化一码通"/"开始获取二维码"/"获取码成功"/"获取码失败")` 在 release 包里**不产生任何 logcat 输出**。所以真机取证只能靠 Xposed 侧日志，不要指望 `adb logcat -s makeqrcode`。

### 2.4 `user_token` 的存储与全部写入点

**E4-1｜存储位置：SharedPreferences 名 `config`，key `user_token`（默认值 `""`）**

```smali
# smali_classes5/ac/i0.smali
105 .method public static e()Landroid/content/SharedPreferences;
108     invoke-static {}, Lac/k0;->G()Landroid/content/Context;
112     const-string v1, "config"                                     # ★ SP 文件名
116     invoke-virtual {v0, v1, v2}, Context;->getSharedPreferences(String,int)  # mode=0
123 .method public static f(String,String)String                      # getString(key, def)
225 .method public static k(String,String)V                          # putString + apply
```

字段常量（供反射/日志用）：`smali_classes5/bb/b.smali:81` `.field public static final H1:Ljava/lang/String; = "user_token"`（注意：**业务代码 0 处引用该常量，全部用字面量**，所以 hook 里也不要依赖它）。

**E4-2｜全 APK 唯一写入点：`mb/k#f(PersonInfo)`（登录 / 用户信息接口回包）**

```smali
# smali_classes5/mb/k.smali:183-366  public f(Lcom/dtchuxing/dtcommon/bean/PersonInfo;)V
221     invoke-virtual {p1}, PersonInfo$ItemBean;->getToken()Ljava/lang/String;    # ★ token 来自服务端回包
255-258 const-string v8, "user_id"      → Lac/i0;->h(String,int)V
270-273 const-string v0, "user_token"   → Lac/i0;->k(String,String)V              # ★ 唯一写入
327-337 Lun/c;->o(new Lib/e(RefreshType.REFRESH_LOGIN))                          # 广播"登录态已刷新"
347-362 若 mb/a#I0() → mb/f#f()          # 顺手刷新"公交码 token"（与一码通无关）
```

**14 个调用点**（`mb/k;->f(PersonInfo)V` 全工程检索结果）：`x9/j$e$a:92`、`BridgePresenter$6:74`、`oh/b0$e:95`、`oh/b0$g:95`、`oh/b0$h$a:92`、`oh/b0$j:74`、`oh/b1:482`、`oh/b1$b$a:92`、`oh/d0$p:99`、`oh/d0$t:99`、`oh/d0$w:99`、`oh/f0$b:95`、`oh/f0$c:95`、`oh/p0$a:95`。
即：**只要任何页面/H5 桥/登录流程拉了一次"用户信息"，`config/user_token` 就可能被服务端下发的新 token 覆盖，而一码通 KeyBean 不会跟着动。**

**E4-3｜登出会把 token 置空**

`mb/k.smali:98-181`（`e()V`）：`145 invoke-static {v0, v1}, Lac/i0;->k("user_token","")` + `149-175` 清 user_* / card_no / `bus_code_token`。

## 2.5 「临时/短时 token」猜测：证实，但不是这条链路在用

**E5-1｜确实存在一个"每次现取、会缓存、会失效"的码 token**

```smali
# smali_classes5/bb/b.smali
43  .field public static final D2:Ljava/lang/String; = "qrcode/getQrCodeToken"
223 .field public static final V2:Ljava/lang/String; = "bus_code_token"
# smali_classes5/sb/b.smali:1484  @POST("qrcode/getQrCodeToken") → Lik/z<BusCodeTokenBean>
# smali_classes5/mb/f.smali      —— 专门管理它
44  a()V     → i0.k("bus_code_token","")          # 清空
91-111 d()V  → 有缓存就直接回调，没有就发请求
141-198 e()  → 组 Map{accessId=mb.a#d()} 调 sb/b#g0
# smali/k0.smali(ac) 另有 "refresh_time" 时间戳键（ac/k0.smali:1490）
```

**E5-2｜但乘车码（一码通）**不**用它**

`AYardPassFragment` 传给 SDK 的 token 恒为字段 `g`（= `config/user_token`）：`b4()` `:1061`、`N4()` `:859`、`t3()` `:1550/:1555`。全类**没有任何** `bus_code_token` / `mb/f` / `qrcode/getQrCodeToken` 的引用。
→ 结论：**"临时 token"是"公交卡码"那条老实现（`BusCodeFragment` / `PayBusCodeActivity`）的机制；一码通乘车码直接吃长效 `user_token`，这正是它与 token 生命周期耦合、因而"活久了会坏"的原因。**

---

## 3. T1-C 挂钩设计（施工图）

### 3.0 设计前提（从证据推出的三条硬约束）

1. **不要清 KeyBean。** `Utils.clearAppTokenAndCodeKey` 会把 `appToken` 置 **null**（E1-5），而 `c.a#a(String)` 第 3306 行是 `KeyBean.getAppToken().equals(token)` → 极可能 NPE。正确做法是**覆盖**（init 成功即覆盖），不是清空。
2. **必须让 `OneCard` 重建。** 因为唯一的一次性修复 `KeyManager.saveKey()` 在构造器里（E2-5），而 `t3()` 用的是已存在的 `f`（E2-2 第 1593 行）。所以 T1-C 需要**先把 `f` 换成一个新建的 `OneCard`**，再调 `t3()`。
3. **必须自己是"不 post 事件"的那一步。** 只要 `ib.z(true)` 被 post，A 层就必须开着兜底；更稳的做法是在 `$d#onError` 的 before 阶段就接管，压根不让它 post。

### 3.1 触发点：**两者都要，但主备分明**

| 角色 | 位置 | 默认 | 理由 |
| --- | --- | --- | --- |
| **主（必做）** | `AYardPassFragment$d#onError(Lcn/yimatong/bean/Req;)V` **before**，识别 `getCode()=="SDKErr1006"` | **开** | ① 这是实测唯一会 `finish()` 的出口（E3-5），命中即故障，零误伤；② 此处拿得到 `this$0`（外部 fragment 实例，`$d.smali:21` 字段 `a`），补救所需的全部上下文都在手上；③ 只有 `Req` 一个参数，参数结构极稳 |
| **辅（建议做，独立开关）** | `AYardPassFragment#b4()V` **before**，用 SDK 自己的判定式预检 | **关（先观察）** | `b4()` 是"每次取码前"的总闸（`E3` 首进 `:604`、`$b#onSuccess`、`$c#onSuccess`、`onResume :1333`、`y4() :1663` 都走它）。在此预检可以把"热态错配"提前到取码之前修好，而不是等 1006 打脸。缺点：`b4()` 调用频次高，预检本身要读文件+反序列化，且 E1-1 的 `a(String)` 有回填 `B.b.*` 的副作用（虽然与 SDK 自己在网络路径上的行为一致，但仍是"替 SDK 做主"） |

**为什么不选 `CarYardsActivity#onCreate` after（02 的 A/B 之外的第三个候选）**：onCreate 时 `CarYardsFragment`/`AYardPassFragment` 还没创建（`initView()`→`e5(0)` 才 new，见 02 §2.3），`g` 还没读、`f` 还是 null，此刻无法判断"KeyBean 与当前 token 是否一致"之外的任何信息；而且 `m0.b()` 的灰度可能让本页根本不走 SDK（`E3` 第 402 行）。**在 onCreate 做 = 给纯 H5 用户白发一次一码通 init 请求**，不划算。

**为什么两者都要**：主触发点覆盖"已经坏了"（事后修），辅助触发点覆盖"马上要坏"（事前提）；二者的补救动作完全相同（§3.2），只是入口不同。只做主触发点时，`getQrCodeStatus` 若被本地态满足而 `getQrCode` 命中 1006，仍会先经历一次 loading→失败的 UI 抖动；加了辅助点可以把它消掉。

### 3.2 调用序列（主触发点 T1-C.1，逐步骤可直接照做）

**前置：拿外部 fragment 实例**
`AYardPassFragment$d` 有字段 `public final synthetic a:Lcom/dtchuxing/dt_car_yard/ui/yard/widget/hzbuscode/AYardPassFragment;`（`$d.smali:21`）。
→ `fragment = XposedHelpers.getObjectField(thisObject, "a")`（**按类型兜底**：若字段名变了，遍历 declared fields 找唯一一个 `AYardPassFragment` 类型的字段；找不到就当"结构变化"→ 降级放行）。

| 步 | 动作 | 具体反射目标 | 失败即 |
| --- | --- | --- | --- |
| 1 | 读当前 token | `String token = ((Context)fragment.getContext()).getSharedPreferences("config", 0).getString("user_token", "")` —— **直接用框架 API，不反射 `ac.i0`**（E4-1；SP 名/key 是字符串字面量，比混淆类名稳） | 见 §3.3-D1 |
| 2 | 校验 | `token` 为空 → 降级 | §3.3-D1 |
| 3 | 对齐入参快照 | `XposedHelpers.setObjectField(fragment, "g", token)` —— `g` 是 `public String`（`AYardPassFragment.smali:35`），若字段名变化则按"唯一 String 类型且值为旧 token"的特征定位 | 跳过本步（`g` 旧值仍可用，只是把旧 token 又写回 KeyBean，无收益）→ 直接 D2 |
| 4 | 重建 SDK 实例（触发 `saveKey()`） | `Object card = XposedHelpers.newInstance(findClass("cn.yimatong.OneCard", cl), ctx)`；`XposedHelpers.setObjectField(fragment, "f", card)` —— 构造器 `public OneCard(Context)`（`OneCard.smali:229`） | §3.3-D2 |
| 5 | 用当前 token 重新 init | `XposedHelpers.callMethod(fragment, "t3")` —— `public final t3()V`（`:1530`）；它内部会用 `g` 组 `InitParams` 并调 `init`（E2-2） | §3.3-D2 |
| 6 | 阻断原逻辑 | hook 返回"不再执行 `$d#onError` 方法体" → 不 post `ib.z` → 不 `finish()` | — |
| 7 | 后续自动衔接 | **不需要再手动调**：`init` 成功 → `OneCard$a$a#onInitSuccess` 重写 KeyBean（E2-3）并立刻 `getQrCodeData` → `$c#onSuccess` → `b4()` → `getQrCodeStatus` → `N4()` → `getQrCode` → `$d#onSuccess` 画码 | — |
| 8 | 埋点 | 打印：`tokenPrefix`（前 6 位 + 长度）、`KeyBean.appTokenPrefix`、命中步号、耗时；**不要打完整 token** | — |

**辅助触发点 T1-C.0（`b4()` before）的预检式样**（比自建判定更"不越权"）：直接问 SDK 自己——

```java
Object httpMgr = XposedHelpers.newInstance(findClass("c.a", cl), ctx);   // public c.a(Context)（c/a.smali:23）
boolean ok = (Boolean) XposedHelpers.callMethod(httpMgr, "a", token);     // public final a(String)Z（:3262）
```
- `ok == true` → 什么都不做，放行 `b4()`。
- `ok == false` → 先执行 §3.2 第 3/4/5 步，并**跳过**原 `b4()`（`init` 成功后会自己回到 `b4()`，见第 7 步）。
- 副作用提示：`a(String)` 在 KeyBean 存在且 `B.b.*` 为空时会把 `B.b.e/b/f/c/d/g/i/h` 从 KeyBean 回填（E1-1 第 3316–3467 行）。这与 SDK 自己在网络路径上的行为完全一致，**属于可接受的幂等副作用**，但要写进注释，避免以后被当成"hook 污染了 SDK 状态"。

### 3.3 每一步的失败降级

| 编号 | 失败情形 | 处置 | 用户可见结果 |
| --- | --- | --- | --- |
| **D1** | 拿不到 token（SP 读异常 / token 为空） | 不接管，**放行原逻辑**（照常 post `ib.z` → toast「信息已过期」→ finish） | 与不打补丁一致。理由：token 为空说明真的不是有效登录态，此时"回首页去登录"才是对的（与 02 §7.1 A 层"只在已登录时拦截"的取值一致） |
| **D2** | `new OneCard` / `setObjectField("f", …)` / `t3()` 任一抛异常（ClassNotFound、NoSuchField、构造器内部炸） | `catch` 后**放行原逻辑**，并**只报一次** WARN（含异常的 class+message） | 同 D1 |
| **D3** | `t3()` 之后 `init` 回调进 `$c#onError` | **不做额外动作**：App 自己会处理——联网时 `o=true` + 显示 WebView + `C4()` 走 H5 兜底（`$c.smali:163-194`）；断网时 `r3()` 网络提示页（`:199-202`）。**这两种都不会 finish**，比回首页好 | 要么看到 H5 版乘车码，要么看到"网络异常/重试"提示页 |
| **D4** | 补救后**仍然** 1006（第二次进 `$d#onError`） | 用一个 **每 fragment 实例、时间窗 ≥10 s** 的守卫（`WeakHashMap<fragment, long lastRepair>`）：窗口内再命中 → **不接管**，放行原逻辑 + 一次 toast「乘车码会话已失效，请下拉刷新」 | 回首页，但用户被明确告知可下拉刷新（`y4()` 是下拉/点击刷新的入口，`:1631`） |
| **D5** | `cn.yimatong.OneCard` / `c.a` / `AYardPassFragment` 类结构变化（版本升级） | 所有反射一律 `try/catch(Throwable)`，失败 = 放行；模块启动自检里加这两个类的存在性检查 | 完全退化为原版行为 |

**"仅拦截 finish 并提示手动下拉刷新"的兜底形态**（最保守，实现成本最低）：直接沿用 02 §4 的 A 层（`CarYardsActivity#onEventMainThread(Lib/z;)V` before return）+ 一次 toast 引导。**T1-C 应当在 D2/D4 两个降级分支上都落到这个形态**，而不是落到"回首页"。

### 3.4 风险与副作用

| 风险 | 评估 | 缓解 |
| --- | --- | --- |
| **顶掉别的账号态** | **低**。T1-C 全程只写三处：fragment 的 `g`/`f` 两个内存字段、以及 SDK 自己的 KeyBean 文件（由 `init` 写）。**不写 `config/user_token`、不调 `mb/k#e()`、不动 `bus_code_token`** | 代码里禁止出现任何 `i0.k(...)` / `mb.k#e` 调用；CR 时 grep |
| **触发风控 / 服务端限流** | **中低**。一次补救 = 1 次 `init` + 1 次 `getQrCodeData`（`OneCard$a$a:164`）+ 1 次 `getQrCodeStatus` + 1 次 `getQrCode`（成功链路），且 App 的 `mb.a#U()` appId 是共享常量 `123123123123` | 用 D4 的时间窗守卫（≥10 s）把"连续失败"压成单次；再加"单进程最多补救 N 次"的上限 |
| **额外网络/电量** | 低，仅在命中 1006 时发生 | 同上 |
| **并发两个码请求** | 中低。`init` 内部会自己取一次码（`OneCard$a$a:164`），随后 `$c#onSuccess` 又走 `b4()`→`N4()` 再取一次 → 一次补救会发两次取码请求 | 已知且无害（后者覆盖前者）；仅在日志里标注，不做干预 |
| **`B.b.*` 静态字段被"越权"修改** | 低。`init` 成功本来就会写 `B.b.h/i`（`OneCard$a$a:110/120`）；`a(String)` 的回填也是 SDK 自身行为 | 文档化，不额外改动 |
| **对 `BusCodeFragment`/`PayBusCodeActivity` 的影响** | 无。它们走 `mb/f` + `bus_code_token`（E5-1），不共享 `OneCard` 实例；但**共享同一份 `KeyManager` 密钥目录**，所以理论上 `saveKey()` 的副作用会波及——概率极低，列入 §5 观察项 | 观察项 |
| **多进程** | 低。关键状态落在 `fragment` 字段（主进程 UI 内），无跨进程共享需求 | — |

---

## 4. T2-C 重新评估（`c.a#a(String)Z` 恒 true）

> **结局（v1.7.0）**：本节结论已被采纳 —— T2-C **层本身已删除**（`ENABLE_C`、条目、钩子全部移除），
> 真机日志也证明它一次都没命中过。本节保留，作为「为什么不该这么做」的证据链。
> 删除清单与还原块见 `12-cleanup.md` §2.1。

### 4.1 它能做到什么

只跳过 E1-1 的三个 `return false` 出口，让 `c.a` 的三个网络方法继续往下走。**对 `$d#onError` 拿到 1006 这一现象，确实能立刻"消音"。**

### 4.2 它做不到什么（三条，全部有证据）

1. **它不修数据。** KeyBean 仍是旧的，`B.b.*` 仍可能为空；下一个用到这些密钥的调用照旧出问题。
2. **`B.b.e`（serverPubKey）为空时它会立刻撞别的东西。** `getQrCodeData` 路径在 `a(String)` 之后马上用 `Lb/b;->e` 建 SM2 公钥做请求加密：

```smali
# smali/c/a.smali:2842-2853
2842     sget-object v2, Lb/b;->e:Ljava/lang/String;
2846     invoke-static {v3, v2}, Lu2/k;->i(Ljava/lang/String;Ljava/lang/String;)Lcn/hutool/crypto/asymmetric/SM2;
2853     invoke-interface {v2, v0, v3}, Lv2/d;->encryptBase64(...)
```
   `B.b.e` 只在 `a(String)` 的"为空则回填"分支（3316-3333）或 `init` 成功后才有值。**如果恒 true 把回填分支也一起跳过了（hook 直接 return true 就跳过了），`B.b.e` 反而更可能是空的** → `Lu2/k;->i(null, null)` 抛异常或验签失败 → `SDKErr1002`（`smali/c/a.smali:1174-1185` 同构）。→ **这正是 02 §4 表格里那句"若 `b.b.e` 为空仍会撞 SDKErr1002"的具体机理。**
3. **即使本地全过，服务端仍会拒绝过期/不匹配的 token**，返回 `Error1002` / `Error50003`，而这两个码会触发 `Utils.clearAppTokenAndCodeKey()`（`c/a.smali:1235`）把 `appToken` 清成 null → **状态更坏**，并且在 null 上 `.equals()` 有 NPE 风险（E1-1 第 3306 行）。

### 4.3 与 T1-C 的关系与建议默认值

- **不能替代。** T1-C 是"用当前 token 重新对齐"（修根因、顺手修好后续所有调用）；T2-C 是"跳过本地拒绝"（盖住症状、可能让服务端拒绝和密钥清空级联发生）。
- **它的正确定位是诊断开关**：打开它复现一次——
  - 若**不再**出现 1006，而是出现 `SDKErr1002` / `Error1002` / `Error50003` / 或干脆进入下一段错误 → 说明本地比对了、服务端也不认 → 强证据证明"token 真的不一致"，T1-C 是对的方向；
  - 若**仍然** 1006 → 说明 1006 不是从 `c.a#a(String)` 出来的（例如来自 SDK 内部 VMP 逻辑），需要回去查 §5-3。
- **建议默认值：关。** 与 02 §7.1 当时的 `Targets.ENABLE_C=false` 一致 —— v1.7.0 更进一步：
  该层已从表里**整条删除**（`12-cleanup.md` §2.1），不再是「装了但默认关」。
- **如果将来要在 T1-C 之外保留它**：必须做成"恒 true + 不跳过 `B.b.*` 回填"——即让 hook 在 `return true` 之前先执行一遍原回填逻辑，否则会把 1002 变成一个更隐蔽的失败。**不推荐**，实现成本大于收益。

---

## 5. 仍需真机确认的项

> 说明：E3-6 已证 `ac/z` 是空实现，**页面自带日志在 release 里没有任何输出**；下表"看哪里"一律指 **Xposed 模块侧日志**（或 hook 内的 `Log.i`），不是 `adb logcat -s makeqrcode`。

| # | 要判定的问题 | 怎么取 | 看到什么就等于什么 |
| --- | --- | --- | --- |
| **1** | 本体失败究竟是 E1-1 三个出口里的哪一个：文件不存在 / JSON 为 null / `appToken != token` | 在 `c.a#a(String)Z` 的 **before + after** 双向 hook：打印入参 token 前缀、`KeyManager.isExists(ctx,"serverPub.txt")`、`Utils.getKeyBean(ctx).getAppToken()` 前缀（脱敏）。同时在 `$b#onError` 与 `$d#onError` 各打一行（区分阶段） | ① 冷态能出码、热态失败两次的这组日志里，若热态 `isExists=false` → 文件/密钥态被清了（指向 `removeAllCache()`）；② 若 `isExists=true` 但 `appToken != token` → 纯 token 错配（指向 `mb/k#f` 写入了新 token）；③ 若 `isExists=true` 且 `appToken == token` 但仍 1006 → 本文 §2.4 归因不完整，需重查（第 3 条） |
| **2** | 热态下 `getQrCodeStatus` 是否真的"被本地满足"从而跳过了 `t3()` 重初始化（本文 §2.3 的核心推断） | hook `c.a#a(String,OneCard$e)V`（`getServerCardStatus` 路径，`c/a.smali:2997`）与 `c.a#a(String,OneCard$c)V`（取码路径，`:2789`），各打一行"进入/返回"；再 hook `t3()V` 打一行 | ① 冷态：**看到** `OneCard$e` 那行（说明走了服务端）+ 随后**看到** `t3`；② 热态失败：**看不到** `OneCard$e`，却**看到** `OneCard$c` → 推断成立（状态走本地、取码走网络）。若热态 `OneCard$e` 也出现了，则本文对"静默 1006"的解释需要修正 |
| **3** | `OneCard.<init>` 里的 `KeyManager.saveKey()` 到底是不是"修复/重建密钥文件"的那一步（E2-5 是本结论支点，但 `saveKey` 方法体被 VMP 覆盖） | 冷启动 + 首次进乘车码前后，`ls -l /data/data/com.dtdream.publictransit/files/`（root）或 hook `KeyManager.saveKey()` 前后对 `serverPub.txt` / `appPriKey.txt` / `exCodePir.txt` 等做 size/mtime/是否存在快照；对比"热态失败时"的同一快照 | 若冷态首次进页后密钥文件集合被补齐/被改写，而热态失败时是缺的 → 支点成立，T1-C 第 4 步（重建 OneCard）是必须的；若冷态前后完全一致 → 本文归因需改为"纯 token 错配 + `$b` 自愈"，T1-C 第 4 步可省略（只做 `g` 对齐 + `t3()`） |
| **4** | `user_token` 是否真的会在长驻期间被服务端轮换（决定 §2.4 与 §2.3 谁是主因） | hook `mb/k#f(PersonInfo)V`（`mb/k.smali:183`）：打印入参 `ItemBean.getToken()` 的前缀、以及写入前 SP 里的旧值前缀；同时打印调用栈首行的类名（区分是哪个页面触发的） | 若长驻期间出现"旧值 ≠ 新值"→ token 轮换成立，热态失败的时间相关性有了直接因果；若始终"旧值 == 新值"→ 轮换不成立，主因只能是第 1 条的 ①/②（密钥态被清），此时应重点看 `y4()` 的 `removeAllCache()` 是否在热态被触发 |
| **5** | T1-C 上手后是否真的把码取回来了（端到端验收） | 在 T1-C 的三个关键节点各打一行：`read token` / `new OneCard ok` / `t3 called`；再 hook `$d#onSuccess(CodeResultBean)` 打一行「码已拿到」 | 看到 `t3 called` 之后 3~5 s 内出现「码已拿到」= 修复成功；若 `t3` 之后落进 `$c#onError`（补一行 hook），则按 §3.3-D3 预期进 H5/网络提示页，不算失败但需记录比例 |
| **6** | 是否会误伤"公交卡码"页与 H5 桥（§3.4 的两条低概率项） | 打补丁后正常使用一周：分别进「公交车码」「支付宝码」各取一次码；再从 H5 页面进一次乘车码 | 三个页面都正常出码 = 无串扰；任一页异常 → 优先怀疑 `saveKey()` 的共享密钥目录副作用（第 3 条的快照对比可佐证） |

---

## 6. 实现对照（v1.2.0 落地记录）

> 施工图（本文 §3.2）→ 实际代码（`src\java\com\hzpt\ridecode\SessionRefresh.java`）→ 差异。
> 改代码前先读这一节，避免「以为按施工图做了、其实做的是另一件事」。

### 6.1 五个步骤

| 施工图（§3.2） | 实际实现 | 差异 / 原因 |
| --- | --- | --- |
| 步 1：`XposedHelpers.getObjectField(thisObject,"a")`，字段名变了就**按类型**扫描唯一 `AYardPassFragment` 类型字段 | `SessionRefresh.fieldByTypeSuffix($d, "AYardPassFragment")`：只按**类型名后缀**扫描（含父类链、跳过 static），**完全不看字段名** | 比施工图更保守：既然按类型扫描已经能唯一定位，就不先试名字再兜底——少一条「名字恰好对但类型变了」的误判路径。日志里打出实际解析到的字段名（3.5.14 是 `a`），可证伪 |
| 步 2：用框架 API 读 `config/user_token` | 同：`fragment.getContext().getSharedPreferences("config",0).getString("user_token","")`；Context 走 `getContext() → getActivity() → getApplication()` 三级降级 | 多做了 Context 降级：`getContext()` 在 Fragment 未 attach 时可能为 null（极端时序），降级一层就能救回来。空 token → 直接 `no-token`，**不做自愈**（§3.3-D1） |
| 步 3：`setObjectField(fragment,"g",token)`；名字变了按「唯一 String 且值为旧 token」定位 | `tokenFieldOf(instance, token, src)`：遍历 String 字段读**实际值**，等于当前 token 的优先；找不到再按名字 `g` 兜底 | 顺序与施工图相反（先说「按值」再「按名字」），因为 3.5.14 里 `e` 和 `g` **都是** String 字段（`e` 是 H5 url），只按名字定位是运气，按值定位才是证据。日志会写出定位依据（`值匹配` / `名字 g（兜底）`）与 token 长度 |
| 步 4：`newInstance(findClass("cn.yimatong.OneCard",cl), ctx)`；`setObjectField(fragment,"f",card)` | `cardClass.getDeclaredConstructor(Context.class).newInstance(ctx)` → `fieldByTypeSuffix(fragment,"OneCard")` 赋值 | 同。**ctx 用 fragment 自己的 Context（Activity），刻意不换成 Application** —— App 自己 `b4()` 就是这么传的（§2.2 E2-1 第 1049-1053 行），照抄同一语义，避免引入无法静态证明的行为差异 |
| 步 5：`callMethod(fragment,"t3")`，**必须主线程** | `noArgVoid(fragment,"t3")` 定位（含父类链、校验无参 + void）；`Looper.myLooper()==main` → 直接 `invoke`（异常可当场归因），否则 `Handler(main).post(...)` | 比施工图多一条「已在主线程就直接调」：onError 本来就在主线程回调，直接调能让「t3 抛异常」这一类失败**当场**落成 `ABORT(t3)`，而不是被 post 到后面吞掉 |
| 步 6：hook 返回「不再执行方法体」 | `HookImpl.bSdk1006` 在调用自愈后**无条件 `return true`** | 与施工图一致，且**加强**：自愈成功、失败、被节流都 short-circuit。理由写在 `bSdk1006` 的注释里（当前这次 onError 的错误对象是既成事实，放行它就会 toast + finish） |
| 步 7：后续自动衔接，不再手动调 | 未做任何额外调用 | 一致。`init` 成功 → `$c#onSuccess` → `b4()` → `N4()` 由 App 自己接上 |
| 步 8：埋点只打前缀、不打完整 token | `T1-C: session refresh ok (step=5/5, tokenTail=***, OneCard rebuilt, t3() called)` + 字段名 / token **长度** / `posted=` / `attempt=n/6` | token 做到「只给长度、连前缀都不给」：长度足以证明「对齐发生在我们读到的那一个 token 上」，又完全不泄露内容 |

### 6.2 §3.1 触发点：只做了主触发点（T1-C.1）

| 施工图 | 实际实现 | 差异 / 原因 |
| --- | --- | --- |
| 主触发点：`$d#onError` before（默认开） | 已实现：`HookImpl.bSdk1006` → `SessionRefresh.tryRecover(self)`，**没有新增挂钩点** | 复用 T1-B 已经挂上的那一次调用，零新增反射依赖、零新增 MISSING 风险 |
| 辅助触发点：`b4()` before 用 SDK 自己的 `c.a#a(String)` 预检（默认关） | **未实现**（保持默认关，且没有登记进目标表） | ① 它的副作用是「替 SDK 回填 `B.b.*` 静态字段」，虽然与 SDK 自己在网络路径上的行为一致，但属于「替 SDK 做主」；② `b4()` 调用频次高，每次读文件 + 反序列化不值得；③ 用户当前诉求是「会话失效时能自愈」，事后修（1006 命中后）已经完全覆盖这个场景；④ 纪律「宁可少做一步自愈，也不要让码页崩」。**如果将来发现 1006 前有 loading→失败的 UI 抖动需要消掉，再按施工图 §3.2 末尾那段加它。** |

### 6.3 §3.3 失败降级

| 编号 | 施工图 | 实际实现 |
| --- | --- | --- |
| D1 | 拿不到 token → 不接管、放行原逻辑 | **改成「不再放行」**：`no-token` 时也只是**不重试**，B 层仍然 short-circuit（不 post `ib.z`）。理由见 6.1 步 6 那行：放行 = 必然 finish，而「页面留在码页 + 什么都不做」对用户永远不更差。这比施工图的 D1 更保守 |
| D2 | 任一反射步骤抛异常 → 放行原逻辑 + 只报一次 WARN | `ABORT at step(name)`：停在该步、不再往下，B 层照常 short-circuit。日志**每次**都写（不做「只报一次」），因为自愈次数本身已被节流限制在每 10 s 一次，刷不了屏；「只报一次」会让第二次之后的失败失去证据 |
| D3 | `t3()` 之后进 `$c#onError` → 不做额外动作，App 自己回退 H5 / 网络提示 | 一致，未干预 |
| D4 | 每 fragment ≥10 s 节流的守卫；窗口内再 1006 → 不接管 + toast「请下拉刷新」 | 实现为**两道闸**：`WATCHDOG_MS=8000`（自愈后 8 s 内二次 1006 → `watchdog`，toast 一次「取码失败，请下拉刷新」，不再重试）+ `THROTTLE_MS=10000`（8~10 s 之间 → `throttled`，静默不重试）。状态存 `WeakHashMap<fragment, Rec>`（页面销毁自动回收，不泄漏）。额外加**单进程上限 6 次**（施工图 §3.4「服务端限流」的缓解） |
| D5 | 类结构变化 → 所有反射 try/catch，失败即放行；自检里加存在性检查 | 一致，且自检从「存在性」升级为**5 项链路自检**（类 / OneCard 字段 / token 字段 / t3 / onError），见 §6.4 |

### 6.4 自检（本文 §5 第 5 条的落地形态）

| 施工图 | 实际实现 | 差异 / 原因 |
| --- | --- | --- |
| §5-5：在 T1-C 三个关键节点各打一行日志 + hook `$d#onSuccess` 打「码已拿到」 | 三行日志都打了（对齐 / 重建 / ok），**没有** hook `$d#onSuccess` | 不加 `$d#onSuccess` 钩子：它就是「码已拿到」本身，用户看得见二维码，不需要再多一个反射依赖去证明；而且每加一个挂钩点就多一处 App 更新时的 MISSING 噪音 |
| §3.3-D5：模块启动自检里加类存在性检查 | `Targets.TC_CHECKS`（5 项）+ `SessionRefresh.probe()`，弹窗单独一节「自愈链路（T1-C）」，每项一行 ✅/⚠ | 比施工图多 3 项：OneCard 字段、token 字段、t3 方法都要单独显示——**任一项 ⚠ 就意味着自愈会在那一步 ABORT**，弹窗里就能看出断点在哪，不用等真机复现 |
| —— | 这 5 项 `optional=true`、`primary=false`、**不进 `Targets.TARGETS`**、不进补扫判据 | 它们不是挂钩点，只是解析检查。混进 TARGETS 会让 Hooker 去挂不存在的「方法」、让补扫永远 pending、让「模块未生效」判定被污染 |
| 一个诚实的边界 | 第 3 项（token 字段）在启动期只能做**结构探测**（有哪些 String 字段 / 有没有 `g` 兜底），因为 `AYardPassFragment` 的实例还不存在；「值 == 当前 token」的匹配只在运行时做 | 探针写进 detail：`String 字段 e/g，含 g 兜底（token 长度 32；按值匹配在运行时做）`。取不到 token 时显示 `token=?` |

### 6.5 复用了 02 §4-B 的哪一层（没有新增挂钩点）

```
T1-B（v1.1.0）：AYardPassFragment$d#onError(Req) before
   ├─ code != 1006 → 放行（原逻辑）
   └─ code == 1006 →【v1.2.0 新增】SessionRefresh.tryRecover(self)
                     then return true（v1.1.0 就是这样，未改）
```

也就是说：**挂钩点、参数、短路语义、A 层兜底一行没改**，只是在「已经决定 skip」那一步里
插入了一次「根因修复尝试」。这也是为什么 v1.1.1 的行为在自愈失败时**完全不变**。

---

## 附：本文用到的可复现检索（PowerShell，项目根执行，禁止管道捕获子进程 stdout 时先落盘再读）

```powershell
$sm = 'cache\apktool-full'
# 1) 唯一初始化点（应各只 1 处）
Get-ChildItem $sm -Recurse -Filter *.smali | Select-String -SimpleMatch 'Lcn/yimatong/OneCard;->init'
Get-ChildItem $sm -Recurse -Filter *.smali | Select-String -SimpleMatch 'new-instance' | Select-String -SimpleMatch 'Lcn/yimatong/OneCard;'
# 2) 1006 判定式的全部调用者（应只 3 处）
Get-ChildItem $sm -Recurse -Filter *.smali | Select-String -SimpleMatch 'Lc/a;->a(Ljava/lang/String;)Z'
# 3) KeyBean 的读写点
Get-ChildItem $sm -Recurse -Filter *.smali | Select-String -SimpleMatch 'Lcn/yimatong/business/KeyManager;->saveText'
Get-ChildItem $sm -Recurse -Filter *.smali | Select-String -SimpleMatch 'Lcn/yimatong/bean/KeyBean;->setAppToken'
# 4) serverPubkey 是否被运行期改写（应为 0 处 sput）
Get-ChildItem $sm -Recurse -Filter *.smali | Select-String -SimpleMatch 'Lcn/yimatong/app/FileConstant;->serverPubkey'
# 5) user_token 的写入点（应只 mb/k.smali 一处 putString）
Get-ChildItem $sm -Recurse -Filter *.smali | Select-String -SimpleMatch '"user_token"'
# 6) KeyBean 清空器的调用点（应只 c/a.smali:1235）
Get-ChildItem $sm -Recurse -Filter *.smali | Select-String -SimpleMatch 'clearAppTokenAndCodeKey'
```
