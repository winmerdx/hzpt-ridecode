---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-07
status: active
summary: 杭州公共交通 3.5.14(111) 静态分析：快捷方式直达乘车码失败并回首页的成因与 Xposed 挂钩点（含 §7「实现对照」：报告建议 → 实际实现 → 差异原因）
env: Windows 11 / apktool 2.x + jadx + aapt2 (LSPOSED_TOOLS=C:\Tools\Lsposed)
---

# 02 — 快捷入口直达「乘车码」失败并跳回首页 · 静态分析

分析对象：`杭州公共交通_3.5.14(111).apk`（`com.dtdream.publictransit`，versionCode 111）。
只读分析，未修改 APK、未安装、未连设备。

证据目录约定（下文所有路径均相对项目根 `C:\Users\winmer\Documents\ds4pj\hzpt-ridecode`）：

| 前缀 | 含义 |
| --- | --- |
| `cache/apktool-res/` | `apktool d -s`（资源 + 清单，未反编译 dex） |
| `cache/apktool-full/` | `apktool d`（含 smali，11 个 dex → `smali` … `smali_classes10`） |
| `cache/jadx-one/...` | 定向 `jadx --single-class` 输出（仅 2 个类） |
| `logs/` | 检索/解包日志 |

---

## 1. 一句话结论

**失败发生在 `com.dtchuxing.dt_car_yard.ui.yard.widget.hzbuscode.AYardPassFragment`（乘车码 QR 子页）的匿名回调 `AYardPassFragment$d#onError(Lcn/yimatong/bean/Req;)V`：当一码通 SDK 返回 `SDKErr1006` 且设备联网（`ac.k0#q0()Z` 为 true）时，它向 EventBus 投递 `ib.z(true)` 事件；宿主 `CarYardsActivity` 的 `onEventMainThread(Lib/z;)V` 收到后直接 `finish()`，页面被销毁、露出下层的 `MainActivity`（首页）——表现为"点快捷方式 → 乘车码闪一下就跳回首页"。**

`SDKErr1006` 的语义在 SDK 内部被写死为 **"用户已切换或未初始化，请重新初始化"**，判定点是 `c.a#a(Ljava/lang/String;)Z` 返回 false：
本地 `KeyBean`（`FileConstant.serverPubkey`）不存在，**或** `KeyBean.appToken != 传入的 user_token`。

一句话的因果：**快捷方式/微件是"显式组件冷启动"，绕过了 Splash 的初始化链，一码通 SDK 的本地密钥态与当前 `user_token` 对不上 → 取码失败 → 该失败分支把 Activity `finish()` 掉，而任务栈下面是首页。**

> 该 Activity 与「乘车码」的对应关系见 §2.1：`CarYardsActivity` 名字虽然像"车场"，**实际就是乘车码页面的宿主 Activity**（`layout/activity_car_yards` + 子页 `fragment_hz_buscode` / `layout_hz_qr_code`，文案 `payment_qr_code_*`「请将二维码对准机具扫码口」）。

---

## 2. 入口链路

### 2.1 目标 Activity 身份确认（回应"是不是乘车码"）

证据 1 — 清单声明（`cache/apktool-res/AndroidManifest.xml:204`）：

```xml
<activity android:exported="true"
          android:name="com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity"
          android:screenOrientation="fullSensor"
          android:theme="@style/topAnimTheme"/>
```

- `android:exported="true"` → 第三方 App / 桌面可以显式组件启动（用户截图里的"创建快捷方式"App 就是这条路）。
- **没有 `android:launchMode`** → 默认 `standard`；**没有 intent-filter**；**没有 `android:permission`**；**没有 `android:enabled="false"`**。
- 未声明 `<intent-filter>` 说明它设计上就是"被内部/外部显式拉起"的页面。

证据 2 — 它是乘车码宿主，不是停车场：

| 证据 | 位置 |
| --- | --- |
| ARouter 路由 `/car/yards` | `cache/apktool-full/smali_classes5/com/dtchuxing/dt_car_yard/ui/yard/activity/CarYardsActivity.smali:11-13`（`@Route(path = "/car/yards")`） |
| 页面布局 `activity_car_yards` | 同上 `:663`（`initLayout()` → `R$layout.activity_car_yards`） |
| 宿主内装载三个码子页：支付宝码 / 公交卡码 / **一码通乘车码** | `CarYardsFragment#s3(ResCarYardsListItem)`，`cache/jadx-one/frag/.../CarYardsFragment.java`：`jumpType==0 → ALiPayFragment`、`==1 → BusCodeFragment`、**`==2 → AYardPassFragment`** |
| 一码通子页承载二维码 | `AYardPassFragment#E3()V` → `R$layout.layout_hz_qr_code`，内含 `R$id.qr_code`(BridgeWebView) 与 `R$id.iv_qrcode`(ImageView) |
| 文案 | `res/values/strings.xml:760-764`：`payment_qr_code_top_info`=「请将二维码对准机具扫码口」、`payment_qr_code_err`=「状态异常，请刷新」 |
| 同模块同包还有"轻应用微件" | `<receiver ... dt_car_yard.ui.yard.provider.DtWidgetProvider>`（清单 `:260`），布局 `dt_widget_layout`，点击跑 `iv_shortcut` |

所以：**`CarYardsActivity` = "乘车码"页面的 Activity**；`AYardPassFragment` = 杭州一码通乘车码 QR 子页（真正的码在这一层）。另有一个独立的老页面 `com.dtchuxing.buscode.ui.PayBusCodeActivity`（清单 `:316`，`singleTask`），是公交码的另一条实现，**与本快捷方式无关**（快捷方式目标是 `CarYardsActivity`）。

### 2.2 三条"快捷入口"全部落到同一个 Activity

**(a) App 自带的桌面长按快捷方式（静态 shortcuts）**

清单 `:88`：`<meta-data android:name="android.app.shortcuts" android:resource="@xml/shortcuts"/>`（挂在 `SplashActivity` 上）
`cache/apktool-res/res/xml/shortcuts.xml`：

```xml
<shortcuts xmlns:android="http://schemas.android.com/apk/res/android">
    <shortcut android:icon="@drawable/shortcut" android:enabled="true"
              android:shortcutId="test_0"
              android:shortcutShortLabel="@string/pay_bus_code_title">   <!-- 乘车码 -->
        <intent android:targetPackage="com.dtdream.publictransit"
                android:action="android.intent.action.VIEW"
                android:targetClass="com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity" />
        <categories android:name="android.shortcut.conversation" />
        <capability-binding android:key="actions.intent.CREATE_MESSAGE" />
    </shortcut>
</shortcuts>
```

- `@string/pay_bus_code_title` = **乘车码**（`res/values/strings.xml`，`pay_bus_code_title`）。
- 与用户截图完全一致：`action=VIEW` + **空 data** + **空 extra** + 显式组件。
- `shortcutId="test_0"` 说明这是产品遗留/测试用配置（可信度：这是"产品缺陷"色彩的证据，不是我们伪造的推断）。
- 全 APK 内 **没有任何 `INSTALL_SHORTCUT` 字符串**（检索：`Select-String -SimpleMatch 'INSTALL_SHORTCUT'` 于 32 238 个 smali 文件，0 命中），即 App **不创建动态快捷方式**，桌面上的"乘车码"入口只能来自这份静态 XML 或第三方快捷方式 App。

**(b) 桌面微件（AppWidget）**

`DtWidgetProvider#onUpdate(Landroid/content/Context;Landroid/appwidget/AppWidgetManager;[I)V`
（`cache/apktool-full/smali_classes5/com/dtchuxing/dt_car_yard/ui/yard/provider/DtWidgetProvider.smali`）：

```smali
new-instance v0, Landroid/content/Intent;
const-class v1, Lcom/dtchuxing/dt_car_yard/ui/yard/activity/CarYardsActivity;
invoke-direct {v0, p1, v1}, Landroid/content/Intent;-><init>(Landroid/content/Context;Ljava/lang/Class;)V
const/high16 v1, 0x4000000                       # FLAG_ACTIVITY_CLEAR_TOP
invoke-virtual {v0, v1}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;
const/high16 v2, 0x2000000                        # FLAG_IMMUTABLE
invoke-static {p1, v1, v0, v2}, Landroid/app/PendingIntent;->getActivity(...)
→ RemoteViews.setOnClickPendingIntent(R$id.iv_shortcut, ...)
```

同样**无 extra、无 data**。

**(c) 第三方"创建快捷方式"App（用户截图）**
包名 + 显式组件 + `VIEW` + 空 data + 空 extra + `FLAG_ACTIVITY_NEW_TASK` —— 与 (a)(b) 语义等价，只多了一个 `NEW_TASK`。

### 2.3 进入该 Activity 之后的调用链（含"跳首页"出口）

```
CarYardsActivity#onCreate(Bundle)                      CarYardsActivity.smali:803
 ├─ mb.h#c(Object)                                     // ARouter 注入 @Autowired 字段（只读 extra，不校验）
 ├─ super.onCreate → BaseMvpActivity#onCreate           // 仅压栈/设竖屏/Presenter/setContentView，无 intent 校验、无 finish
 ├─ EventBus register
 ├─ CarYardsActivity#d5()V                              :532   ★ 会话/登录前置校验链
 └─ new AppWidgetHost / AppWidgetManager                :827-841

CarYardsActivity#initView() → e5(0)                     :714 / :572
 └─ new CarYardsFragment + Bundle{CARBON_TASK_TYPE, HOME_JUMP_CARD_TYPE, HOME_JUMP_CARD_ID, HOME_JUMP_CARD_ISHOME}  :583-623

CarYardsFragment#onActivityCreated → X3()               CarYardsFragment.java:573
 └─ 取缓存 current_yard_code(b.F3) → s3(item) → jumpType==2 → new AYardPassFragment
                                                         CarYardsFragment.java(jadx) s3()

AYardPassFragment#onViewCreated                         AYardPassFragment.java:452
 ├─ f26744g = i0.f(bb.b.H1, "")       // bb.b.H1 == "user_token"   ← 传给 SDK 的 authCode/token
 └─ E3()                              // 分支：m0.b() ? 一码通SDK : H5  :272
     ├─ true  → b4() → OneCard.getQrCodeStatus(token, b)
     │            ├─ onError  → t3() → OneCard.init(InitParams, c)
     │            │             ├─ onError  → C4()  （回退 H5 WebView）
     │            │             └─ onSuccess→ b4()  （再来一次 → N4()）
     │            └─ onSuccess→ N4() → OneCard.getQrCode(token, d)
     │                          └─ d#onError ★★ SDKErr1006 && 联网 → post ib.z(true)
     │                                      SDKErr1008 → r3()（网络提示）
     │                                      其它      → C4()（回退 H5）
     └─ false → C4() → BridgeWebView.loadUrl(h5Url + "?token=" + user_token + "&width=…")
```

`ib.z` 的消费点 —— **这就是"跳回首页"的位置**：

`cache/apktool-full/smali_classes5/com/dtchuxing/dt_car_yard/ui/yard/activity/CarYardsActivity.smali:861-885`

```smali
.method public onEventMainThread(Lib/z;)V
    const/4 p1, 0x0
    sput-boolean p1, Leb/a;->b:Z                                   # 870
    sget p1, Lcom/dtchuxing/dtcommon/R$string;->information_out_time:I
    invoke-static {p1}, Lac/k0;->S(I)Ljava/lang/String;             # toast「信息已过期」
    invoke-static {p0, p1}, Lac/j0;->b(Landroid/content/Context;Ljava/lang/String;)V
    invoke-virtual {p0}, Landroid/app/Activity;->finish()V           # 882  ★ finish → 露出下层 MainActivity(首页)
    return-void
.end method
```

因为 `CarYardsActivity` 与 `MainActivity` 的 `taskAffinity` 都是包名（清单未声明 `taskAffinity`），带 `NEW_TASK` 的快捷方式 intent 会把本页压进**同一个任务栈**、位于首页之上；`finish()` 之后用户看到的正好是首页。

另有两个"同类出口"（次要），一并列出便于兜底：

| 出口 | 位置 | 触发条件 |
| --- | --- | --- |
| `finish()` + toast「信息已过期」 | `CarYardsActivity.smali:861`（`onEventMainThread(Lib/z;)V`） | 任何 `ib.z` 事件；本页唯一生产者是 `AYardPassFragment$d` 的 `SDKErr1006` 分支 |
| `finish()`（左上返回） | `CarYardsActivity.smali:165`（`Y4(View)`） | 用户点返回 |
| `d5()` 里的"回首页"分支 | `CarYardsActivity.smali:562-567` → `CarYardsActivity$a#onNext(Ljava/lang/Boolean;)V:57` → `mb.h#C0()V`（ARouter `/main/main` → `com.dtchuxing.main.MainActivity`） | **代码可达性上基本不可达**，见 §6 已证伪项 D |

---

## 3. 失败分支（关键片段）

### 3.1 生产者：`AYardPassFragment$d#onError` —— 触发跳首页的那 8 行

`cache/apktool-full/smali_classes5/com/dtchuxing/dt_car_yard/ui/yard/widget/hzbuscode/AYardPassFragment$d.smali`（等价 Java：`cache/jadx-one/ayard/.../AYardPassFragment.java:176-194`）

```java
public void onError(Req req) {                                   // Java:176
    dismissLoading();  f26749l.cancel();
    if (req.getCode().equals("SDKErr1008")) { r3(); return; }      // :181  → 显示网络/异常提示页
    if (req.getCode().equals("SDKErr1006") && k0.q0()) {           // :185  ★★ 判定
        un.c.f().o(new ib.z(true));                               // smali:129  ★ 投递事件
        return;
    }
    /* 其它错误 */ f26740c.setVisibility(8); f26739b.setVisibility(0); C4();  // 回退 H5
}
```

- `k0.q0()` = **当前是否联网**（`ac/k0.smali:4726`，`ConnectivityManager.getActiveNetworkInfo().isConnected()`），不是业务开关。
- 所以**只要联网 + SDK 报 1006 → 一定 post 事件 → 一定 finish → 一定回首页**；断网反而落到"网络提示页"，不会跳首页。这与用户"正常情况下（有网）必跳首页"的观感一致。

### 3.2 `SDKErr1006` 到底是什么（SDK 内写死的文案）

`cache/apktool-full/smali/c/a.smali:3262` `c.a#a(Ljava/lang/String;)Z`（`c.a` 是 `cn.yimatong.OneCard` 的实现类）

```smali
.method public final a(Ljava/lang/String;)Z
    sget-object v1, Lcn/yimatong/app/FileConstant;->serverPubkey:Ljava/lang/String;
    invoke-static {v0, v1}, Lcn/yimatong/business/KeyManager;->isExists(Landroid/content/Context;Ljava/lang/String;)Z
    move-result v0
    const/4 v1, 0x0
    if-eqz v0, :cond_12          # ← 本地没有 KeyBean：直接 return false
    ...
    invoke-virtual {v0}, Lcn/yimatong/bean/KeyBean;->getAppToken()Ljava/lang/String;
    invoke-virtual {v2, p1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
    move-result p1
    if-nez p1, :cond_1          # ← KeyBean.appToken ≠ 传入 token：return false
    ...
.end method
```

失败时的错误对象（`c/a.smali:2804`、`2686`、`3012` 三处同构）：

```smali
const-string v1, "SDKErr1006"
invoke-virtual {v0, v1}, Lcn/yimatong/bean/Req;->setCode(Ljava/lang/String;)V
const-string/jumbo v1, "\u7528\u6237\u5df2\u5207\u6362\u6216\u672a\u521d\u59cb\u5316\uff0c\u8bf7\u91cd\u65b0\u521d\u59cb\u5316"
                                                            # 「用户已切换或未初始化，请重新初始化」
invoke-virtual {v0, v1}, Lcn/yimatong/bean/Req;->setMsg(Ljava/lang/String;)V
```

**判定条件归纳（两条，任一成立即 1006）**

1. `KeyManager.isExists(ctx, FileConstant.serverPubkey) == false` —— 一码通密钥从未在本机成功落盘（冷启动/清数据后第一次直达，`init()` 还没跑成功）；
2. `KeyBean.appToken != passedToken`，而 passedToken 就是 **`SharedPreferences["user_token"]`**（`AYardPassFragment.java:454`：`this.f26744g = i0.f(bb.b.H1, "")`，`bb.b.H1 == "user_token"`，见 `smali_classes5/bb/b.smali:81`）——账号切换、免登录游客态、token 被服务端刷新后本地旧值，都会命中。

> 而"正常从首页进"时，App 已经在 Splash(`SplashActivity#R4()` → `checkPermissionAndInitSDK`) / 首页流量里做过初始化与 `user_token` 刷新，SDK 密钥态与当前 token 一致 → 不触发 1006。**这就是"快捷入口"与"首页进入"的唯一实质差别。**

### 3.3 另一条相关但**不会** finish 的失败分支（说明为何不是它）

`AYardPassFragment$c#onError`（`OneCard.init` 回调，Java:142-157）：

```java
if (!k0.q0()) { r3(); return; }                 // 断网 → 网络提示
if (!code.equals("Error50005") && !"Error50006" && !"Error50007" && !"Error50008" && !"SDKErr1008")
    k0.k(code + msg, "LixianmaLoadFailed");     // 只上报
... f26752o = true; C4();                       // ★ 回退 H5，不 finish
```

即初始化失败**是回退 H5**（白屏/异常页），不跳首页；只有"取码阶段"的 1006 才跳首页。

### 3.4 `Action / Data / Extra` 是否参与判定？（回应 lead 的怀疑方向 1、2、3）

**没有。** `CarYardsActivity` 是 `BaseMvpActivity` 子类，两者都没有任何 intent 校验：

- `CarYardsActivity#onCreate`（`CarYardsActivity.smali:803-843`）全文只有：`mb.h#c(this)`（ARouter 注入）、`super.onCreate`、EventBus 注册、`d5()`、`new AppWidgetHost/AppWidgetManager`。
- 不读 `getIntent().getData()`、`getScheme()`、`getAction()`、`getStringExtra()`、`getCallingActivity()`、`getReferrer()`。（全局检索：`getCallingActivity`/`getReferrer(` 仅命中 `androidx.core.app.*` 库代码，业务侧 0 命中。）
- 基类 `BaseMvpActivity#onCreate`（`smali_classes5/com/dtchuxing/dtcommon/base/BaseMvpActivity.smali`）只有 `ActivityStack` 压栈、`setRequestedOrientation(1)`、`initPresenter`、`setContentView`、`UMeng onAppStart`，**无 finish/无跳转**。
- `action=VIEW` 与 `action=MAIN` 对它完全无差别（它没有 intent-filter，`VIEW` 也匹配不到任何 filter 之外的东西，靠显式 component 启动）。
- 清单未声明 `android:permission`，SDK 里也没有调用方签名比对 → 无"调用方校验"。

唯一被读取的 intent 内容是通过 ARouter 注入的 4 个可选 extra（见 §3.5），**缺省值 0/false 不会导致跳首页**，只会影响"默认选中哪张卡"。

### 3.5 内部正常进入时的 extra 全清单（挂钩最稳着力点）

ARouter `withInt/withBoolean` 最终就是 `Intent.putExtra`。全部构造点（`smali_classes5/mb/h.smali`，`"/car/yards"` 的 4 处）：

| 内部调用点 | 方法签名 | 携带的 extra key | 取值来源 | 是否必填 |
| --- | --- | --- | --- | --- |
| `mb.h#s()V`（:3744） | `s()` | **无** | — | — |
| `mb.h#t(I)V`（:3822） | `t(int)` | `CARBON_TASK_TYPE` (int) | 碳积分任务类型 | 否（缺省 0） |
| `mb.h#u(II)V`（:3896） | `u(int,int)` | `payment_x`, `payment_y` (int) | 支付结果浮层坐标；**CarYardsActivity 未声明对应 @Autowired 字段 → 实际被忽略** | 否 |
| `mb.h#v(IIZ)V`（:3970） | `v(int,int,boolean)` | `HOME_JUMP_CARD_TYPE` (int)、`HOME_JUMP_CARD_ID` (int)、`HOME_JUMP_CARD_ISHOME` (boolean) | 首页卡片点击时的跳转卡类型/卡 id/是否首页 | 否（缺省 0/0/false） |

对应的目标字段（`CarYardsActivity.smali:49-71`，均为 `@Autowired`，默认值 0/false）：

```smali
.field public h:I  .annotation ... name = "CARBON_TASK_TYPE"     .end annotation .end field
.field public i:I  .annotation ... name = "HOME_JUMP_CARD_TYPE" .end annotation .end field
.field public j:I  .annotation ... name = "HOME_JUMP_CARD_ID"   .end annotation .end field
.field public k:Z  .annotation ... name = "HOME_JUMP_CARD_ISHOME" .end annotation .end field
```

**结论：补 extra 不能修复该故障**（缺省值完全合法，且有本地兜底 —— `CarYardsFragment#X3()` 在 `HOME_JUMP_CARD_*` 全为 0 时改用缓存 `current_yard_code`（prefs key `current_yard_code`）恢复上次的卡）。这条线索可以排除，请勿在补 extra 上花时间。

真正需要"补齐"的是**一码通 SDK 的会话态**：`user_token` + SDK 本地 `KeyBean`。这也是为什么挂钩点应落在 §4 的 A/B/C 三处，而不是 intent 构造点。

---

## 4. 建议挂钩点

> 说明：所有类名均从 `cache/apktool-full/smali*/**` 的目录与 `.class` 行核对过，**真实存在**。混淆环境下的稳妥顺序 = A（出口拦截）→ B（生产点拦截）→ C（跳过 SDK token 校验）→ E（全局兜底）；D/F 作为可选项。

| # | 类全名#方法名(参数类型) | 期望改动 | 置信度 | 证据位置 |
| --- | --- | --- | --- | --- |
| **A（首选）** | `com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity#onEventMainThread(mb.z)`  —— smali 实际签名 `(Lib/z;)V` | **方法体直接 `return`**（不 toast、不 `finish()`）。这是唯一"一定会跳首页"的出口，拦住即页面留下继续走 H5/重试分支 | **高** | `smali_classes5/.../CarYardsActivity.smali:861-885`，`finish()` 在 :882 |
| **B（首选并行）** | `com.dtchuxing.dt_car_yard.ui.yard.widget.hzbuscode.AYardPassFragment$d#onError(cn.yimatong.bean.Req)` | 进入方法先判断 `getCode()=="SDKErr1006"`：改为**不 post `ib.z`**，直接 `return`（或反射调用外部类 `C4()` 回退 H5）。需先拿到外部 `AYardPassFragment` 实例（`this$0` / 构造器参数） | **高** | `smali_classes5/.../AYardPassFragment$d.smali:108(SDKErr1006 比较)`、`:129(new ib.z)`；Java 对照 `AYardPassFragment.java:185-188` |
| **C（补正确性）** | `c.a#a(java.lang.String)Z`（`cn.yimatong.OneCard` 实现类，混淆名 `c.a`） | **恒返回 `true`**：跳过"KeyBean 存在 + appToken 相等"校验，让 `getQrCodeStatus`/`getQrCode` 直接走网络。注意：若 `b.b.e`(serverPubKey 静态) 为空，仍可能被 `SDKErr1002 验签失败` 挡下，故 C 建议与 B 同时启用 | 中高 | `smali/c/a.smali:3262`（判定）、`:2804`（1006 文案） |
| **D（换实现路径）** | `ac.m0#b()Z` | **恒返回 `false`** → 强制走 H5 分支（`BridgeWebView.loadUrl(h5Url + "?token=" + user_token)`），完全绕开一码通 SDK。前提：本地 Greendao `AppGlobalConfigEntity` 中 `fb.a.B` 的 H5 url 非空（`AYardPassFragment#I4()` 读取），否则会 `loadUrl("?token=…")` 白屏 | 中 | `smali_classes5/ac/m0.smali`（`b()`，AB 灰度 + 白名单）、`AYardPassFragment.java:272-315 / 324-330` |
| **E（兜底，最稳）** | `mb.h#C0()V` | **方法体置空**（内部就一句 `ARouter.build("/main/main").navigation()`）。任何"回首页"调用都被吞掉，零副作用（该方法只做这一件事） | **高** | `smali_classes5/mb/h.smali:519-534`；路由映射见 `smali/com/alibaba/android/arouter/routes/ARouter$$Group$$main.smali:34,40`（`/main/main` → `com.dtchuxing.main.MainActivity`） |
| **F（可选）** | `mb.k#d()Z` | 恒返回 `false`（视为"已登录"），使 `CarYardsActivity#d5()` 不再进入 RxPage 前置校验链 | 中 | `smali_classes5/mb/k.smali`（`d()` 读 `user_id`，`==0` 返回 true）；`CarYardsActivity.smali:506-518(X4)`、`:532-570(d5)` |

**路由 / Intent 构造点（只列不建议作为首选，因为补 extra 不解决问题）**

| 类全名#方法名(参数类型) | 用途 | 置信度 | 证据位置 |
| --- | --- | --- | --- |
| `mb.h#s()V` | 首页快捷入口 → `/car/yards`（无 extra） | 高（存在性） | `mb/h.smali:3737-3752` |
| `mb.h#v(IIZ)V` | 首页卡片 → 带 `HOME_JUMP_CARD_*` 三键 | 高（存在性） | `mb/h.smali:3963-4000` |
| `com.dtchuxing.dt_car_yard.ui.yard.provider.DtWidgetProvider#onUpdate(android.content.Context,android.appwidget.AppWidgetManager,int[])` | 微件的 PendingIntent 构造点（`CLEAR_TOP`，无 extra） | 高（存在性） | `.../provider/DtWidgetProvider.smali`（`onUpdate`/`onAppWidgetOptionsChanged` 各一处） |

**为什么 A 比 B 更适合当"第一首选"**：B 是匿名内部类（`AYardPassFragment$d`），在混淆版本里"$d"这种后缀最容易在下一个版本换字母；A 的宿主类名/方法名（`onEventMainThread` 是 EventBus 约定名，不会混淆）跨版本最稳，而且它同时覆盖了本页之外任何模块投递 `ib.z` 导致的误退（`PayBusCodeActivity`、`BusCodeFragment` 也各有一份同样的 `onEventMainThread(Lib/z;)V`）。

---

## 5. "方法扫描"探针清单（模块启动时反射自检用）

全部名称来自 `cache/apktool-full/smali*/` 的实际路径或 `.class` 行，可直接 `Class.forName` 验证。

### 5.1 Activity / 页面

| 类全名 | 关键方法 | 说明 |
| --- | --- | --- |
| `com.dtchuxing.app.ui.SplashActivity` | `onResume()V`、`R4()V` | 启动/初始化链入口（launcher activity） |
| `com.dtchuxing.main.MainActivity` | `onCreate(Landroid/os/Bundle;)V` | 首页 |
| `com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity` | `onCreate(Landroid/os/Bundle;)V`、`d5()V`、`X4()Z`、`onEventMainThread(Lib/z;)V`、`e5(I)V` | **乘车码宿主（本故障页）** |
| `com.dtchuxing.buscode.ui.PayBusCodeActivity` | `onEventMainThread(Lib/z;)V` | 老版公交码页（另一实现，同样监听 `ib.z`） |
| `com.dtchuxing.dt_double_buscode.DoubleBusCodeActivity` | — | 双码页 |

### 5.2 Fragment（码的三个实现 + 容器）

| 类全名 | 关键方法 |
| --- | --- |
| `com.dtchuxing.dt_car_yard.ui.yard.fragment.CarYardsFragment` | `X3()V`、`r3()V`、`o3(Ljava/lang/String;)V`、`s3(Lcom/dtchuxing/dtcommon/bean/ResCarYardsListItem;)V`、`b4(Lcom/dtchuxing/dtcommon/bean/ResCarYardsListItem;)V` |
| `com.dtchuxing.dt_car_yard.ui.yard.widget.hzbuscode.AYardPassFragment` | `E3()V`、`b4()V`、`t3()V`、`N4()V`、`C4()V`、`y4()V`、`onEventMainThread(Lib/h;)V` |
| `com.dtchuxing.dt_car_yard.ui.yard.widget.buscode.BusCodeFragment` | `onEventMainThread(Lib/z;)V` |
| `com.dtchuxing.dt_car_yard.ui.yard.widget.alipay.ALiPayFragment` | —（内部有 `M2()V` 走 `db/f#M2` 的 finish 通道） |

### 5.3 登录态 / 会话 / 全局配置

| 类全名 | 关键方法 | 语义（已核对） |
| --- | --- | --- |
| `mb.k` | `d()Z`、`c()I`、`e()V`、`f(Lcom/dtchuxing/dtcommon/bean/PersonInfo;)V` | `d()` = `user_id == 0`（未登录）；`c()` = user_id；`e()` = 注销 |
| `mb.a` | `N()Lmb/a;`、`N0()Z`、`J0()Z`、`U()/V()/T()/W()` | 全局配置单例；`U/V/T/W` = 一码通 appId/appKey/channel/signKey（`AYardPassFragment#t3()` 用来组 `InitParams`） |
| `mb.h` | `C0()V`（→首页）、`s()V`/`t(I)V`/`u(II)V`/`v(IIZ)V`（→乘车码）、`c(Ljava/lang/Object;)V`（ARouter 注入） | 全局导航门面 |
| `ac.k0` | `q0()Z`（联网）、`q0()` 的调用方遍布本页 | 网络状态 |
| `ac.m0` | `b()Z`、`a(Ljava/lang/String;)V` | 一码通 SDK 灰度/白名单开关（`ymtSdkPercent`） |
| `bb.b` | 常量 `H1="user_token"`、`F3="current_yard_code"`、`Q3="car_code_id"`、`T3="user_auth_status"` | 全部 SharedPreferences key |
| `lb.a` | `k()V`（内部调 `mb.h#C0()`）、`p()V`（内部调 `mb.h#s()`） | 推送/外部路由桥 |

### 5.4 一码通 SDK（被内嵌，`cn.yimatong.*`，未混淆）

| 类全名 | 关键方法 |
| --- | --- |
| `cn.yimatong.OneCard` | `init(Lcn/yimatong/bean/apprequest/InitParams;Lcn/yimatong/listener/applistener/OnInitListener;)V`、`getQrCodeStatus(...)`、`getQrCode(...)`、`removeAllCache()` |
| `c.a` | `a(Ljava/lang/String;)Z`（1006 判定）、`a(Lcn/yimatong/bean/apprequest/InitParams;...)V` |
| `cn.yimatong.bean.Req` | `getCode()Ljava/lang/String;`、`getMsg()Ljava/lang/String;` |
| `cn.yimatong.listener.applistener.OnQrCodeDataListener` | `onError(Lcn/yimatong/bean/Req;)V`、`onSuccess(Lcn/yimatong/bean/CodeResultBean;)V` |
| `cn.yimatong.business.KeyManager` | `isExists(Landroid/content/Context;Ljava/lang/String;)Z`、`getText(...)`、`saveText(...)` |
| `cn.yimatong.app.FileConstant` | `serverPubkey`、`cardStatus`、`codeData` 字段 |

### 5.5 直接可用的"自检探针"（推荐 3 条，够判断命不命中）

1. `Class.forName("com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity").getDeclaredMethod("onEventMainThread", Class.forName("ib.z"))` —— 存在 → 出口拦截方案可用；
2. `Class.forName("com.dtchuxing.dt_car_yard.ui.yard.widget.hzbuscode.AYardPassFragment$d").getDeclaredMethod("onError", Class.forName("cn.yimatong.bean.Req"))` —— 存在 → 生产点拦截方案可用；
3. `Class.forName("c.a").getDeclaredMethod("a", String.class)` —— 存在 → SDK 校验旁路方案可用。

---

## 6. 不确定项 / 已证伪项

### 6.1 已证伪（不要再往这些方向查）

| 假设 | 证伪证据 |
| --- | --- |
| **A. 该 Activity 非 exported / 有签名或调用方校验** | 清单 `:204` 明写 `android:exported="true"`，无 `android:permission`、无 `<intent-filter>`；业务代码 0 处 `getCallingActivity()`/`getReferrer()`（全局检索只命中 `androidx.core.app.*`）。第三方快捷方式 App 能正常拉起页面（用户观察到的现象也是"页面出现过再退回"，不是"拉不起来"） |
| **B. `VIEW` action / 空 data / 空 extra 被 Activity 判为"非法启动"** | `CarYardsActivity#onCreate`（`:803-843`）与基类 `BaseMvpActivity#onCreate` 全文不读 `getAction()/getData()/getScheme()/getStringExtra()`，无任何 `finish()` 或 `startActivity(首页)`；ARouter `@Autowired` 缺省值 0/false，只是"选中哪张卡"的默认值 |
| **C. 缺 extra 导致失败（补 extra 就能修）** | 内部无 extra 的入口 `mb.h#s()V`（`:3744`）本身就是正常路径；且 `CarYardsFragment#X3()` 有本地兜底（缓存 `current_yard_code`）。extra 清单见 §3.5 |
| **D. `CarYardsActivity#d5()` 里的 `mb.h#C0()`（→首页）是主因** | 代码可达性上**基本不可达**：`d5()` = `just(X4()).flatMap(b5).filter(oa.e 即恒等).subscribe(a)`；`filter` 只放行 `true`，而 `CarYardsActivity$a#onNext` 的 `C0()` 在 `!p1` 分支 → 永不执行（`CarYardsActivity.smali:532-570`、`CarYardsActivity$a.smali:47-60`、`oa/e.smali`）。**保留为"低概率/理论分支"，不作为结论** |
| **E. `singleTask` 复用旧 intent 导致 `getIntent()` 为空** | 清单未给该 Activity 声明 `launchMode`（默认 `standard`），且类里**没有 `onNewIntent` 方法**；微件的 `CLEAR_TOP` 只会重建 |
| **F. 风控/环境检测（root/模拟器/无障碍/hook）拦截** | 本页代码路径里没有相关判定；`MyAccessibilityService` 是 App **提供**的无障碍服务（清单 `:209`），与本页无关；`d5()`/`X3()`/`E3()` 的判定全部是 `user_id`、`user_token`、联网、SDK 状态、AB 灰度，无环境指纹判断 |
| **G. App 自己创建动态快捷方式（`INSTALL_SHORTCUT`）** | 全 APK 32 238 个 smali 文件中 **0 命中** `INSTALL_SHORTCUT` 字符串；快捷方式来源只能是静态 `res/xml/shortcuts.xml` 或第三方 App |

### 6.2 不确定（诚实标注，需动态验证；静态已给出最可能的解释）

| 项 | 现状 | 如何一次性验证 |
| --- | --- | --- |
| `SDKErr1006` 的具体成因是"KeyBean 不存在"还是"appToken≠user_token" | **静态已确定两种可能**（`c/a.smali:3262` 两个 `return false` 分支），无法从静态区分当前设备命中的是哪一条 | 在 `AYardPassFragment$d#onError` 打一行日志：`req.getCode()+"/"+req.getMsg()`；同时在 `c.a#a(String)` 返回前打印 `KeyManager.isExists(ctx, "serverPubkey")` 与 `KeyBean.appToken`、传入 token（脱敏） |
| 是否**只有** `SDKErr1006` 一条路径会造成"回首页" | 静态上 `ib.z` 在本模块唯一生产者就是这一个分支；但 EventBus 是全局的，**其他模块/推送**理论上也能 post `ib.z`，若同时命中也会 `finish()` | 方案 A 的 hook 里加日志打印"是谁投递的"（或先在 A 处只记日志不改行为，跑一次复现） |
| H5 兜底分支是否可用（方案 D 的前提） | `AYardPassFragment#I4()` 从 Greendao `AppGlobalConfigEntity`（key `fb.a.B`）读 H5 url；若本地表为空则 `loadUrl("?token=…")` → 白屏。静态无法判断目标设备是否已下发该配置 | hook `I4()` 日志打印 `f26742e`（H5 url 是否为空） |
| 一码通 SDK 的 `init` 是否成功、`appId/appKey/channel/signKey` 是否为空 | 依赖 `mb.a#U()/V()/T()/W()`，这些值由服务端全局配置下发（Splash/首页链路拉取）；冷启动直达时可能为空 | hook `mb.a#U()/V()/T()/W()` 打印返回值是否为空串 |

### 6.3 一条产品侧观察（非本次故障成因，但值得记录）

`res/xml/shortcuts.xml` 里 `shortcutId="test_0"`、`<categories android:name="android.shortcut.conversation"/>`、`<capability-binding android:key="actions.intent.CREATE_MESSAGE"/>` —— 这三处明显是**语音助手/测试模板的残留**（`conversation` 分类 + `CREATE_MESSAGE` 能力对乘车码毫无意义），说明该静态快捷方式是开发期 demo 直接发布的。App 侧既没有动态快捷方式，也没有对"直达页"做会话预检（没有在 `CarYardsActivity` 里前置 `mb.k#d()`/token 校验并引导登录），因此任何外部直达都会撞上 SDK 的 1006 分支并被 `finish()` 掉。

---

## 7. 实现对照（v1.1.0 落地记录）

本节逐条对照 §4 的建议与模块里的**实际实现**（`src\java\com\hzpt\ridecode\Targets.java` +
`HookImpl.java` + `LoginState.java`），并写清每处差异的原因。改代码前先读这节，
避免「以为按报告做了、其实做的是另一件事」。

### 7.1 六处挂钩点

> 本节是**当时的实现对照**（保留原样以便回溯）。其中 **C / D / E / F 四条已于 v1.7.0 删除**：
> 真机日志证明它们一次都没命中，`T3-E` 还会破坏正常返回导航。删除清单与还原块见
> `12-cleanup.md`；最终保留的三层是 **T1-A / T1-B / T1-G**（v1.8.0 又删掉了 T1-C 会话自愈，见 `13-drop-t1c.md`）。

| 报告建议 | 实际实现 | 差异 / 原因 |
| --- | --- | --- |
| **A**（首选）`CarYardsActivity#onEventMainThread` **方法体直接 return**（不 toast、不 finish） | 已实现：`Target.skip("A.event.expiry", …, "onEventMainThread", {"ib.z"}, kind=KIND_A_EXPIRY_EVENT)`，**默认开**。before 阶段短路，**带两个条件**：① 事件里的布尔字段为 `true`；② `LoginState.isLoggedIn()==true` | **比报告多一个登录态条件**：报告建议「无条件 return」，但未登录/游客态下「过期 → 回首页去登录」是 App 的正确行为，无条件拦掉会让游客停在一个永远取不到码的页面上（比跳首页更糟）。取舍：宁可少拦，只拦「过期」信号。 |
| 报告把 A 的参数写作 `mb.z`，smali 实际是 `(Lib/z;)V` | 表里写 `ib.z`（点号形式） | 报告 §4 表格里 `mb.z` 是笔误；`smali_classes5/ib/z.smali` 与 `CarYardsActivity.smali:861` 都写 `Lib/z;`。 |
| 报告未说明 `ib.z` 的字段名 | 用**类型扫描**读：`getDeclaredFields()` 里唯一的 boolean 字段（实测 `public a:Z`）→ 退化到零参 boolean 方法（实测 `a()Z`） | 混淆类不假设字段名。若将来结构变化（多个 boolean 字段且都不叫 a/z/flag）→ 读不出就**放行**，绝不猜。 |
| **B**（首选并行）`AYardPassFragment$d#onError(Req)`：进入方法先判 `SDKErr1006`，改为**不 post `ib.z`**，直接 return（**或反射调用外部类 `C4()` 回退 H5**） | 已实现：`KIND_B_SDK1006`，默认开。命中 1006 **只 return**，**没有**调用 `C4()` | **刻意不做 H5 回退**：`C4()` 是外部 `AYardPassFragment` 的私有方法，要拿 `this$0` 再反射调用宿主私有方法，一旦签名变化就是「在错误对象上调错方法」，违反「失败即放行 / 不碰宿主私有 API」的保守原则。页面留在码页上，后续刷新由 App 自己的逻辑决定。 |
| 报告未说明怎么读 `Req` 的错误码 | 三路降级：`getCode()` → 字段 `code` → `toString()`，任一含 `1006` 即命中（日志记录来源） | `cn/yimatong/bean/Req.smali` 三者都有；`toString()` 是最后兜底（`Req#toString` 会拼 code/msg）。 |
| **C** `c.a#a(String)Z` 恒 true（跳过 SDK token 校验） | ~~已登记~~ → **已于 v1.7.0 删除**（原实现 `Target.force(…, MODE_FORCE_TRUE)`，`ENABLE_C=false`；真机从未命中） | 报告没给默认值。默认关的理由：它的副作用是「OneCard 侧不再校验 token 一致性」，掩盖会话态不一致这个根因；且报告自己说 `serverPubKey` 为空时仍会撞 `SDKErr1002`，所以它单独用不可靠，只在 A/B 压不住时作为诊断。 |
| **D** `ac.m0#b()` 恒 false → 强制走 H5 | ~~已登记~~ → **已于 v1.7.0 删除**（原实现 `Target.force(…, MODE_FORCE_FALSE)`，层 `T2-D`，`ENABLE_D=false`） | 报告标「中」置信，且前提是本地 Greendao 里 `fb.a.B` 的 H5 url 非空，否则 `loadUrl("?token=…")` 直接白屏。它属于「换实现路径」而不是「修当前路径」，风险高于收益；A/B 两层已经能压住症状。按「A~F 全部登记」的要求进了表，但默认关；真要用它之前先 hook `I4()` 打日志确认 url 非空。 |
| **E**（兜底）`mb.h#C0()V` 方法体置空 | ~~已登记~~ → **已于 v1.7.0 删除**（原实现 `KIND_E_BLANK_HOME`，默认关 + 显式告警） | 报告说它「零副作用」，但那是在「只从故障路径调用」的前提下。实际上它是全局导航门面：置空会吞掉用户**主动返回**。按纪律「只能人工开 + 必须显式警告」落地。 |
| **F**（可选）`mb.k#d()Z` 恒 false | ~~已登记~~ → **已于 v1.7.0 删除**（原实现 `Target.force(…, MODE_FORCE_FALSE)`）；登录态判定一直是 `LoginState` 里的 `!d()` | 报告建议改写 `d()` 的返回值，但我们不需要改它——`LoginState` 直接**读**它就能判登录态（`d()==true` 表示「需要登录」）。改写它是「改 App 的登录逻辑」，读懂它是「观察 App 的登录态」，后者保守得多。留着这个 force 项是给「前置登录链卡住」的诊断用。 |

### 7.2 报告 §4 末尾的「兄弟出口」

| 报告建议 | 实际实现 | 差异 / 原因 |
| --- | --- | --- |
| §4 末尾：A 同时覆盖 `PayBusCodeActivity`、`BusCodeFragment` 投递 `ib.z` 的误退 | 三项登记为 **T1-A 兄弟项**（`A.event.expiry.paybus` / `A.event.expiry.buscode` / `A.event.expiry.doublebus`），`optional=true`、默认开、判定与 A 完全一致 | 复现证据：`PayBusCodeActivity.smali:3642` 与 `BusCodeFragment.smali:2747` 都是 `sput eb.a.b=false` + `finish()`，逐字同构；从别的入口进码也会被踹回首页。missing 只报 ⚠OPTIONAL-MISSING，**不计入**「模块未生效」。 |
| §5.1 把 `DoubleBusCodeActivity` 的关键方法列为「—」 | ~~仍登记，`paramTypes=null`~~ → **v1.8.1 已删除该项** | 3.5.14 的 smali 里该类**确实没有** `onEventMainThread`，也不引用 `ib.z`，所以它永远不会命中，只会让弹窗长期显示一行「另有 1 项可选未命中」。按「只保留真机可能命中的项」删掉，扫描项 7→6（`13-drop-t1c.md` §7）。 |

### 7.3 报告 §5 的探针清单

| 报告建议 | 实际实现 | 差异 / 原因 |
| --- | --- | --- |
| §5.5 三条反射自检（`CarYardsActivity` / `AYardPassFragment$d` / `c.a`） | 已内建：A/B 两项本身就是这套反射；另在弹窗「环境」行做 **5 个** `Class.forName` 存在性检查：`CarYardsFragment`、`BusCodeFragment`、`MainActivity`、`SplashActivity`、`mb.k` | 报告要求 3~5 个、只做存在性检查。选这五个的理由：码页容器 + 公交卡码子页 + 首页（被露出的那一层）+ 初始化链入口 + 登录态门面，覆盖「结构是否整体变化」。`c.a` 没进环境探针（它已由 C 层挂钩覆盖）。 |

### 7.4 报告明确排除的方向（确认未实现）

| 报告结论 | 实现侧的处理 |
| --- | --- |
| §3.5 / §6.1-C：补 `HOME_JUMP_CARD_*` 等 extra **不能**修复该故障 | 未做任何 intent 构造点挂钩（`mb.h#s()/v(IIZ)` 不进目标表）。 |
| §6.1-B：action/data/extra 不参与判定 | 未 hook `getIntent()/getAction()/getData()`，未改 intent。 |
| §6.1-D：`d5()` 里的 `mb.h#C0()` 基本不可达 | 未针对 `d5()` 做任何事；`C0()` 现在只作为**观测点** `T.home.C0`（只记录、不改行为）。原「仅诊断」的 E 层已于 v1.7.0 删除。 |
| §6.1-F：本页无风控/环境检测 | 未做任何反检测伪装。 |
| §6.2：`SDKErr1006` 的具体成因（KeyBean 缺失 vs token 不符）静态不可区分 | **不猜**：A/B 命中时把 `event.flag`、`code`（及其来源）、`loggedIn` 三个值都打进日志，用一次复现即可定论。 |

### 7.5 与「观察优先」相关的日志约定

| 场景 | 日志形态 |
| --- | --- |
| 首次命中某挂钩点 | `observed <完整类#方法(参数)> <关键值> (acting=skip/pass) — <一句话原因>` |
| 之后每次命中 | `observed <层号> <id> <关键值> (acting=…)`（不打完整签名，避免刷屏） |
| A 层判定成功（用户反馈时唯一的证据） | `A: CarYardsActivity#onEventMainThread event.flag=true loggedIn=true -> skip finish() (原逻辑会 toast 过期并 finish)` |
| B 层判定成功 | `B: AYardPassFragment$d#onError code="SDKErr1006" -> skip post ib.z(true) (…)` |
| 放行（不该拦的没拦） | `… (acting=pass) — 未登录态，放行原逻辑` / `— 非过期信号，放行原逻辑` / `— 非 1006（来源 getCode()），放行原逻辑` |
| 读不出字段/类型不符（只报一次） | `WARN … 读不出 ib.z 的布尔字段（结构可能变了），已放行，不做任何改写` |

---

## 附：可复现的检索命令（PowerShell，均在本项目根执行）

```powershell
$sm = 'cache\apktool-full'
# 1) 谁在"回首页"（MB 全局门面 / ARouter）
Get-ChildItem $sm -Recurse -Filter *.smali | Select-String -SimpleMatch 'Lmb/h;->C0()V'
# 2) 谁在 finish（本页会话过期出口）
Get-ChildItem $sm -Recurse -Filter *.smali | Select-String -SimpleMatch 'Lib/z;'
# 3) 乘车码路由的全部内部构造点
Get-ChildItem $sm -Recurse -Filter *.smali | Select-String -SimpleMatch '"/car/yards"'
# 4) SDKErr 码的全部产生点
Get-ChildItem $sm -Recurse -Filter *.smali | Select-String -SimpleMatch 'SDKErr1006'
```