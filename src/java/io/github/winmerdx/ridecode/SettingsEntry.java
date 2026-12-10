/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 在宿主「设置」页里插一行「模块设置」（v1.6.0）。点开是模块自己的设置面板。
 * input   : SystemSettingActivity（ARouter /user/systemsetting）+ 宿主 View 树
 * output  : 一行原生 PersonalEntryView（首选）或自绘行（兜底）+ 点击 → SettingsPanel.show(activity)
 *
 * 施工图：docs/10-settings-entry.md（先读它，别在这里重新逆向）
 * 落地要点（每一条都是真机/静态分析换来的，改之前先看文档 §实现对照）
 * ------------------------------------------------------------------
 *   1) 挂钩点是 **SystemSettingActivity#initView()**，不是 onCreate ——
 *      该 Activity **没有覆写 onCreate**，挂 `SystemSettingActivity#onCreate` 会直接抛
 *      NoSuchMethodException（施工图 §4.0 有计数证据）。initView 每次进页面执行恰好一次，
 *      且此刻布局已 inflate、ButterKnife 已绑定、notchCompact 已处理完。
 *   2) 锚点一律**按 id** 定位 `tv_logout`（0x7f0906a9，来自 cache/apktool-full/res/values/public.xml），
 *      **绝不按 index**：游客态下 tv_logout 是 GONE（仍在树里），但「第 24 个子 View」这种写法
 *      在将来版本会脆。
 *   3) 插在 tv_logout **之前**：它自带 marginTop=30dp，插到后面会被那 30dp 的空白隔开，
 *      看起来像「多挂了一条野行」。
 *   4) 行优先用宿主自己的 `PersonalEntryView`（反射 new + setTitle/setRightDes/setIsShowIcon），
 *      它内部 inflate `layout_personal_entry.xml`，背景/字号/箭头/右边距全来自原布局 ——
 *      不是「仿」，就是原生那一行。反射拿不到才用自绘行（不引用宿主任何 drawable id）。
 *   5) 三道判定（锚点为 null / 父容器不是 LinearLayout / indexOfChild<0）任一不过 → 方案 C
 *      （android.R.id.content 底部叠卡片 + 给 ScrollView 补 paddingBottom），**并打日志说明走了 C**。
 *   6) 幂等：行上 setTag("module_settings_entry")，重复注入直接跳过。
 *   7) 宿主崩溃零容忍：每一步单独 try/catch，任何拿不到预期 View 的分支都只记日志并 return。
 */
package io.github.winmerdx.ridecode;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

public final class SettingsEntry {

    /* ------------------------------------------------------------ 施工图给的常量（逐个查实，不是猜的） */

    /** 设置页全名。ARouter 路由 /user/systemsetting，清单里唯一一个 name 含 Setting 的 activity。 */
    private static final String TARGET_ACTIVITY = "com.dtchuxing.user.ui.SystemSettingActivity";

    /** 挂钩方法：public void initView()。**不是 onCreate**（该类没覆写 onCreate）。 */
    private static final String HOOK_METHOD = "initView";

    /** 方案 A 失效时的兜底挂钩点（基类生命周期，after 阶段 initView 已经跑完）。 */
    private static final String BASE_ACTIVITY = "com.dtchuxing.dtcommon.base.BaseMvpActivity";

    /**
     * `@id/tv_logout` 的真实数值。
     *
     * 证据：`cache/apktool-full/res/values/public.xml`
     * `<public type="id" name="tv_logout" id="0x7f0906a9" />`
     *
     * 为什么写数字而不是 `R.id.tv_logout`：本模块**不带宿主的 R**（不参与宿主编译），
     * 编译期拿不到宿主的 R 类；运行时用数值 + 名字常量（见 ANCHOR_NAME）双保险：
     * 数值定位，日志里报名字，出问题时能一眼对回 public.xml。
     */
    private static final int ID_TV_LOGOUT = 0x7f0906a9;

    /** 锚点的可读名（只用于日志；也让「按 id 还是按名字」这件事在 dex 里留痕）。 */
    private static final String ANCHOR_NAME = "tv_logout";

    /** 行上的幂等 tag（重复注入直接跳过）。 */
    static final String TAG_ROW = "module_settings_entry";

    /** 方案 C 叠卡的幂等 tag。 */
    static final String TAG_OVERLAY = "module_settings_overlay";

    /** 宿主原生行控件（PersonalEntryView）与原生分割线（DTDivider）。 */
    private static final String HOST_ROW_CLASS = "com.dtchuxing.user.ui.view.PersonalEntryView";
    private static final String HOST_DIVIDER_CLASS = "com.dtchuxing.dtcommon.ui.view.DTDivider";

    /** 行标题。刻意叫「模块设置」而不是「设置」：本页第 1 行右侧灰字本来就叫「设置」。 */
    private static final String ENTRY_TITLE = "模块设置";

    /* 行样式（全部来自 docs/10-settings-entry.md §5，单位 dp/sp） */
    private static final float ROW_HEIGHT_DP = 54f;
    private static final float ROW_PAD_H_DP = 14f;
    private static final float TITLE_SP = 15f;
    private static final float STATUS_SP = 15f;
    private static final int COLOR_TITLE = 0xFF333333;
    private static final int COLOR_STATUS = 0xFF999999;
    private static final int COLOR_ROW_BG = 0xFFFFFFFF;
    private static final float DIVIDER_DP = 0.5f;

    /** 方案 C 的卡片边距/补偿（54dp 卡片 + 上下 15dp）。 */
    private static final float OVERLAY_MARGIN_DP = 15f;

    /** 已经装过钩子（Bootstrap 只跑一次，这里再挡一道）。 */
    private static volatile boolean sInstalled;

    /** 行到底用了哪种实现：`host` = 宿主 PersonalEntryView，`own` = 自绘行。只用于日志/文档对照。 */
    private static volatile String sRowSource = "未注入";

    private SettingsEntry() {
    }

    /* ============================================================ 安装 */

    /**
     * 挂 `SystemSettingActivity#initView()`（after）。
     *
     * initView 拿不到（类/方法改名）时**退一步**挂 `BaseMvpActivity#onCreate`（after）并按类名过滤 ——
     * 这是施工图 §4.0 给的可用备选；两条都不行就只记日志，本功能自动消失，不抛异常。
     *
     * @return true = 至少挂上一个钩子
     */
    static boolean install(ClassLoader cl) {
        if (sInstalled) {
            return true;
        }
        ClassLoader loader = cl != null ? cl : SettingsEntry.class.getClassLoader();
        int hooked = hookOne(loader);
        if (hooked <= 0) {
            hooked = hookBaseClass(loader);
        }
        sInstalled = hooked > 0;
        if (sInstalled) {
            Log.i("entry: 模块设置入口已就绪（挂钩 " + TARGET_ACTIVITY + "#" + HOOK_METHOD + " after）");
        } else {
            Log.w("entry: 没能挂上设置页钩子 —— 设置页里不会有「模块设置」入口（不影响其它功能）");
        }
        return sInstalled;
    }

    /** 挂子类自己的 initView() 。返回挂钩成功数（0 / 1）。 */
    private static int hookOne(ClassLoader cl) {
        try {
            Class<?> cls = Class.forName(TARGET_ACTIVITY, false, cl);
            Method m = cls.getDeclaredMethod(HOOK_METHOD);
            try {
                m.setAccessible(true);
            } catch (Throwable ignored) {
                // 部分实现不允许 setAccessible；public 方法本来也不需要
            }
            int n = HookApi.hookMethod(m, new InitViewHook());
            Log.i("entry: 挂钩 " + TARGET_ACTIVITY + "#" + HOOK_METHOD + "() → " + n);
            return n;
        } catch (Throwable t) {
            Log.w("entry: 挂钩 " + TARGET_ACTIVITY + "#" + HOOK_METHOD + " 失败（将尝试基类兜底）: "
                    + Log.brief(t));
            return 0;
        }
    }

    /** 兜底：挂基类 onCreate（after），进去后按类名过滤。 */
    private static int hookBaseClass(ClassLoader cl) {
        try {
            Class<?> cls = Class.forName(BASE_ACTIVITY, false, cl);
            Method m = cls.getDeclaredMethod("onCreate", android.os.Bundle.class);
            int n = HookApi.hookMethod(m, new CreateHook());
            Log.i("entry: 兜底挂钩 " + BASE_ACTIVITY + "#onCreate() → " + n);
            return n;
        } catch (Throwable t) {
            Log.w("entry: 兜底挂钩 " + BASE_ACTIVITY + "#onCreate() 也失败: " + Log.brief(t));
            return 0;
        }
    }

    /* ============================================================ 钩子体 */

    /** initView() after：布局已就绪，插行。 */
    static final class InitViewHook extends HookApi.Callback {

        @Override
        public Object after(Object thisObject, Object[] args, Object result) {
            try {
                if (thisObject instanceof Activity) {
                    inject((Activity) thisObject);
                }
            } catch (Throwable t) {
                // 设置页绝不能因为我们的入口崩掉
                Log.w("entry: initView 后注入失败（已忽略，设置页照常）: " + Log.brief(t));
            }
            return HookApi.KEEP;
        }
    }

    /** 基类 onCreate after：按类名过滤，只在设置页上动手。 */
    static final class CreateHook extends HookApi.Callback {

        @Override
        public Object after(Object thisObject, Object[] args, Object result) {
            try {
                if (!(thisObject instanceof Activity)) {
                    return HookApi.KEEP;
                }
                Activity activity = (Activity) thisObject;
                String name = activity.getClass().getName();
                if (!TARGET_ACTIVITY.equals(name)) {
                    return HookApi.KEEP;          // 不是设置页：安静放行（这里每次 Activity 创建都会命中）
                }
                inject(activity);
            } catch (Throwable t) {
                Log.w("entry: onCreate 后注入失败（已忽略）: " + Log.brief(t));
            }
            return HookApi.KEEP;
        }
    }

    /* ============================================================ 注入 */

    /**
     * 注入主流程：三道判定 → 方案 A；任一不过 → 方案 C。
     *
     * 每一步都单独 try/catch：任何拿不到预期 View 的分支都只记日志并返回，绝不 NPE。
     */
    static void inject(Activity activity) {
        if (activity == null) {
            return;
        }
        try {
            if (activity.isFinishing()) {
                Log.i("entry: 宿主已在 finishing，跳过注入");
                return;
            }
        } catch (Throwable ignored) {
            // isFinishing 读不到就当它还活着
        }

        View anchor = null;
        try {
            anchor = activity.findViewById(ID_TV_LOGOUT);
        } catch (Throwable t) {
            Log.w("entry: findViewById(" + ANCHOR_NAME + ") 抛异常: " + Log.brief(t));
        }

        ViewParent parent = null;
        if (anchor != null) {
            try {
                parent = anchor.getParent();
            } catch (Throwable t) {
                Log.w("entry: 取 " + ANCHOR_NAME + " 的父容器失败: " + Log.brief(t));
            }
        }

        // ---- 三道判定（施工图 §4.1「失败判定」）
        if (anchor == null) {
            Log.w("entry: 判定 1 不过 —— 拿不到 id/" + ANCHOR_NAME
                    + "（0x" + Integer.toHexString(ID_TV_LOGOUT) + "），布局可能变了 → 走方案 C");
        } else if (!(parent instanceof LinearLayout)) {
            Log.w("entry: 判定 2 不过 —— " + ANCHOR_NAME + " 的父容器不是 LinearLayout（实际 "
                    + (parent == null ? "null" : parent.getClass().getName()) + "）→ 走方案 C");
        } else {
            LinearLayout box = (LinearLayout) parent;
            if (box.indexOfChild(anchor) < 0) {
                Log.w("entry: 判定 3 不过 —— " + ANCHOR_NAME + " 不在该父容器里 → 走方案 C");
            } else if (injectInline(activity, box, anchor)) {
                return;                        // 方案 A 成功（或已经插过）
            }
        }
        injectOverlay(activity);
    }

    /* ------------------------------------------------------------ 方案 A：内层 LinearLayout 插行 */

    /**
     * 在 `tv_logout` 之前插「分割线 + 行」。
     *
     * @return true = 插好了（含「已经插过」的幂等情形）
     */
    private static boolean injectInline(Activity activity, LinearLayout box, View anchor) {
        try {
            if (box.findViewWithTag(TAG_ROW) != null) {
                Log.i("entry: 方案 A 已存在（tag=" + TAG_ROW + "，幂等跳过）");
                return true;
            }
            View row = buildRow(activity);
            if (row == null) {
                Log.w("entry: 行视图构建失败 → 走方案 C");
                return false;
            }
            row.setTag(TAG_ROW);
            row.setOnClickListener(new RowClick(activity));

            int index = box.indexOfChild(anchor);
            View divider = buildDivider(activity);

            boolean dividerAdded = false;
            try {
                if (divider != null) {
                    box.addView(divider, index);
                    dividerAdded = true;
                }
                box.addView(row, dividerAdded ? index + 1 : index);
            } catch (Throwable t) {
                // 半截插入（线进去了、行没进去）比没有更难看：把线撤掉再交给方案 C
                Log.w("entry: 方案 A 插入失败（已回滚分割线）: " + Log.brief(t));
                if (dividerAdded) {
                    try {
                        box.removeView(divider);
                    } catch (Throwable ignored) {
                        // 撤不掉也只是多一条 0.5dp 的线
                    }
                }
                return false;
            }
            Log.i("entry: 方案 A 注入成功 · 行=" + sRowSource
                    + " · 位置=第 " + index + " 位（" + ANCHOR_NAME + " 之前）· 父容器共 "
                    + box.getChildCount() + " 个子 View · 状态=" + ScanHistory.statusText());
            return true;
        } catch (Throwable t) {
            Log.w("entry: 方案 A 注入失败（已忽略，尝试 C）: " + Log.brief(t));
            return false;
        }
    }

    /* ------------------------------------------------------------ 方案 C：content 底部叠卡片 */

    /**
     * 兜底：在 `android.R.id.content` 底部叠一行卡片，并给 ScrollView 补 paddingBottom
     * 让最后一项仍能滚到卡片上方（否则会永久盖住「退出登录」）。
     */
    private static void injectOverlay(Activity activity) {
        try {
            View content = activity.findViewById(android.R.id.content);
            if (!(content instanceof ViewGroup)) {
                Log.w("entry: 方案 C 放弃 —— 拿不到 android.R.id.content");
                return;
            }
            ViewGroup root = (ViewGroup) content;
            if (root.findViewWithTag(TAG_OVERLAY) != null) {
                Log.i("entry: 方案 C 已存在（幂等跳过）");
                return;
            }
            View row = buildRow(activity);
            if (row == null) {
                Log.w("entry: 方案 C 放弃 —— 行视图构建失败");
                return;
            }
            row.setTag(TAG_OVERLAY);
            row.setOnClickListener(new RowClick(activity));

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, ROW_HEIGHT_DP));
            lp.gravity = Gravity.BOTTOM;
            int margin = dp(activity, OVERLAY_MARGIN_DP);
            lp.leftMargin = margin;
            lp.rightMargin = margin;
            lp.bottomMargin = margin;
            root.addView(row, lp);

            // 补 padding：卡片高 54dp + 上下各 15dp
            compensateScrollPadding(activity, root, dp(activity, ROW_HEIGHT_DP + OVERLAY_MARGIN_DP * 2f));

            Log.w("entry: 走了方案 C（叠卡片）—— 方案 A 的三道判定有任一不过，"
                    + "原因见上面 entry: 判定 N 不过 的日志；行=" + sRowSource);
        } catch (Throwable t) {
            Log.w("entry: 方案 C 也失败了（已忽略，设置页照常）: " + Log.brief(t));
        }
    }

    /** 给根 LinearLayout 里的 ScrollView 加底部 padding（无 id，按类型找）。 */
    private static void compensateScrollPadding(Activity activity, ViewGroup content, int addBottomPx) {
        try {
            if (content.getChildCount() < 1) {
                return;
            }
            View first = content.getChildAt(0);
            if (!(first instanceof LinearLayout)) {
                return;
            }
            LinearLayout root = (LinearLayout) first;
            for (int i = 0; i < root.getChildCount(); i++) {
                View child = root.getChildAt(i);
                if (child instanceof ScrollView) {
                    ScrollView sv = (ScrollView) child;
                    sv.setClipToPadding(false);
                    sv.setPadding(sv.getPaddingLeft(), sv.getPaddingTop(), sv.getPaddingRight(),
                            sv.getPaddingBottom() + addBottomPx);
                    Log.i("entry: 方案 C 已给 ScrollView 补 paddingBottom " + addBottomPx + "px");
                    return;
                }
            }
            Log.w("entry: 方案 C 找不到 ScrollView，底部卡片可能遮住最后一项");
        } catch (Throwable t) {
            Log.w("entry: 方案 C 补 padding 失败（已忽略）: " + Log.brief(t));
        }
    }

    /* ------------------------------------------------------------ 行视图 */

    /**
     * 造一行。
     *
     * 首选**反射实例化宿主自己的 `PersonalEntryView`**（内部 inflate 原生 item 布局，
     * 背景 item_list_bg、15sp/`#333333` 标题、29dp 箭头、36dp 右边距全部原生）；
     * 反射失败才退回自绘行（完全不引用宿主 drawable id）。
     */
    private static View buildRow(Context ctx) {
        View row = buildHostRow(ctx);
        if (row != null) {
            sRowSource = "host:PersonalEntryView";
            return row;
        }
        row = buildOwnRow(ctx);
        if (row != null) {
            sRowSource = "own:LinearLayout";
        }
        return row;
    }

    /** 宿主原生行（反射）。任何一步失败返回 null（由调用方降级）。 */
    private static View buildHostRow(Context ctx) {
        try {
            ClassLoader cl = ctx.getClass().getClassLoader();
            Class<?> cls = Class.forName(HOST_ROW_CLASS, false, cl);
            Constructor<?> ctor = cls.getConstructor(Context.class);
            Object obj = ctor.newInstance(ctx);
            if (!(obj instanceof View)) {
                Log.w("entry: " + HOST_ROW_CLASS + " 实例不是 View（?）");
                return null;
            }
            View row = (View) obj;
            Method setTitle = cls.getMethod("setTitle", String.class);
            Method setRightDes = cls.getMethod("setRightDes", String.class);
            Method setIsShowIcon = cls.getMethod("setIsShowIcon", boolean.class);
            setTitle.invoke(row, ENTRY_TITLE);
            setRightDes.invoke(row, ScanHistory.statusText());
            setIsShowIcon.invoke(row, Boolean.FALSE);   // 隐藏右侧 40dp 图片位（iv_icon）
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, ROW_HEIGHT_DP)));
            return row;
        } catch (Throwable t) {
            Log.w("entry: 反射实例化 " + HOST_ROW_CLASS + " 失败，退回自绘行: " + Log.brief(t));
            return null;
        }
    }

    /**
     * 自绘行（兜底）：54dp 高、白底、15sp `#333333` 标题 + 右侧 `#999999` 状态 + 一个 `›`。
     *
     * **不引用宿主任何 drawable id**：背景是代码建的 GradientDrawable，箭头是文字 `›`。
     */
    private static View buildOwnRow(Context ctx) {
        try {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundDrawable(solid(COLOR_ROW_BG));
            row.setPadding(dp(ctx, ROW_PAD_H_DP), 0, dp(ctx, ROW_PAD_H_DP), 0);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, ROW_HEIGHT_DP)));

            TextView title = label(ctx, ENTRY_TITLE, TITLE_SP, COLOR_TITLE);
            row.addView(title, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView status = label(ctx, ScanHistory.statusText(), STATUS_SP, COLOR_STATUS);
            status.setGravity(Gravity.END);
            status.setSingleLine(true);
            row.addView(status, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView arrow = label(ctx, "›", STATUS_SP, COLOR_STATUS);
            arrow.setPadding(dp(ctx, 6), 0, 0, 0);
            row.addView(arrow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return row;
        } catch (Throwable t) {
            Log.w("entry: 自绘行构建失败: " + Log.brief(t));
            return null;
        }
    }

    /** 宿主原生分割线（DTDivider，构造里已把颜色设为 #E5E5E5）；拿不到返回 null（不插线，不算错）。 */
    private static View buildDivider(Context ctx) {
        try {
            ClassLoader cl = ctx.getClass().getClassLoader();
            Class<?> cls = Class.forName(HOST_DIVIDER_CLASS, false, cl);
            Object obj = cls.getConstructor(Context.class).newInstance(ctx);
            if (!(obj instanceof View)) {
                return null;
            }
            View d = (View) obj;
            int h = dp(ctx, DIVIDER_DP);
            d.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, h < 1 ? 1 : h));
            return d;
        } catch (Throwable t) {
            Log.w("entry: 原生分割线不可用（不插线，继续）: " + Log.brief(t));
            return null;
        }
    }

    /* ------------------------------------------------------------ 点击 */

    /** 行被点了：打开模块设置面板。**静态类**（d8 的 non-static 嵌套类解析缺陷，见 ScanDialog 注释）。 */
    static final class RowClick implements View.OnClickListener {

        private final Activity mActivity;

        RowClick(Activity activity) {
            mActivity = activity;
        }

        @Override
        public void onClick(View v) {
            try {
                Log.i("entry: 「" + ENTRY_TITLE + "」被点击 → 打开模块设置面板");
                if (mActivity == null || mActivity.isFinishing()) {
                    return;
                }
                SettingsPanel.show(mActivity);
            } catch (Throwable t) {
                Log.w("entry: 打开模块设置面板失败（已忽略）: " + Log.brief(t));
            }
        }
    }

    /* ------------------------------------------------------------ 视图小工具 */

    private static TextView label(Context ctx, String text, float sp, int color) {
        TextView t = new TextView(ctx);
        t.setText(text == null ? "" : text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.DEFAULT);
        return t;
    }

    /** 纯色矩形（自绘行背景用；等价于宿主 item_list_bg 的白色底，但没有 ripple）。 */
    private static GradientDrawable solid(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        return d;
    }

    private static int dp(Context ctx, float v) {
        return ScanDialog.dp(ctx, v);
    }
}
