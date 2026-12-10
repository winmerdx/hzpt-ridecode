---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-10
status: active
summary: 杭州公共交通 3.5.14(111) 设置页施工图：页面身份（SystemSettingActivity /user/systemsetting）、24 子项视图树、文案锚点、A/B/C 注入方案与样式参数、风险清单、真机 3 步验证
env: Windows 11 / apktool 2.x 全量反编译（cache/apktool-full）+ PowerShell 静态检索；未改 APK、未安装、未连设备
---

# 10 — 「设置」页结构分析与模块设置入口注入施工图

> **数字修复说明（2026-12-10）**：本文一度被编辑脚本误伤 —— 全文的字符 `3` 被替换成 `.`
> （`3.5.14` → `..5.14`、`#333333` → `#......`、`smali:3517` → `smali:.517`）。
> 已按上下文逐类修复：版本号、十六进制色值、smali/xml 行号、dp/sp 数值、列表与树形编号；
> 其中 `MoreFragment.smali:3517`、`h.smali:870/943`、`SystemSettingActivity.smali:1432`、
> `PersonalEntryView.smali:38/256/296/318/334`、`public.xml:3672`、`activity_system_setting.xml:33`
> 等关键位置已**逐条对 `cache/apktool-full` 复核过**。若个别行号仍显突兀，以 `cache/apktool-full`
> 里的原文为准（那份 smali 全程只读，未受影响）。正文结论与分析不受影响。

分析对象：`杭州公共交通 3.5.14`，`versionCode 111`，`applicationId` 关联进程名 `com.dtdream.publictransport`（`apktool.yml: versionName 3.5.14 / versionCode 111 / minSdk 23 / targetSdk 31`）。

**只读分析**：未修改 APK、未安装、未连设备、未改模块源码。

证据前缀约定（均相对项目根 `C:\Users\winmer\Documents\ds4pj\hzpt-ridecode`）：

| 前缀 | 含义 |
| --- | --- |
| `cache/apktool-full/smali*/…` | 全量 smali（11 个 dex → `smali` … `smali_classes10`） |
| `cache/apktool-full/res/…` | 资源（`layout` / `values` / `drawable`） |
| `cache/apktool-full/AndroidManifest.xml` | 清单 |

---

## 0. 结论前置

| 问题 | 结论 | 关键证据 |
| --- | --- | --- |
| 「设置」是什么 | **独立 Activity**：`com.dtchuxing.user.ui.SystemSettingActivity`，ARouter 路由 `/user/systemsetting` | `AndroidManifest.xml:114`；`SystemSettingActivity.smali:16-18`（`@Route path="/user/systemsetting"`） |
| 在「我的」页里吗 | 不是 Fragment。`我的` tab 是 `MoreFragment`，它只是**入口**（左上角齿轮 `ifv_left`） | `smali_classes7/com/dtchuxing/mine/ui/MoreFragment.smali:3517-3528` |
| 用户实际路径 | **我的（底部 tab）→ 左上角齿轮图标 → SystemSettingActivity**（顶栏标题“设置”） | `mine_header.xml:4`（`@id/ifv_left` + `@string/iconfont_setting`）；`MoreFragment.smali:3521-3527`（埋点 `MoreVCSetUp` → `mb.h.G1()`） |
| 视图容器 | **`LinearLayout(vertical)` + `ScrollView`**，**不是 RecyclerView**；列表项是**固定 24 个子 View**（自定义 View + TextView + 分割线） | `res/layout/activity_system_setting.xml`（根 LinearLayout → ScrollView → 内层 LinearLayout，24 个直接子节点，实测解析） |
| 最后一项 | `@id/tv_logout`（退出登录按钮，第 **24**/24 个子节点） | `activity_system_setting.xml:33`；解析结果 `24. <TextView> id=@id/tv_logout` |
| 推荐注入方案 | **A：在内层 LinearLayout 里 `addView` 一个 `PersonalEntryView`（插入到 `tv_logout` 之前）**，挂钩点 `SystemSettingActivity#initView()` after | 见 §4.1 |
| 最大风险 | 该页**没有覆写 `onCreate`**，所以不能挂 `SystemSettingActivity#onCreate`；必须挂 `initView()` 或 `BaseMvpActivity#onCreate`。其次是**游客态下 `tv_logout` 为 GONE**（仍可取到，但别按 index 定位） | `SystemSettingActivity` 方法表中 `onCreate` 计数 = 0；`SystemSettingActivity.smali:1428-1477` |

---

## 1. 「设置」到底在哪个页面

### 1.1 候选穷举（4 条检索线，全部指向同一个类）

**(a) `AndroidManifest.xml` 里 name 含 Setting 的组件** —— 只有 1 个：

```xml
<!-- AndroidManifest.xml:114 -->
<activity android:name="com.dtchuxing.user.ui.SystemSettingActivity"/>
```

（同名 grep `Setting|setting` 的其余命中全是 `<uses-permission ...WRITE_SETTINGS/>`，见 8-15 行，属系统权限，与页面无关。）

**(b) `strings.xml` 里 `setting` 相关条目 + 谁引用它**

| 资源 | 值 | 行 | 被谁引用 |
| --- | --- | --- | --- |
| `@string/setting` | 设置 | `res/values/strings.xml:840` | ① `activity_system_setting.xml:7`（作为 `pev_login_password` 的 `personal_entry_des`，即“登录密码”行的右侧灰字）② `SystemSettingActivity.smali:2192-2198`（**顶栏标题**） |
| `@string/settings_me` | 设置 | `strings.xml:844` | **无引用**（全工程 smali 只出现在各模块 `R$string` 常量表，`res/**/*.xml` 无 `@string/settings_me`）→ 遗留/未用条目，**不能作为锚点** |
| `@string/iconfont_setting` | 图标字形 `U+E6B2` | `strings.xml:561` | `mine_header.xml:4`（我的页左上角齿轮图标） |
| `@drawable/setting`（`0x7f0802e8`） | 齿轮位图 | `public.xml:3672` | `activity_header.xml:10`（`@id/iv_right2`，`visibility=gone`，本页未用） |

> 注意：`settings_me` 这个看起来最像“设置”的键名**其实没被任何布局/代码使用**，按它定位会踩空。

**(c) 谁启动它** —— 全工程对路由常量的调用点只有 3 处（`mb.h` 是混淆后的路由常量+跳转类，`smali_classes5/mb/h.smali:335` 定义 `z = "/user/systemsetting"`，`:870 G1()V` / `:943 H1(Activity,NavigationCallback)` 是跳转方法）：

| 调用点 | 场景 |
| --- | --- |
| `smali_classes7/com/dtchuxing/mine/ui/MoreFragment.smali:3527` | **我的页左上角齿轮**（主路径） |
| `smali_classes4/com/dtchuxing/carbon/ui/CarbonTaskActivity.smali:683, 852` | 碳生活任务页 |
| `smali_classes8/com/dtchuxing/sdk/floatview/a$a.smali:55` | 悬浮窗菜单 → 设置 |
| `smali_classes6/com/dtchuxing/hybridengine/biz/Controller.smali:410` | H5 桥（`hybridengine` JSBridge 调起） |

**(d) 有没有第二个“设置页”** —— 没有。全 `res/**/*.xml` 中引用 `@string/setting` / `@string/settings_me` 的布局**只有** `activity_system_setting.xml` 一个；`activity_system_setting.xml` 也只有 `res/layout/` 一份（**无 `layout-land`/`layout-night`/`values-swXXX` 变体**）。

### 1.2 用户实际会点的路径

```
底部 tab「我的」
  └─ MoreFragment（fragment_more.xml）
       ├─ include mine_header.xml  ← 顶栏
       │     ├─ ifv_left  ：IconFontView，text=U+E6B2（齿轮，20sp），48×44dp，靠左
       │     │     └─ onClick → 埋点 "MoreVCSetUp" → mb.h.G1() → ARouter("/user/systemsetting")
       │     └─ ifv_right ：IconFontView，text=iconfont_message（消息中心，不是设置！）
       └─ include layout_mine_window.xml（用户卡 + 动态条目容器 + RecyclerView recy_more）
```

**证据（`MoreFragment.smali:3499-3529`）**：

```smali
:cond_1
sget v0, Lcom/dtchuxing/mine/R$id;->ifv_right:I        # .499
if-ne p1, v0, :cond_2
const-string p1, "MoreVCMyMessageCenter"               # .50. → 消息中心
invoke-static {p1}, Lac/k0;->j(Ljava/lang/String;)V
invoke-static {p1}, Lmb/h;->J0(I)V                     # .511
:cond_2
sget v0, Lcom/dtchuxing/mine/R$id;->ifv_left:I         # .517
if-ne p1, v0, :cond_.
const-string p1, "MoreVCSetUp"                         # .521 → 设置
invoke-static {p1}, Lac/k0;->j(Ljava/lang/String;)V
invoke-static {}, Lmb/h;->G1()V                        # .527 ★ 进入设置页
```

> ⚠️ 常见误判：**齿轮在左上角，不在右上角**。右上角 `ifv_right` 是消息中心。

### 1.3 进入后的页面标题

`initView()` 把顶栏标题写成 `R.string.setting`（= 设置）：

```smali
# SystemSettingActivity.smali:2179-2198
iget-object v0, p0, ...->mViewDivider:Landroid/view/View;   # 2189 先把 header 分割线隐藏
const/16 v1, 0x8
invoke-virtual {v0, v1}, Landroid/view/View;->setVisibility(I)V
iget-object v0, p0, ...->mTvHeaderTitle:Landroid/widget/TextView;
sget v., Lcom/dtchuxing/user/R$string;->setting:I
invoke-virtual {v1, v.}, Landroid/content/res/Resources;->getString(I)Ljava/lang/String;
invoke-virtual {v0, v1}, Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V
```

---

## 2. 该页的视图结构

### 2.1 布局文件与层级

布局：**`res/layout/activity_system_setting.xml`**（`initLayout()` 返回 `R$layout->activity_system_setting`，`SystemSettingActivity.smali:2068-2074`）。

实测解析出的树（用 XML 解析器逐节点遍历，非目测）：

```
LinearLayout            id=(none)  orientation=vertical  background=@color/CF4F4F4  h=fill_parent   ← 根
├─ <include>            layout=@layout/activity_header          （内含 id=layout_header 的 ConstraintLayout）
└─ ScrollView           id=(none)  h=wrap_content                              ← 滚动容器
   └─ LinearLayout      id=(none)  orientation=vertical  h=wrap_content        ← ★ 注入容器（无 id！）
      ├─ 1  PersonalEntryView  pev_login_password      h=54dp  mt=11dp   标题「登录密码」 右侧灰字「设置」
      ├─ 2  DTDivider                                   h=0.5dp
      ├─ 3  PersonalEntryView  pev_refund              h=54dp            标题「退款账户」 右侧「未设置」
      ├─ 4  TextView                                  h=38dp  13sp #999999  分组标题「账号绑定」
      ├─ 5  PersonalEntryView  pev_alipay              h=54dp            标题「支付宝」 右侧「未绑定」
      ├─ 6  DTDivider
      ├─ 7  PersonalEntryView  pev_wechat              h=54dp            标题「微信」 右侧「未绑定」
      ├─ 8  TextView                                  h=50dp  13sp #999999  说明「绑定之后，您可以使用支付宝、微信账号快速登录」
      ├─ 9  PersonalEntryView  pev_remindType          h=54dp            标题「提醒方式」 右侧「铃声+振动」
      ├─10  DTDivider
      ├─11  PersonalEntryView  pev_refreshTime         h=54dp            标题「刷新时间」 右侧「10秒/15秒/20秒」
      ├─12  DTDivider
      ├─13  PersonalEntryView  pev_controlTalk         h=54dp            标题「启动TalkBack」 右侧「开启」
      ├─14  DTDivider
      ├─15  PersonalEntryView  pev_time_style          h=54dp            标题「时间预测显示方式」
      ├─16  DTDivider
      ├─17  PersonalEntryView  pev_unregister          h=54dp            标题「注销账号」（游客态 GONE）
      ├─18  SwitchView         sv_push_enable          h=54dp  mt=10dp    标题「推送功能(上下车提醒)」+ Switch
      ├─19  DTDivider
      ├─20  SwitchView         sv_carbon_life_enable   h=54dp  visibility=GONE  标题「碳生活」
      ├─21  RelativeLayout     rl_float_view_hint      h=36dp  visibility=GONE  「悬浮窗权限已关闭…」+「立即去开启 >」
      ├─22  SwitchView         switch_view_show_float_view   h=54dp mt=10dp  「线路悬浮窗显示」
      ├─23  SwitchView         switch_view_show_background   h=54dp mt=0.5dp 「应用外悬浮窗显示」
      └─24  TextView           tv_logout              h=54dp  mt=30dp mb=20dp  ★最后一项「退出登录」
```

- 根 `LinearLayout`：`android:background="@color/CF4F4F4"`（= `#F4F4F4`），`fill_parent×fill_parent`（`activity_system_setting.xml:2`）。
- 内层 `LinearLayout`（第 24 个父容器）：**没有 `android:id`**（`activity_system_setting.xml:6`），只能通过父链或 `tv_logout.getParent()` 拿到。
- **没有 `RecyclerView`、没有 `ListView`**，纯静态 XML 展开。

### 2.2 列表 item 的布局文件与控件

本页有两种可复用 item 实现，都是**自定义 View 内部 inflate** 的：

**(1) `PersonalEntryView`（左标题 + 右灰字 + 右箭头）**
- 类：`com.dtchuxing.user.ui.view.PersonalEntryView extends RelativeLayout`（`smali_classes9/com/dtchuxing/user/ui/view/PersonalEntryView.smali:1-2`）
- item 布局：**`res/layout/layout_personal_entry.xml`**（`PersonalEntryView.smali:155-157`：`R$layout->layout_personal_entry` → `View.inflate(context, id, this)`）
- 控件（4 个，全部 ButterKnife `BindView`）：

| 控件 | id | 说明 | xml 行 |
| --- | --- | --- | --- |
| `IconFontView` | `@id/left_icon` | 20sp 图标，左边距 14dp，`visibility=gone`（默认不显示，只有 `personal_entry_left_icon_color` 有值才显示） | `layout_personal_entry.xml:4` |
| `TextView` | `@id/tv_title` | 15sp `#333333`，**宽 190dp 固定**，左边距 14dp，垂直居中 | `:5` |
| `ImageView` | `@id/iv_arrow` | 29×29dp，`arrow_right_new`，右边距 .dp，靠右 | `:6` |
| `ImageView` | `@id/iv_icon` | 40×40dp，右边距 36dp，靠右（图片型右侧内容，默认可见） | `:7` |
| `TextView` | `@id/tv_des` | 15sp `#999999`，右对齐、单行省略，右边距 36dp，位于 `tv_title` 右侧 | `:8` |

- 公开 API（可直接操作，无需反射）：
  `setTitle(String)`（`:334`）、`setRightDes(String)`（`:296`）、`setRightDesColor(@ColorRes int)`（`:318`）、`setIsShowIcon(boolean)`（`:256`）、`setIsShowRightDes(boolean)`（`:276`）、`getIconView()`（`:248`）
- 构造：`PersonalEntryView(Context)`（`:38-47`）→ 转调 `(Context, AttributeSet)` → 转调 `(Context, AttributeSet, int)`；**`AttributeSet` 可为 null**（`b()` 里 `obtainStyledAttributes(null,[I])` 不会崩，只是所有 attr 取默认值），因此**可以 `new PersonalEntryView(ctx)` 纯代码创建**，内部仍会 inflate 原生布局 —— 这是方案 A 能做到“一眼不像假的”的根本原因。
- 自带背景：`layout_personal_entry.xml:2` → `@drawable/item_list_bg`（`ripple #EFEFEF` 上覆 `#FFFFFF` 实心，`res/drawable/item_list_bg.xml`）。

**(2) `SwitchView`（左标题 + 右 Switch）**
- 类：`com.dtchuxing.user.ui.view.SwitchView`，item 布局 **`res/layout/layout_view_switch.xml`**
- 控件：`TextView @id/tv_title`（16sp `#333333`，左边距 14dp，`includeFontPadding=false`，`:4`）+ `android.widget.Switch @id/switchs`（`android:theme="@style/SettingSwitch"`，右边距 14dp，`:5`）
- 公开 API：`setTitle(String)`、`setChecked(boolean)`、`setCheckedChangeListener(...)`
- 背景同为 `@drawable/item_list_bg`

**(.) 分割线 `DTDivider`**
- 类：`com.dtchuxing.dtcommon.ui.view.DTDivider extends View`
- 默认颜色硬编码为 `R$color->CE5E5E5`（`smali_classes5/com/dtchuxing/dtcommon/ui/view/DTDivider.smali:51`，= `#E5E5E5`）；`res/values/colors.xml: <color name="CE5E5E5">#ffe5e5e5</color>`
- 本页用法：`layout_width=fill_parent`、`layout_height=@dimen/dp_0_5`（= 0.5dp），**无左右 margin**（全宽）。

### 2.. 「最后一项」的 id 与位置

**`@id/tv_logout`（`0x7f0906a9`）**，`activity_system_setting.xml:33`：

```xml
<TextView android:textSize="@dimen/sp_16" android:textColor="@color/C333333"
    android:gravity="center" android:id="@id/tv_logout"
    android:background="@drawable/item_list_bg"
    android:layout_width="fill_parent" android:layout_height="@dimen/dp_54"
    android:layout_marginTop="@dimen/dp_.0" android:layout_marginBottom="@dimen/dp_20"
    android:text="@string/logout" />
```

- 位置：内层 `LinearLayout` 的**第 24 个（最后一个）直接子节点**。
- 注意：`d6()` 在 `initView()` 里按**是否游客**给 `mTvLogout` 与 `mPevUnregister` 设可见性（`SystemSettingActivity.smali:1432-1477`：`mTvLogout` → `isTourist()` → `setVisibility`），所以**游客态下它是 `GONE`**；但 `GONE` 的 View 仍在 View 树里，`findViewById` 与 `getParent()` 依然有效，**只有“按 index 数第 24 个”这种写法在将来版本会脆**。推荐一律按 id 定位。

### 2.4 该页是 RecyclerView 吗？——不是（adapter 问题不适用本页）

- 本页无 `RecyclerView`，**没有 adapter / `getItemViewType` / 数据源**可言；内容全部写死在 `activity_system_setting.xml`。
- 但**「我的」页**（`MoreFragment`）里有一个真 RecyclerView，若你后续想改从“我的”页注入，这里有完整信息：
  - 控件：`@id/recy_more`（`layout_mine_window.xml:26`），被包在 `androidx.core.widget.NestedScrollView` 里，`setNestedScrollingEnabled(false)`（`MoreFragment.smali:2995`）
  - Adapter：**`xd.d`**（`extends BaseQuickAdapter<MoreBean, BaseHolder>`，`smali_classes7/xd/d.smali:1-13`），构造 `new xd.d(R$layout->layout_entry, list)`（`:33-35`）
  - **单一 item 类型**（只有一次 `addItemType`/构造传 layout，**没有 `getItemViewType` 覆写**）→ 全列表统一 `res/layout/layout_entry.xml`（`h=68dp`，`ifv_icon` + `tv_title` + `tv_des` + `iv_arrow` + `DTDivider view_space` + `tv_right` + `DtPointView view_point`）
  - 数据来源：**本地写死**。`MoreFragment.initView` 里 `new MoreBean` 直接用 `R$string` 常量拼（应用市场 `iconfont_market/market_score` `:2848-2850`、关于我们 `iconfont_about/about_me` `:2864-2866`、邀请码 `iconfont_invite/get_invite_code` `:2880-2882`、卡包 `iconfont_card_bag/card_bag` `:2924-2926`），再 `ArrayList.add` 成一串（`:2942-2966`），**不经接口**。
  - 结论：`recy_more` 的这个列表**不会因服务端内容刷新而被覆盖**（数据源在 `initView` 里一次成型）。但它**被 RecyclerView 自己 rebind**，任何塞进去的非 adapter 子 View 在 `notifyDataSetChanged()` 后要重新加 —— 这也是本页**不用** RV footer 方案的原因（见 §4.2）。

---

## .. 页面文案锚点表

> 用于“按文字定位”注入。**注意：本页没有「关于」「清除缓存」** —— 这两个是「我的」页的条目（`about_me` 只在 `MoreFragment` 代码里用，`@string/about_me` 在 `res/**/*.xml` 中零引用；全 `strings.xml` 无“清除缓存”）。若你在设置页找这两段文字，一定找不到，不要因此判定页面错了。

| 中文文案 | 资源名 | 值 | 出现位置 | 控件 |
| --- | --- | --- | --- | --- |
| **设置** | `setting` | 设置 | `activity_system_setting.xml:7`（右灰字）、`SystemSettingActivity.smali:2192`（顶栏标题） | `tv_headerTitle` / `pev_login_password.tv_des` |
| **登录密码** | `login_password` | 登录密码 | `activity_system_setting.xml:7` | `@id/pev_login_password`（第 1 项） |
| **退款账户** | `refund_account` | 退款账户 | `:9` | `@id/pev_refund`（第 . 项） |
| 未设置 | `no_setting` | 未设置 | `:9` | `pev_refund` 右侧 |
| **账号绑定** | `account_bind` | 账号绑定 | `:10` | 分组标题 TextView（第 4 项，38dp） |
| **支付宝** | `alipay` | 支付宝 | `:11` | `@id/pev_alipay`（第 5 项） |
| **微信** | `wechat` | 微信 | `:13` | `@id/pev_wechat`（第 7 项） |
| 未绑定 | `unbind` | 未绑定 | `:11, :13` | 右侧灰字 |
| 绑定提示 | `account_bind_tip` | 绑定之后，您可以使用支付宝、微信账号快速登录 | `:14` | 说明 TextView（第 8 项，50dp） |
| **提醒方式** | `remind_type` | 提醒方式 | `:15` | `@id/pev_remindType`（第 9 项） |
| 铃声+振动 / 系统铃声 / 小云铃声 / 仅震动 | `ring_vibrate` / — | 见 `strings.xml:816`；另三种在 `oh/b1.smali:11,1.,15` 硬编码 | `:15`；`SystemSettingActivity.smali:1652-1682` | `pev_remindType` 右侧 |
| **刷新时间** | `refresh_time` | 刷新时间 | `:17` | `@id/pev_refreshTime`（第 11 项） |
| 10秒/15秒/20秒 | — | 硬编码 `"10\u79d2"` 等 | `SystemSettingActivity.smali:31-35, 2921-2945` | `pev_refreshTime` 右侧 |
| **启动TalkBack** | `control_talk_open` | 启动TalkBack | `:19` | `@id/pev_controlTalk`（第 13 项） |
| 开启 | `control_open` | 开启 | `:19` | 右侧灰字 |
| **时间预测显示方式** | `show_time_style` | 时间预测显示方式 | `:21` | `@id/pev_time_style`（第 15 项） |
| **注销账号** | `unregister` | 注销账号 | `:23` | `@id/pev_unregister`（第 17 项，游客态 GONE） |
| **推送功能(上下车提醒)** | `push_enable` | 推送功能(上下车提醒) | `:24` | `@id/sv_push_enable`（第 18 项，Switch 行） |
| 碳生活 | `carbon_life_enable` | 碳生活 | `:26` | `@id/sv_carbon_life_enable`（第 20 项，默认 GONE） |
| **线路悬浮窗显示** | `float_view_show` | 线路悬浮窗显示 | `:31` | `@id/switch_view_show_float_view`（第 22 项） |
| **应用外悬浮窗显示** | `float_view_show_background` | 应用外悬浮窗显示 | `:32` | `@id/switch_view_show_background`（第 23 项）★**推荐插入点的上邻** |
| **退出登录** | `logout` | 退出登录 | `:33` | `@id/tv_logout`（第 24 项，最后一项）★**推荐插入点的下邻** |
| 悬浮窗权限已关闭，暂时无法显示。 | — | 硬编码 | `:28` | `rl_float_view_hint`（默认 GONE） |
| 立即去开启 > | — | 硬编码 | `:29` | `@id/tv_setting` |

**最稳的 . 个文字锚点**（值唯一、常显、不受服务端影响）：`退出登录`、`应用外悬浮窗显示`、`刷新时间`。

---

## 4. 注入点建议（A/B/C，按可行性排序）

### 4.0 三个方案共用的前提：挂哪个方法

**关键事实（会直接决定方案能不能落地）：`SystemSettingActivity` 没有覆写 `onCreate`。**

```text
SystemSettingActivity 的方法表（Select-String '^\.method' 实测）中不存在
".method public onCreate(Landroid/os/Bundle;)V" → 计数 = 0
```

它的生命周期由基类驱动（`smali_classes5/com/dtchuxing/dtcommon/base/BaseMvpActivity.smali:287-347`）：

```smali
# BaseMvpActivity.onCreate
invoke-virtual {p0}, ...->initPresenter()Ldb/e;        # .11  先建 presenter
invoke-virtual {p0}, ...->initLayout()I                # .21  取布局 id
invoke-virtual {p0, p1}, ...->setContentView(I)V       # .25  ★下面进 setContentView
```

```smali
# BaseMvpActivity.setContentView(I)V  (522-545)
invoke-super {p0, p1}, Landroidx/appcompat/app/AppCompatActivity;->setContentView(I)V   # 526 布局已加载
invoke-static {p0}, Lbutterknife/ButterKnife;->a(Landroid/app/Activity;)...           # 529 ★ButterKnife 绑定
invoke-virtual {p0}, ...->notchCompact()V                                            # 5.6 刘海 padding
invoke-virtual {p0}, ...->initView()V                                                # 5.9 ★子类 initView
invoke-virtual {p0}, ...->initOnClick()V                                             # 542
```

**结论：可用挂钩点（按推荐序）**

| 挂钩点 | 时机 | 评价 |
| --- | --- | --- |
| **`Lcom/dtchuxing/user/ui/SystemSettingActivity;->initView()V`（afterHookedMethod）** | 布局已 inflate、ButterKnife 已绑定、`notchCompact()` 已处理刘海、但业务数据还没填 | ★**首选**。方法确实存在于子类（`:2092`），每次进页面恰好执行 1 次，此时所有 `R.id.*` 都可用 |
| `Lcom/dtchuxing/dtcommon/base/BaseMvpActivity;->onCreate(Landroid/os/Bundle;)V`（after）+ `param.thisObject instanceof SystemSettingActivity` 过滤 | 同上，稍晚于 initView | 可用，但要判类型 |
| `SystemSettingActivity;->onResume()V`（after，`:2485`） | 每次回到前台都触发 | 兜底；**必须做幂等**（见 §4.1 判定 .），否则会加出多行 |

**不可用**：`SystemSettingActivity#onCreate`（不存在，hook 会直接抛 `NoSuchMethod`）。

取 View 的时机判定（三者都对）：`initView()` 内 → 一定非 null；`onCreate` 之后 → 一定非 null；`onResume` → 一定非 null。

**“拿不到就放弃”的统一判定**：任何一步拿到 `null`，或 `getParent()` 不是 `ViewGroup`，或 `indexOfChild(tv_logout) < 0`，就直接 `return`，**不要 retry、不要 fallback 到 `android.R.id.content` 强插**（否则出现“设置页顶部糊了一条”的破相，比没有更糟）。

---

### 4.1 方案 A（推荐）：在内层 LinearLayout 里 `addView` 一行原生 `PersonalEntryView`

**为什么推荐**
- 容器是**静态 `LinearLayout`**，`addView` 语义天然正确（顺序 = 视觉顺序）。
- 行控件用**原类 `PersonalEntryView`**，它自己 inflate `layout_personal_entry.xml`，背景是原生 `item_list_bg`，字号/颜色/箭头/右边距全部来自原布局 → **不是“仿”，就是原生那一行**。
- 无 adapter、无 rebind、无 `notifyDataSetChanged`，加进去就不会被清掉（§2.4 已验证本页无 RV；且页面代码里 `setContentView|inflate|removeAllViews|LayoutInflater` 的引用数 = 0，即**没有任何代码会重建这棵 View 树**）。

**施工步骤（伪代码，仅示意流程，不落模块代码）**

1. `initView()` after hook 里取锚点：
   ```
   TextView logout = (TextView) activity.findViewById(R.id.tv_logout);   // 0x7f0906a9
   if (logout == null) return;                                          // 放弃
   ViewGroup parent = (ViewGroup) logout.getParent();
   if (parent == null) return;                                          // 放弃
   int idx = parent.indexOfChild(logout);
   if (idx < 0) return;                                                 // 放弃
   ```
2. 幂等判定（**必做**）：
   ```
   if (parent.findViewWithTag("module_settings_entry") != null) return; // 已经插过了
   ```
   （`setTag` 一个固定字符串，避免 `onResume` 兜底时重复插入。）
3. 造行（**用原类，不要 inflate 自己的 XML**）：
   ```
   PersonalEntryView row = new PersonalEntryView(activity);     // 构造 (Context) 即可，attrs=null 安全
   row.setTag("module_settings_entry");
   row.setTitle("模块设置");                                     // 15sp #333333，原生
   row.setRightDes("");                                         // 右侧灰字留空；想显示版本号就填
   row.setIsShowIcon(false);                                    // 隐藏 40dp 右侧图片位（iv_icon）
   row.setLayoutParams(new LinearLayout.LayoutParams(
           ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));        // = @dimen/dp_54
   row.setOnClickListener(v -> openModuleSettings());           // 原类不自带点击
   ```
4. 插到 `tv_logout` **之前**（而不是 `tv_logout` 之后）：
   ```
   parent.addView(row, idx);          // 视觉位置：第 23 项之后、退出登录之前
   ```
   理由：`tv_logout` 带 `marginTop=30dp`、`marginBottom=20dp`（`activity_system_setting.xml:33`），**插在它后面会被那 30dp 空白隔开，看起来像“多挂了一条野行”**；插在它前面则会紧贴上一行的 `switch_view_show_background`，间距与其它相邻行一致。
5. 想要分割线（**可选，但强烈建议**，因为除了 `pev_login_password`/`sv_push_enable` 这种分组首行，其它行之间都有 0.5dp 线）：
   ```
   DTDivider d = new DTDivider(activity);                       // 类：com.dtchuxing.dtcommon.ui.view.DTDivider
   d.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp_px(0.5f)));
   parent.addView(d, idx);                                      // 线在上
   // 再 parent.addView(row, idx + 1);
   ```
   `DTDivider` 构造里已把颜色设为 `#E5E5E5`（`DTDivider.smali:51`），无需再设。

**克隆来源（如果要“克隆已存在行”的另一种写法）**
- 如果你更想 `inflate` 一份 `activity_system_setting.xml` 的单行，可以拿**第 23 项 `switch_view_show_background` 前的那条 `DTDivider` 的 `getLayoutParams()`** 做线样式参考；行的样式参考取 **`pev_refreshTime`**（`:17`，15sp 标题 + 右侧灰字，与本方案要加的“模块设置 → 版本号”语义最接近）：
  ```
  ViewGroup.LayoutParams lp = activity.findViewById(R.id.pev_refreshTime).getLayoutParams();
  row.setLayoutParams(new LinearLayout.LayoutParams(lp.width, lp.height));   // width=MATCH_PARENT, height=54dp
  ```
- padding 不用自己设：`layout_personal_entry.xml` 里 `tv_title` 已自带 `marginLeft=14dp`，`tv_des` 自带 `marginRight=36dp`，`iv_arrow` 自带 `marginRight=.dp`。

**失败判定**
- `findViewById(R.id.tv_logout)` 为 null → 布局变了（版本升级改 id）→ **放弃并降级到方案 C**，不要 `getChildAt(parent.getChildCount()-1)` 硬猜。
- `parent` 的类名不是 `android.widget.LinearLayout`（例如将来改成 `RecyclerView`）→ **放弃方案 A，改走方案 B**。判定代码：
  ```
  if (!(parent instanceof LinearLayout)) return;
  ```

---

### 4.2 方案 B（本页不适用；仅当改注入「我的」页时用）

**本页不是 RecyclerView，所以“footer item”在这里没有落点。** 若将来产品要求把入口放到「我的」页（`recy_more`），做法与取舍如下：

| 做法 | 评价 |
| --- | --- |
| `adapter.addFooterView(view)`（本项目用的是 `chad` 版 `BaseQuickAdapter`，**已内置该方法**，见 `MoreFragment.smali:3043` 现成用例 `addFooterView`） | ★**推荐**。`BaseQuickAdapter` 管理 footer 生命周期，不会被 `setNewData`/`notifyDataSetChanged` 冲掉 |
| `Wrap adapter`（自己再包一层） | 不必要。`xd.d` 是单 item 类型、结构简单，包一层收益低、维护成本高 |
| `addItemDecoration` | 只能画装饰（分割线/背景），**不能放可点击 View**；要自己算偏移 + 拦截 touch，最不稳。不建议 |
| 外层 `FrameLayout` 叠一条固定卡片 | 卡片不随列表滚动，且 `recy_more` 外面还套着 `NestedScrollView`（`layout_mine_window.xml:2`），层级再叠一层会盖住「我的」页底部条目。不推荐 |

**若真走这条路**：hook `MoreFragment#initView()`（`MoreFragment.smali:3117`）之后，取 `mRvMore` 的 adapter（字段 `f:Lxd/d;`，`:2988` 赋值），`addFooterView` 一个用 `layout_entry.xml` 风格（68dp、`sp_16/#333333`）的行；判定失败点：adapter 为 `null` 或已 `hasFooter`。

---

### 4.. 方案 C（兜底）：`android.R.id.content` 底部叠一张卡片

**仅在 A 的锚点全部失效（版本升级改了布局/id）时使用。**

- `android.R.id.content` 是一个 `FrameLayout`，`setContentView` 后其 **child 0 = 本页根 `LinearLayout`**（`activity_system_setting.xml:2`）。因此在 content 上加第二个 child，会**浮在整页之上**（层级更高，绘制在上面）。
- 关键差别：**卡片不随页面滚动**（`ScrollView` 在根 LinearLayout 内部滚，卡片在它外面）。本页内容约 700+dp，中低端机一屏放不下，**底部卡片会永久盖住「退出登录」**。

施工步骤：
1. `initView()` after 里：
   ```
   ViewGroup content = (ViewGroup) activity.findViewById(android.R.id.content);
   if (content == null || content.getChildCount() < 1) return;   // 放弃
   if (content.findViewWithTag("module_settings_overlay") != null) return;  // 幂等
   ```
2. 造卡片：
   ```
   LinearLayout card = new LinearLayout(activity);              // 横向：文字 + 箭头
   card.setOrientation(HORIZONTAL);
   card.setBackgroundResource(/* @drawable/item_list_bg 的等价物 */);
   FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(MATCH_PARENT, dp(54));
   lp.gravity = Gravity.BOTTOM;
   lp.leftMargin = lp.rightMargin = dp(15);                     // 15dp 与「我的」页卡片一致
   lp.bottomMargin = dp(15);
   content.addView(card, lp);
   ```
3. **必须补偿遮挡**：给 `ScrollView` 设 `setClipToPadding(false)` + `setPadding(0,0,0, dp(54+15*2))`，让最后一行能滚到卡片上方：
   ```
   ScrollView sv = (ScrollView) content.getChildAt(0).findViewById(/* 无 id，需遍历 */);
   ```
   实测该 `ScrollView` **也没有 id**，需从根 `LinearLayout` 的 child 里按类型找：
   ```
   View root = content.getChildAt(0);
   if (!(root instanceof LinearLayout) || root.getChildCount() < 2) return;
   View maybeSv = root.getChildAt(1);
   if (!(maybeSv instanceof ScrollView)) return;                // 放弃
   ```
- **失败判定**：拿不到 `content` / 根 child 结构不符 / 第二个 child 不是 `ScrollView` → 放弃（此时说明布局大改，方案 A 的假设也早就失效了，应回退到“不改布局，改在「我的」页入口旁加浮动按钮”这种完全不依赖设置页结构的形态）。

---

### 4.4 三方案对比

| | A（内层 LinearLayout addView） | B（RV footer） | C（content 叠卡片） |
| --- | --- | --- | --- |
| 本页可行性 | ★★★★★ | ✗ 本页无 RV | ★★★☆☆ |
| 视觉原生度 | 100%（原类 + 原 item 布局 + 原背景） | 100%（用 `layout_entry`） | 中（浮层，有阴影/位移感，易“一眼假”） |
| 随页面滚动 | 是 | 是 | **否** |
| 会不会被清掉 | 不会（无 RV、无重新 inflate） | 不会（adapter 管理） | 不会 |
| 遮挡风险 | 无 | 无 | **会遮住「退出登录」** |
| 依赖的脆弱点 | `R.id.tv_logout` 存在 | adapter 字段名 `f` | 根 child 顺序 |
| 代码量 | 最小 | 中 | 中 + 需要 padding 补偿 |
| **结论** | **采用** | 备用（换页时） | 仅 A 失效时兜底 |

---

## 5. 样式参数（照抄即可“像原生的那一行”）

> 全部取自 xml/smali 字面值，非估算。单位换算：本项目 dimen 全部是 `dip/sp` 直写（`res/values/dimens.xml`），代码里用 `TypedValue.applyDimension` 换算即可。

### 5.1 页面级

| 项 | 值 | 证据 |
| --- | --- | --- |
| 页面背景色 | **`#F4F4F4`**（`@color/CF4F4F4`） | `activity_system_setting.xml:2`；`colors.xml: <color name="CF4F4F4">#fff4f4f4</color>` |
| 顶栏背景 | `#FFFFFF`（`@color/titleBarBgColor`） | `activity_header.xml:2`；`colors.xml` |
| 顶栏高度 | `wrap_content`，内含元素高 **44dp** | `activity_header.xml:4-11`（`dp_44`） |
| 顶栏标题 | **17sp / bold / `#333333`**，左右 `margin 84dp`，居中单行 | `activity_header.xml:11`（`@dimen/sp_17`、`@color/titleBarColor=#ff333333`） |
| 顶栏返回图标 | 18sp IconFont，50×44dp，靠左 | `activity_header.xml:4` |
| 顶栏分割线 | 隐藏（本页 `initView` 主动 `setVisibility(8)`） | `SystemSettingActivity.smali:2179-2183` |
| 滚动容器 | `ScrollView`，`height=wrap_content` | `activity_system_setting.xml:5` |
| 主题 | `@style/AppTheme` = `Theme.AppCompat.Light.NoActionBar`，`windowNoTitle=true` | `AndroidManifest.xml: <application ... android:theme="@style/AppTheme">`；`styles.xml: AppTheme` |
| 屏幕方向 | 锁定竖屏（`setRequestedOrientation(1)`） | `BaseMvpActivity.smali:305` |

### 5.2 行（`PersonalEntryView`，方案 A 的克隆目标）

| 项 | 值 | 证据 |
| --- | --- | --- |
| 行高 | **54dp**（`@dimen/dp_54`） | `activity_system_setting.xml:7/9/11/…` 每行都写死 |
| 行宽 | `fill_parent` | 同上 |
| 行背景 | `@drawable/item_list_bg` = `ripple(#EFEFEF)` 包一层 `solid #FFFFFF` 的 rectangle | `layout_personal_entry.xml:2`；`res/drawable/item_list_bg.xml` |
| 主文字（左侧标题） | **15sp**，**`#333333`**（`@color/C333333`） | `layout_personal_entry.xml:5`（`@dimen/sp_15`） |
| 主文字左边距 | **14dp**（`@dimen/dp_14`） | `layout_personal_entry.xml:5` |
| 主文字宽度 | **固定 `190dip`**（不是 `wrap_content`，超出会截断） | `layout_personal_entry.xml:5` |
| 次文字（右侧灰字） | **15sp**，**`#999999`**（`@color/C999999`），右对齐、`singleLine`、`ellipsize=end` | `layout_personal_entry.xml:8` |
| 次文字右边距 | **36dp**（为右箭头留位） | `layout_personal_entry.xml:8` |
| 左图标（IconFont） | 20sp，左边距 14dp，**默认 `visibility=gone`**（仅当 `personal_entry_left_icon_color` 有值才显示） | `layout_personal_entry.xml:4`；`PersonalEntryView.smali:221-232` |
| 右箭头 | `@drawable/arrow_right_new`，**29×29dp**，右边距 **.dp**，垂直居中靠右 | `layout_personal_entry.xml:6` |
| 右图片位 | 40×40dp，右边距 **36dp**，默认可见（不想显示就 `setIsShowIcon(false)`） | `layout_personal_entry.xml:7` |
| 分割线 | **0.5dp** 高（`@dimen/dp_0_5`），颜色 **`#E5E5E5`**（`CE5E5E5`），全宽无 margin | `activity_system_setting.xml:8/12/…`（`dp_0_5`）；`DTDivider.smali:51` |
| 行间 marginTop 特例 | 仅 **分组首行**：第 1 行 `11dp`；第 18 行 `10dp`；第 22 行 `10dp`；第 23 行 `0.5dp`；第 24 行 `30dp` | `activity_system_setting.xml` 各行 `layout_marginTop` |

### 5.. 其它可能用到的

| 项 | 值 | 证据 |
| --- | --- | --- |
| Switch 行标题 | **16sp** `#333333`，左边距 14dp，`includeFontPadding=false` | `layout_view_switch.xml:4` |
| Switch 控件 | 右边距 14dp；`@style/SettingSwitch` → `colorControlActivated=#008DFF` | `layout_view_switch.xml:5`；`styles.xml: SettingSwitch`；`colors.xml: C008DFF=#ff008dff` |
| 分组标题文字 | 13sp `#999999`，高 38dp，`paddingLeft=14dp`，垂直居中 | `activity_system_setting.xml:10` |
| 说明文字 | 13sp `#999999`，高 50dp，`paddingLeft=14dp`，`paddingTop=8dp` | `activity_system_setting.xml:14` |
| 强调/链接色 | **`#008DFF`**（`@color/C008DFF`） | `activity_system_setting.xml:29`；`colors.xml` |
| 「退出登录」按钮 | 16sp `#333333`，`gravity=center`，高 54dp，`marginTop=30dp`，`marginBottom=20dp`，背景 `item_list_bg` | `activity_system_setting.xml:33` |
| 常用 dimen 值 | `dp_0_5=0.5`、`dp_.=.`、`dp_6=6`、`dp_11=11`、`dp_14=14`、`dp_15=15`、`dp_20=20`、`dp_29=29`、`dp_.0=.0`、`dp_.6=.6`、`dp_.8=.8`、`dp_40=40`、`dp_44=44`、`dp_48=48`、`dp_50=50`、`dp_54=54`；`sp_12/1./15/16/17` | `res/values/dimens.xml` |

---

## 6. 风险清单

| # | 风险 | 判定 | 依据 / 应对 |
| --- | --- | --- | --- |
| 1 | 这页是 Flutter / WebView / H5 | **否**，纯原生 | 本页 `SystemSettingActivity.smali` 中 `WebView|hybrid|H5` 命中仅为合成方法名 `H5(…)`（`SystemSettingActivity.smali:345`），无真实 WebView 引用；`smali/io/flutter` 不存在；页面由原生 xml inflate。→ 注入按原生 View 处理，无画布/JS 层干扰 |
| 2 | 服务端下发内容覆盖设置项 | **不会覆盖布局**；但**会有 3 处服务端/本地态影响“值”与“可见性”** | ① `AppSettingInfo`（`dtcommon/bean/AppSettingInfo.smali`）只承载“提醒方式”单个 `value`，`oh/b1` 明确日志 `"从服务器获取"/"从本地获取"`（`oh/b1.smali:505, 542`），**与布局无关**；② `R1(DevicePushStatusModel)` 只 `setChecked` 推送开关（`:1228-1290`），不动列表；③ `d6()` 按 `isTourist()` 控制 `tv_logout`/`pev_unregister` 的 `VISIBLE/GONE`（`:1432-1477`）。应对：按 **id** 定位，不按 index |
| . | RecyclerView 刷新把加的行清掉 | **本页无 RV，不存在此风险**。页面代码里 `setContentView / inflate / removeAllViews / LayoutInflater` 出现次数 = **0**，没有任何重建 View 树的路径 | `grep` 实测为空。→ 加进去的行活到 Activity destroy |
| 4 | Activity 重建导致行消失 | **旋转不会重建**（锁竖屏 `setRequestedOrientation(1)`，`BaseMvpActivity.smali:305`）；但**被系统回收/被 kill 后重进会重新 inflate** → 需 hook 每次执行 | `initView()` 是每次创建必经路径，天然幂等；若用 `onResume` 兜底，**必须 `setTag` 幂等**（§4.1 步骤 2） |
| 5 | 挂 `SystemSettingActivity#onCreate` 会失败 | **会失败**：该类未覆写 `onCreate`（方法表计数 0） | 改用 `initView()` 或 `BaseMvpActivity#onCreate`（§4.0） |
| 6 | 加的行被“悬浮窗权限提示”挤位/遮挡 | 不会 | `rl_float_view_hint`（第 21 项，`:27`）由 `Q5()` 单独 `setVisibility`（`:650-672`），只改自身可见性；且位于推荐插入点（第 24 项前）**之上**，插行后它仍在上面 |
| 7 | 游客态看不到锚点 | `tv_logout` 与 `pev_unregister` 游客态为 `GONE` | `GONE` 仍可 `findViewById`/`getParent`，方案 A 不受影响；但**别用 `getChildAt(2.)`，也别用“可见子节点下标”** |
| 8 | 版本升级后布局改动 | 真实风险，`apktool-full` 是 3.5.14(111) 快照 | 三道判定（§4.1 失败判定）任一不过就放弃 → 降级 C；再不行就不改设置页 |
| 9 | 深色模式 / 多语言变体导致样式不一致 | **本页无 `layout-night`、无 `values-*` 布局变体**（实测 `activity_system_setting.xml` 全工程仅 1 份） | 固定浅色；跟随系统深色时本页本身也不变，故插行不会“单独变色” |
| 10 | 插入行影响 `pev_login_password` 的“设置”灰字语义混淆 | 低 | 第 1 行右侧灰字就是“设置”（`activity_system_setting.xml:7` 的 `personal_entry_des`）；我们新增行的标题建议用 **「模块设置」**而非“设置”，避免与它重复 |

---

## 7. 真机上 . 步验证注入成功

> 前置：模块已装、作用域已勾选本应用、已强制停止并冷启一次（LSPosed 需要进程重启才注入）。

**第 1 步 —— 确认进的就是这个页面（身份验证）**

1. 手动走：底部「我的」→ **左上角齿轮** → 页面标题应为「设置」，第一行是「登录密码」。
2. 用 adb 二次确认（不需要 root）：
   ```
   adb shell dumpsys activity activities | findstr mResumedActivity
   ```
   ✅ 期望：`... com.dtchuxing.user.ui.SystemSettingActivity`
   ❌ 若是 `MoreFragment` 或别的 Activity → 走错页了，回 §1.2 重看路径（齿轮在**左上角**）。

**第 2 步 —— 确认行在、且“长得像原生”（样式验证）**

把设置页滚到最底部，检查 . 件事：

| 检查点 | ✅ 通过标准 |
| --- | --- |
| 位置 | 新行在「应用外悬浮窗显示」**下面**、「退出登录」**上面**；不是被 30dp 空白隔在退出登录之下 |
| 行高/字号/配色 | 与「刷新时间」那一行**像素级一致**：行高 54dp、标题 15sp `#333333` 左边距 14dp、右侧灰字 15sp `#999999` 右边距 36dp、右箭头 29dp `arrow_right_new` |
| 按压反馈 | 手指按下时**行背景有涟漪**（`ripple #EFEFEF` → `#FFFFFF`）；松手恢复 |

顺手记录一下分割线：新行上方应有 0.5dp / `#E5E5E5` 的线与上一行隔开（若没加，说明漏了 §4.1 步骤 5 —— 属于“可接受但不完美”）。

**第 . 步 —— 确认可点击 + 幂等 + 不丢**

1. 点新行 → 应进入模块设置页（或弹 Toast）；`logcat` 过滤模块 TAG 应有你的打开日志。
2. 返回键回到「我的」再进一次设置页 → 新行**仍只有 1 条**（说明幂等 tag 生效，没有重复 addView）。
3. `adb shell am force-stop com.dtdream.publictransport` 后冷启 → 再进设置页 → 新行**仍在**（说明 hook 挂在 `initView()` 而不是一次性初始化里）。
4. 切到游客态（未登录）再进设置页 → 新行**仍在**（证明没有依赖 `tv_logout` 的可见性）。

---

## 8. 证据索引（便于复核）

| 结论 | 文件:行 |
| --- | --- |
| Activity 注册 | `cache/apktool-full/AndroidManifest.xml:114` |
| 应用 label / theme | `AndroidManifest.xml`（`<application ... android:label="杭州公共交通" android:theme="@style/AppTheme">`） |
| 路由注解 | `smali_classes9/com/dtchuxing/user/ui/SystemSettingActivity.smali:16-18` |
| 路由常量定义 / 跳转方法 | `smali_classes5/mb/h.smali:335`（`z="/user/systemsetting"`）、`:870`（`G1()`）、`:943`（`H1()`） |
| 我的页齿轮入口 | `smali_classes7/com/dtchuxing/mine/ui/MoreFragment.smali:3517-3528` |
| 我的页顶栏 xml | `res/layout/mine_header.xml:4`（`ifv_left` + `iconfont_setting`） |
| 设置页布局 | `res/layout/activity_system_setting.xml`（1-.6 行，24 个子项） |
| 设置页 initLayout | `SystemSettingActivity.smali:2068-2074` |
| 设置页 initView / 标题 | `SystemSettingActivity.smali:2092-2239` / `:2186-2198` |
| 游客态可见性 | `SystemSettingActivity.smali:1428-1477` |
| 无 onCreate 覆写 | `SystemSettingActivity.smali` 方法表（`grep '\.method public onCreate'` = 0） |
| 基类生命周期顺序 | `smali_classes5/com/dtchuxing/dtcommon/base/BaseMvpActivity.smali:287-347`（onCreate）、`:522-545`（setContentView→bind→notchCompact→initView→initOnClick）、`:305`（锁竖屏） |
| 行控件类 | `smali_classes9/com/dtchuxing/user/ui/view/PersonalEntryView.smali:38-70`（构造）、`:107-238`（inflate `layout_personal_entry`）、`:248/256/276/296/.18/..4`（公开 API） |
| 行布局 | `res/layout/layout_personal_entry.xml:2-9` |
| Switch 行布局 / 类 | `res/layout/layout_view_switch.xml:2-6`；`smali_classes9/com/dtchuxing/user/ui/view/SwitchView.smali` |
| 分割线 | `smali_classes5/com/dtchuxing/dtcommon/ui/view/DTDivider.smali:51`（`CE5E5E5`）；`colors.xml` |
| 行背景 | `res/drawable/item_list_bg.xml` |
| 颜色 | `res/values/colors.xml`（`CF4F4F4=#fff4f4f4`、`C......`、`C999999`、`C008DFF`、`CE5E5E5`、`titleBarBgColor=#ffffffff`、`titleBarColor=#ff333333`） |
| 尺寸 | `res/values/dimens.xml` |
| 文案 | `res/values/strings.xml`（840 `setting`、844 `settings_me`（未引用）、620 `logout`、94. `unregister`、79. `refresh_time`、804 `remind_type`、850 `show_time_style`、788 `push_enable`、4.6/4.7 `float_view_*`、561 `iconfont_setting`=`U+E6B2`） |
| 我的页 RV / adapter | `res/layout/layout_mine_window.xml:26`；`smali_classes7/xd/d.smali:33-35`（`layout_entry`）；`MoreFragment.smali:2969-2995`（本地 static list 构建） |
| 服务端 bean（仅提醒方式） | `smali_classes5/com/dtchuxing/dtcommon/bean/AppSettingInfo.smali`；`smali_classes9/oh/b1.smali:505,542,580-640` |
| 版本 | `cache/apktool-full/apktool.yml`（`versionName 3.5.14 / versionCode 111 / minSdk 23 / targetSdk 31`） |

---

## 9. §实现对照（v1.6.0 落地结果）

> 本节是「施工图 → 实际代码 → 差异原因」的逐条对账。**代码是唯一事实**，施工图与代码不一致时以本节为准；
> 施工图正文（§0~§8）保持原样，作为当时的静态分析留档。
>
> 产物：`output\HZPT-RideCodeFix-1.6.0.apk`（versionCode 8）· `scripts\verify.py` **154/154 PASS**
> 代码：`src\java\com\hzpt\ridecode\SettingsEntry.java`（注入）、`SettingsPanel.java`（面板）、
> `ScanHistory.java`（最近扫描快照）；装配点在 `Bootstrap.run` 的 `SettingsEntry.install(cl)`。

### 9.1 注入结果一句话

**方案 A 成功路径（内层 `LinearLayout` 里 `tv_logout` 之前插一行原生 `PersonalEntryView`）**，
兜底方案 C（`android.R.id.content` 叠卡片 + 给 `ScrollView` 补 paddingBottom）**实现了但默认不会走到**，
一旦走到必打 `entry: 走了方案 C` 日志（`verify.py` 反向断言了这句话在 dex 里）。

### 9.2 逐条对账

| # | 施工图要求 | 实际实现 | 差异 / 原因 |
| --- | --- | --- | --- |
| 1 | 设置页 = `com.dtchuxing.user.ui.SystemSettingActivity` | 同名常量 `SettingsEntry.TARGET_ACTIVITY`，`Class.forName` 后 `getDeclaredMethod("initView")` | 一致（§1 结论被直接采用，未重新逆向） |
| 2 | 挂 `initView()` after，**不能挂 `onCreate`** | `HookApi.hookMethod(initView, InitViewHook)`；`onCreate` **完全没挂** | 一致。该类没有覆写 `onCreate`，挂它必抛 `NoSuchMethodException` |
| . | —— | 额外：`initView` 挂不上时退一步挂 `BaseMvpActivity#onCreate`（after）+ 按类名过滤 | 施工图 §4.0 把这条列为「可用备选」；只在 `initView` 拿不到时才启用，属于纯增益 |
| 4 | 锚点 `@id/tv_logout`，**按 id 不按 index** | `activity.findViewById(0x7f0906a9)`；数值来自 `cache/apktool-full/res/values/public.xml` | **差异**：模块不编译宿主的 `R`（不参与宿主编译），拿不到 `R.id.tv_logout`，只能写数值。为可回溯，另存 `ANCHOR_NAME = "tv_logout"` 进日志（也让这个 id 名在 dex 里留痕，`verify.py` 精确断言它） |
| 5 | `getParent()` 必须是 `LinearLayout` | `if (!(vp instanceof LinearLayout))` → 记日志 → 走 C | 一致（判定 2） |
| 6 | `indexOfChild(tv_logout) >= 0` | `box.indexOfChild(anchor) < 0` → 走 C | 一致（判定 .） |
| 7 | 行首选**宿主原生 `PersonalEntryView`**（`setTitle` / `setRightDes` / `setIsShowIcon(false)`） | `Class.forName(...).getConstructor(Context.class).newInstance(ctx)` + 三个方法反射调用；`setIsShowIcon(false)` 隐藏右侧 40dp `iv_icon` | 一致。**必须反射**（编译期没有宿主类型）；构造用 `(Context)` 单参，`AttributeSet=null` 在 `obtainStyledAttributes` 里是合法的 |
| 8 | 兜底自绘行：54dp、白底、15sp `#333333` + 右侧 `#999999` + `›`，**不引用宿主 drawable** | `buildOwnRow`：`GradientDrawable` 纯白底 + 三个 `TextView`（标题/状态/`›`），全部 `android.*` | 一致。**行视觉来源最终是 `host:PersonalEntryView`**（反射成功），自绘行只是兜底；注入成功日志里会打 `行=host:PersonalEntryView` 或 `行=own:LinearLayout` |
| 9 | 行高 54dp / 宽 MATCH_PARENT | `new LinearLayout.LayoutParams(MATCH_PARENT, dp(54))` | 一致 |
| 10 | 分割线：0.5dp / `#E5E5E5`，原生 `DTDivider` | 反射 `DTDivider(Context)`（构造里已把颜色设成 `CE5E5E5`），高度 `max(1px, dp(0.5))` | **差异**：同样因为拿不到宿主 R 而必须反射；反射失败就**不插线**（不插线不影响功能，也不算错，只记日志） |
| 11 | 插到 `tv_logout` **之前**（不是之后） | `parent.addView(divider, index)` + `parent.addView(row, index + 1)`；无分割线时 `addView(row, index)` | 一致（`tv_logout` 自带 30dp marginTop，插后面会被空白隔开） |
| 12 | 幂等：`setTag("module_settings_entry")` | `TAG_ROW` + `parent.findViewWithTag(TAG_ROW) != null` → 直接返回；C 路径用 `TAG_OVERLAY` | 一致（两个 tag 都进了 dex 并被断言） |
| 1. | 三道判定任一不过 → 方案 C，且**必须日志说明走了 C** | `injectOverlay`：`android.R.id.content` 底部 `FrameLayout` 叠行，`BOTTOM + 左右/下 15dp`；再遍历根 `LinearLayout` 找 `ScrollView` 加 `paddingBottom = 54+15*2 dp`（`setClipToPadding(false)`）；末尾 `Log.w("entry: 走了方案 C…")` | 一致。**未采用**施工图 §4.. 里「按 root child 序号判结构」那种脆写法，改成「遍历子 View 找 `ScrollView`」，找不到只 warn |
| 14 | 行右侧状态：`11/11 通过` / `1 项异常` / `未扫描` | `ScanHistory.statusText()`：**先读进程内 `ScanReport.get()`**（含用户刚点的重扫），没有才读 `ModulePrefs` 里落盘的快照，都没有 → `未扫描` | **新增**：施工图没有这一层。跨进程要能显示上次结论，必须有落盘快照（`ScanHistory` + 5 个 prefs 键） |
| 15 | 点击 → 打开模块设置面板 | `RowClick`（静态类）→ `SettingsPanel.show(activity)` | 一致（面板形态见 `docs\11-module-settings.md`） |
| 16 | `onResume` 兜底 + 必须幂等 | **没有**挂 `onResume` | **差异（有意）**：`initView` 每次进页面恰好一次、天然带幂等 tag，`onResume` 只在「切后台再回来」时多跑一遍，收益为零、风险非零，故不挂 |
| 17 | 「拿不到就放弃、不要强插」 | 三道判定都失败才走 C；C 也失败只记日志 | **差异（有意）**：任务书要求「A 不过 → 必须日志说明走了 C」，所以 C 是**受控兜底**而不是「强插」。C 的每一步仍然先验证再动手（content 不是 `ViewGroup` → 直接放弃） |
| 18 | 样式参数 §5 | 原生行不需要设任何样式（全部来自 `layout_personal_entry.xml`）；自绘行按 §5.2 写死 54dp / 15sp `#333333` / `#999999` / 左边距 14dp | 一致 |

### 9.. 与施工图不一致的三处，为什么

1. **`R.id.tv_logout` → 数值常量 `0x7f0906a9`**：模块是独立 APK，`javac`/`d8` 时没有宿主的 `R` 类。施工图写的是伪代码（假设能引用宿主 R），落地只能取 `public.xml` 里的数值。风险控制：写死数值 + 名字常量 + 三道判定，任一对不上就降级而不是崩。
2. **`PersonalEntryView` / `DTDivider` 全部走反射**：同上。代价是 4 次反射调用（`getConstructor` + 3 个 setter），只在进设置页时发生一次，可以忽略。
3. **没挂 `onResume`**：见上表 #16。副作用是——**行上的状态文案是「进入设置页那一刻」的快照**。若扫描结果在页面停留期间变化（例如补扫 .s/10s 后命中更多项），要退出再进一次才会刷新。这是刻意的取舍（避免 `onResume` 反复注入 + 反复读 prefs）。

### 9.4 失败时的表现（零崩溃契约）

| 分支 | 表现 | 日志 |
| --- | --- | --- |
| 找不到 `initView` | 设置页里没有「模块设置」入口，其它一切正常 | `entry: 挂钩 …#initView 失败（将尝试基类兜底）` |
| 找不到 `tv_logout`（布局改版） | 走 C：底部叠一行，`ScrollView` 补 padding | `entry: 判定 1 不过 —— 拿不到 id/tv_logout …→ 走方案 C` + `entry: 走了方案 C` |
| 反射不出 `PersonalEntryView` | 用自绘行（外观仍有 54dp / 15sp / `#333333`） | `entry: 反射实例化 … 失败，退回自绘行` |
| `android.R.id.content` 都拿不到 | 什么都不加 | `entry: 方案 C 放弃 —— 拿不到 android.R.id.content` |
| 任何一步抛异常 | 设置页照常 | `entry: … 失败（已忽略，设置页照常）` |

### 9.5 真机 3 步验证（与 §7 对应，v1.6.0 版）

1. **进页面**：底部「我的」→ **左上角齿轮** → 标题「设置」、第一行「登录密码」。
2. **看行**：滚到最底，`应用外悬浮窗显示` 下面、「退出登录」上面应该多一行
   **「模块设置」**，右侧灰字是 `11/11 通过` 或 `1 项异常`；按下有涟漪（原生行 = 原生 `item_list_bg`）。
3. **点开 + 幂等**：点它 → 弹出「模块设置」面板（五行信息 / 操作 / 三个开关 / 底部日志指引，正式版 1.0.0 的形态见 `11`；
   正式版 1.0.0 的形态见 `11`）；
   返回再进一次设置页 → 行仍然**只有一条**；`adb shell am force-stop com.dtdream.publictransit`
   后冷启再进 → 行仍在（说明钩子挂在 `initView`，不是一次性初始化）。
   过滤日志：`adb logcat -s HZPT | findstr entry:` 应看到
   `entry: 方案 A 注入成功 · 行=host:PersonalEntryView · 位置=第 23 位（tv_logout 之前）`。
