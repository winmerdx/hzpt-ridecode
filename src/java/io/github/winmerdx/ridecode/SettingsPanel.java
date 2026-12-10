/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 「模块设置」面板（v1.6.0）。纯代码构建的滚动卡片：信息 / 操作 / 三个开关 / 底部。
 * input   : 宿主 Activity（设置页）+ ModulePrefs（三个开关）+ ScanReport/ScanHistory（最近扫描）
 * output  : 一个非阻塞 Dialog；开关一改就写 ModulePrefs（立刻生效）
 *
 * 视觉与 ScanDialog 一致（docs/01-architecture.md §8、docs/09-scan-ui.md §4）
 * ----------------------------------------------------------------------
 *   * 圆角 16dp 卡片、内边距 20/16/20/16、深浅色自适应 ——
 *     直接复用 `ScanDialog.Palette` / `ScanDialog.rounded` / `ScanDialog.dp`，
 *     不复制一份配色表（复制两份必然漂移）。
 *   * **没有顶部色条**（v1.7.1 按用户要求去掉，两个窗口一起去）：卡片顶部直接就是标题。
 *   * **v1.0.0 精简**：删掉标题下的「模块 x.y.z · LSPosed API 102」副标题，删掉「状态」分区
 *     标题与「后端」「扫描详情」两行，行内不再带 `(versionCode)` 括号；「模块」改名「模块版本」。
 *     剩下的五行是「框架版本 / API 版本 / 目标版本 / 模块版本 / 最近扫描」，顺序即排障顺序。
 *
 * 三条纪律（沿用 ScanDialog，一个字都没放松）
 * ------------------------------------------
 *   1) **不引用宿主任何资源 id**：没有 layout/string/drawable，文案全是字面量，
 *      圆角/颜色/字号全是 dp/sp + GradientDrawable。
 *   2) **全部 try/catch**：面板崩掉绝不允许影响目标 App 的设置页（铁律：失败即放行）。
 *   3) **宿主 finishing 时不弹**；同一个时刻只允许一个面板。
 *
 * 为什么「重新扫描」不自己调 ScanRunner.start
 * ------------------------------------------
 * `ScanDialog.show(activity)` 内部就是 `ScanRunner.start(...)` + 扫描状态机（见该类注释）。
 * 若先自己 start 一次，ScanDialog 会抢不到扫描线程（`sRunning` 已被占），界面会走到
 * 「扫描未启动 · 上一轮扫描还没结束」这个诚实终态 —— 用户看到的就是一个假故障。
 * 所以这里**只调 ScanDialog.show**，把 start 交给它；扫描逻辑本身一行都没重写。
 *
 * v1.0.0：**面板不再先关掉**。扫描弹窗只是叠在面板上面的一层，关掉它就回到面板
 * （关闭回调顺手把「最近扫描」一行刷新成本轮结论）。
 */
package io.github.winmerdx.ridecode;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public final class SettingsPanel {

    /** 滚动区最高占屏高比例（剩下的留给标题与按钮，避免小屏把「关闭」挤出去）。 */
    private static final float SCROLL_RATIO = 0.62f;

    /** 当前开着的面板（同一时刻只允许一个）。 */
    private static volatile Ui sCurrent;

    private SettingsPanel() {
    }

    /* ============================================================ 对外 API */

    /**
     * 打开「模块设置」面板。
     *
     * @return true = 开了；false = 参数不合法 / 宿主已 finishing / 已有一个开着 / 构建 UI 抛异常
     */
    public static boolean show(final Activity activity) {
        if (activity == null) {
            return false;
        }
        try {
            if (activity.isFinishing() || activity.isDestroyed()) {
                Log.i("panel: 宿主已在 finishing/destroyed，不弹面板");
                return false;
            }
        } catch (Throwable ignored) {
            // 读不到存活状态就按还活着处理（后面每一步仍然各自 try/catch）
        }
        if (sCurrent != null) {
            Log.i("panel: 面板已经开着，忽略重复调用");
            return false;
        }
        final Ui ui;
        try {
            ui = new Ui(activity);
        } catch (Throwable t) {
            Log.e("panel: 构建面板界面失败（已忽略，不影响 App）", t);
            return false;
        }
        try {
            ui.show();
        } catch (Throwable t) {
            Log.e("panel: show 失败（已忽略，不影响 App）", t);
            return false;
        }
        sCurrent = ui;
        Log.i("panel: 已打开模块设置面板（宿主=" + activity.getClass().getName() + "）");
        return true;
    }

    /* ============================================================ 面板本体 */

    static final class Ui {

        private final Activity mActivity;
        private final ScanDialog.Palette mPal;
        private final Dialog mDialog;

        /** 「最近扫描」那一行的值视图（扫描弹窗关掉后原地刷新，见 refreshRecent）。 */
        private TextView mRecentValue;

        Ui(Activity activity) {
            mActivity = activity;
            mPal = ScanDialog.Palette.of(activity);

            LinearLayout root = new LinearLayout(activity);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackground(ScanDialog.rounded(mPal.card, 16f, activity));

            // v1.7.1：**没有顶部色条**（与 ScanDialog 一起去掉）—— 卡片顶部直接是标题。

            LinearLayout body = new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);
            int pad = ScanDialog.dp(activity, 20);
            body.setPadding(pad, ScanDialog.dp(activity, 16), pad, ScanDialog.dp(activity, 16));
            root.addView(body, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // ---- 标题（v1.0.0：副标题「模块 x.y.z · LSPosed API 102」已删 —— 与下面的
            //      「框架版本 / API 版本 / 模块版本」三行完全重复，纯噪音）
            body.addView(text(activity, "模块设置", 18f, mPal.text, true));

            // ---- 可滚动内容（信息 / 操作 / 开关 / 日志提示）
            LinearLayout content = new LinearLayout(activity);
            content.setOrientation(LinearLayout.VERTICAL);

            int screenH = activity.getResources().getDisplayMetrics().heightPixels;
            ScanDialog.MaxScroll scroll =
                    new ScanDialog.MaxScroll(activity, (int) (screenH * SCROLL_RATIO));
            scroll.setVerticalScrollBarEnabled(true);
            scroll.setPadding(0, ScanDialog.dp(activity, 12), 0, 0);
            scroll.addView(content, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            body.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            buildInfoSection(content);
            buildActionSection(content);
            buildSwitchSection(content);

            // ---- 底部日志提示（不放进滚动区：它是「出问题该看哪」的固定指引）
            TextView logTip = text(activity, "日志：adb logcat -s HZPT", 13f, mPal.sub, false);
            logTip.setPadding(0, ScanDialog.dp(activity, 12), 0, 0);
            body.addView(logTip);

            // ---- 关闭
            LinearLayout buttons = new LinearLayout(activity);
            buttons.setOrientation(LinearLayout.HORIZONTAL);
            buttons.setGravity(Gravity.END);
            buttons.setPadding(0, ScanDialog.dp(activity, 14), 0, 0);
            body.addView(buttons, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView close = pill(activity, "关闭", mPal.btnGhost, mPal.btnGhostText);
            buttons.addView(close, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            close.setOnClickListener(new CloseClick(this));

            mDialog = new Dialog(activity);
            mDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            mDialog.setContentView(root);
            mDialog.setCanceledOnTouchOutside(true);
            mDialog.setOnDismissListener(new DismissListener(this));
        }

        /* ------------------------------------------------ 三个分区 */

        /**
         * 1) 环境信息（v1.0.0 精简后只剩五行，顺序即排障顺序）。
         *
         * 删掉的：「状态」分区标题（下面五行自解释，标题纯占地方）、「后端」行（modern/legacy
         * 对用户没有意义，出问题看日志）、「扫描详情」行（和「目标版本 / API 版本」逐字重复）、
         * 行内的 `(versionCode)` 括号（用户看不懂，作者要的话「复制诊断信息」里全都有）。
         * 「模块」→「模块版本」：与「框架版本 / API 版本 / 目标版本」对齐。
         */
        private void buildInfoSection(LinearLayout parent) {
            // 没有分区标题了，给第一行补一点上间距，免得贴着面板标题
            parent.setPadding(0, ScanDialog.dp(mActivity, 4), 0, 0);
            parent.addView(kvRow(mActivity, "框架版本", frameworkText()));
            parent.addView(kvRow(mActivity, "API 版本", String.valueOf(HookApi.apiVersion())));
            parent.addView(kvRow(mActivity, "目标版本",
                    Targets.TARGET_PACKAGE + " " + appVersionText()));
            parent.addView(kvRow(mActivity, "模块版本", BuildInfo.VERSION_NAME));
            LinearLayout recent = kvRow(mActivity, "最近扫描", recentText());
            // 留着这一行的值视图：从面板点「重新扫描」、关掉扫描弹窗后要原地刷新它
            mRecentValue = (TextView) recent.getChildAt(1);
            parent.addView(recent);
        }

        /** 2) 操作：重新扫描 / 复制诊断信息。 */
        private void buildActionSection(LinearLayout parent) {
            parent.addView(sectionLabel(mActivity, "操作"));

            LinearLayout row = new LinearLayout(mActivity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, ScanDialog.dp(mActivity, 2), 0, 0);
            parent.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView rescan = pill(mActivity, "重新扫描", mPal.btnPrimary, mPal.btnPrimaryText);
            LinearLayout.LayoutParams lpRescan = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lpRescan.rightMargin = ScanDialog.dp(mActivity, 10);
            row.addView(rescan, lpRescan);
            rescan.setOnClickListener(new RescanClick(this));

            TextView copy = pill(mActivity, "复制诊断信息", mPal.btnGhost, mPal.btnGhostText);
            row.addView(copy, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            copy.setOnClickListener(new CopyClick(this));

            TextView hint = text(mActivity,
                    "「重新扫描」会打开扫描弹窗重跑一遍全部检查项，关掉弹窗就回到这里",
                    12f, mPal.sub, false);
            hint.setPadding(0, ScanDialog.dp(mActivity, 8), 0, 0);
            parent.addView(hint);
        }

        /**
         * 3) 三个开关（改动即生效）+ 每个开关下的一行 13sp 灰字解释。
         *
         * **「阻断后台超时重启」不在这里**（v1.0.0 定稿）：它是模块的核心能力，装上就生效。
         * 内部版给过它一个开关，操作方的意见是「这说模块的核心能力呀」—— 删掉。
         * 留在面板上的只有「弹不弹/说不说」这类体验项，不涉及修不修。
         */
        private void buildSwitchSection(LinearLayout parent) {
            parent.addView(sectionLabel(mActivity, "开关"));

            parent.addView(switchRow(mActivity,
                    ModulePrefs.KEY_SCAN_POPUP, "启动时扫描弹窗",
                    "冷启动后自动弹出「方法扫描」，列出本轮没挂上的钩子与可能原因",
                    true));
            parent.addView(switchRow(mActivity,
                    ModulePrefs.KEY_INJECT_TOAST, "注入提醒 Toast",
                    "注入成功/失败时弹一条 Toast，不看日志也知道模块是否生效",
                    true));
            parent.addView(switchRow(mActivity,
                    ModulePrefs.KEY_BG_RESTART_TOAST, "阻断重启提示 Toast",
                    "阻断后台超时重启时弹一条提示；关掉只是不弹，阻断照做",
                    true));
        }

        /* ------------------------------------------------ 三个分区的零件 */

        /** 分区标题：13sp 灰 + 上间距。 */
        private TextView sectionLabel(Context ctx, String title) {
            TextView t = text(ctx, title, 13f, mPal.sub, false);
            t.setPadding(0, ScanDialog.dp(ctx, 16), 0, ScanDialog.dp(ctx, 4));
            return t;
        }

        /** 左灰字标签 + 右值（单行，省略）。 */
        private LinearLayout kvRow(Context ctx, String key, String value) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, ScanDialog.dp(ctx, 3), 0, ScanDialog.dp(ctx, 3));

            TextView k = text(ctx, key, 13f, mPal.sub, false);
            k.setSingleLine(true);
            row.addView(k, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView v = text(ctx, value == null ? "—" : value, 13f, mPal.text, false);
            v.setGravity(Gravity.END);
            v.setSingleLine(true);
            v.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = ScanDialog.dp(ctx, 12);
            row.addView(v, lp);
            return row;
        }

        /** 一个开关块：标题 + Switch（第一行），说明（第二行，13sp 灰）。 */
        private LinearLayout switchRow(Context ctx, String key, String title, String desc,
                                       boolean def) {
            LinearLayout block = new LinearLayout(ctx);
            block.setOrientation(LinearLayout.VERTICAL);
            block.setPadding(0, ScanDialog.dp(ctx, 10), 0, ScanDialog.dp(ctx, 2));

            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            block.addView(head, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView t = text(ctx, title, 15f, mPal.text, false);
            head.addView(t, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Switch sw = new Switch(ctx);
            // 先设值再挂监听：避免 setChecked 把默认值当成一次用户操作写回 prefs
            sw.setChecked(ModulePrefs.get(key, def));
            sw.setOnCheckedChangeListener(new ToggleSwitch(this, key));
            head.addView(sw, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView d = text(ctx, desc, 13f, mPal.sub, false);
            d.setPadding(0, ScanDialog.dp(ctx, 2), ScanDialog.dp(ctx, 56), 0);
            block.addView(d);
            return block;
        }

        /* ------------------------------------------------ 动作 */

        /**
         * 「重新扫描」：**面板不关**，把扫描弹窗叠在它上面；关掉弹窗就回到面板。
         *
         * v1.0.0 之前是「先 dismiss 面板 → 再弹扫描窗」，用户关掉扫描窗直接掉回宿主设置页，
         * 想再看一眼开关或诊断就得重新点进来 —— 用户的反馈是「关掉就没了，得回到模块设置」。
         * 现在面板留着（`sCurrent` 不清），扫描弹窗只是上面一层 Dialog：
         * 关闭它 → 露出面板 → 顺便把「最近扫描」一行刷新成这一轮的结论（{@link RefreshRecent}）。
         *
         * **不自己调 `ScanRunner.start`**：ScanDialog.show 内部就是它 + 扫描状态机；
         * 抢在它前面 start 会让它走到「扫描未启动」的诚实终态（见类头注释）。
         */
        void onRescan() {
            try {
                Log.i("panel: 用户点「重新扫描」→ 叠一层 ScanDialog（面板保持打开）");
                Activity a = mActivity;
                if (a == null || a.isFinishing()) {
                    return;
                }
                if (ScanDialog.isShowing()) {
                    // 启动时自动弹的那个还开着：不叠第二个，也别骗用户说「没能打开」
                    toast("扫描弹窗已经开着，关掉它就回到这里");
                    return;
                }
                boolean ok = ScanDialog.show(a, new RefreshRecent(this));
                if (!ok) {
                    toast("扫描弹窗没能打开（可能上一轮还没结束）");
                }
            } catch (Throwable t) {
                Log.w("panel: 重新扫描失败（已忽略）: " + Log.brief(t));
            }
        }

        /**
         * 扫描弹窗关掉之后刷新「最近扫描」一行。
         *
         * 只在面板还开着的时候有意义（用户就是从这个面板点进去的）；面板已经关掉时
         * 这个 TextView 仍然存在但没人看，刷新一次也无害。
         */
        void refreshRecent() {
            try {
                TextView v = mRecentValue;
                if (v == null) {
                    return;
                }
                String text = recentText();
                v.setText(text);
                Log.i("panel: 「最近扫描」已刷新 -> " + text);
            } catch (Throwable t) {
                Log.w("panel: 刷新「最近扫描」失败（已忽略）: " + Log.brief(t));
            }
        }

        /** 「复制诊断信息」：状态 + 最近扫描明细拼成纯文本写剪贴板。 */
        void onCopy() {
            try {
                String text = diagnostics();
                ClipboardManager cm = (ClipboardManager)
                        mActivity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null) {
                    toast("剪贴板不可用，已把诊断信息写进日志");
                    Log.i("panel: 诊断信息（剪贴板不可用）\n" + text);
                    return;
                }
                cm.setPrimaryClip(ClipData.newPlainText("HZPT 诊断", text));
                toast("已复制");
                Log.i("panel: 诊断信息已复制到剪贴板（" + text.length() + " 字符）");
            } catch (Throwable t) {
                Log.w("panel: 复制诊断信息失败（已忽略）: " + Log.brief(t));
                toast("复制失败，详情见日志");
            }
        }

        /** 开关改动：立刻写 ModulePrefs（≤500ms 缓存会被 set 立刻刷新，热路径下一次读盘都不做）。 */
        void onToggled(String key, boolean value) {
            try {
                ModulePrefs.set(key, value);
                Log.i("panel: 开关 " + key + " = " + value + "（已落盘，进程内立刻生效）");
            } catch (Throwable t) {
                Log.w("panel: 写开关 " + key + " 失败（已忽略）: " + Log.brief(t));
            }
        }

        /** 关闭面板。 */
        void dismiss() {
            try {
                mDialog.dismiss();
            } catch (Throwable t) {
                Log.w("panel: dismiss 失败（已忽略）: " + Log.brief(t));
            }
        }

        void onDialogDismissed() {
            if (sCurrent == Ui.this) {
                sCurrent = null;
            }
            Log.i("panel: 面板已关闭");
        }

        /* ------------------------------------------------ 文本组装 */

        /** 状态 + 最近扫描明细 + 三个开关 + 日志指引（贴给作者就能定位问题）。 */
        String diagnostics() {
            StringBuilder sb = new StringBuilder(2048);
            sb.append("HZPT 模块诊断\n");
            sb.append("模块：").append(BuildInfo.VERSION_NAME)
                    .append(" (").append(BuildInfo.VERSION_CODE).append(")\n");
            sb.append("后端：").append(backendText()).append('\n');
            sb.append("API：").append(HookApi.apiVersion()).append('\n');
            sb.append("框架：").append(frameworkText()).append('\n');
            // 面板上不显示 versionCode（用户看不懂括号），但作者排查要它 —— 这里给全的
            sb.append("目标：").append(Targets.TARGET_PACKAGE).append(' ')
                    .append(appVersionFullText()).append('\n');
            sb.append("最近扫描：").append(ScanHistory.timeFullText())
                    .append(" · ").append(ScanHistory.statusText()).append('\n');
            sb.append("扫描详情：").append(ScanHistory.metaOrDash()).append('\n');
            sb.append("开关：").append(ModulePrefs.describe()).append('\n');

            try {
                ScanReport report = ScanReport.get();
                if (report != null) {
                    sb.append("\n—— 本轮扫描明细 ——\n").append(report.toText());
                } else if (ScanHistory.hasRecord()) {
                    sb.append("\n（本进程内没有扫描报告，以上是上次落盘的摘要）\n");
                } else {
                    sb.append("\n（还没有扫描过）\n");
                }
            } catch (Throwable t) {
                sb.append("\n（扫描明细读取失败：").append(Log.brief(t)).append("）\n");
            }
            sb.append("\n日志：adb logcat -s HZPT\n");
            return sb.toString();
        }

        /** legacy / modern；后端没连上时如实说 none。 */
        private String backendText() {
            String b = HookApi.backendName();
            return b == null || b.length() == 0 ? "none" : b;
        }

        /** `LSPosed 1.9.2 (7024)` 之类。 */
        private String frameworkText() {
            String name = HookApi.frameworkName();
            String version = HookApi.frameworkVersion();
            StringBuilder sb = new StringBuilder();
            sb.append(name == null || name.length() == 0 ? "未连接" : name);
            if (version != null && version.length() > 0) {
                sb.append(' ').append(version);
            }
            return sb.toString();
        }

        /** `12-09 16:44 · 6/6 通过`（面板「最近扫描」一行的完整值）。 */
        private String recentText() {
            return ScanHistory.timeText() + " · " + ScanHistory.statusText();
        }

        /**
         * 目标 App 版本号，**不带** versionCode（面板显示用）。
         *
         * v1.0.0：用户的原话是「目标和模块后面的不明所以的括号也不要」—— `3.5.14(111)` 里
         * 那个 111 是构建号，对用户零信息量。作者要的话在「复制诊断信息」里（见
         * {@link #appVersionFullText()}）。
         */
        private String appVersionText() {
            try {
                ScanReport r = ScanReport.get();
                if (r != null && r.appVersionName != null && !"?".equals(r.appVersionName)) {
                    return r.appVersionName;
                }
            } catch (Throwable ignored) {
                // 回落 PackageManager
            }
            try {
                android.content.pm.PackageInfo pi = mActivity.getPackageManager()
                        .getPackageInfo(Targets.TARGET_PACKAGE, 0);
                return pi.versionName == null ? "?" : pi.versionName;
            } catch (Throwable t) {
                return "?";
            }
        }

        /** `3.5.14(111)`：只给「复制诊断信息」用（作者排查要 versionCode）。 */
        private String appVersionFullText() {
            try {
                ScanReport r = ScanReport.get();
                if (r != null && r.appVersionName != null && !"?".equals(r.appVersionName)) {
                    return r.appVersionName + "(" + r.appVersionCode + ")";
                }
            } catch (Throwable ignored) {
                // 回落 PackageManager
            }
            try {
                android.content.pm.PackageInfo pi = mActivity.getPackageManager()
                        .getPackageInfo(Targets.TARGET_PACKAGE, 0);
                return (pi.versionName == null ? "?" : pi.versionName) + "(" + pi.versionCode + ")";
            } catch (Throwable t) {
                return "?";
            }
        }

        void toast(String msg) {
            try {
                Toast.makeText(mActivity, msg, Toast.LENGTH_SHORT).show();
            } catch (Throwable t) {
                Log.w("panel: Toast 失败（已忽略）: " + Log.brief(t));
            }
        }

        /* ------------------------------------------------ 显示 */

        void show() {
            mDialog.show();
            Window w = mDialog.getWindow();
            if (w != null) {
                // 背景透明：圆角由我们自己画的卡片提供（不引用宿主任何 drawable）
                w.setBackgroundDrawable(new ColorDrawable(0));
                int screenW = mActivity.getResources().getDisplayMetrics().widthPixels;
                int width = (int) Math.min(screenW * 0.90f, ScanDialog.dp(mActivity, 420));
                if (width < ScanDialog.dp(mActivity, 260)) {
                    width = (int) (screenW * 0.90f);
                }
                w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
        }

        /* ------------------------------------------------ 视图工具 */

        private TextView text(Context c, String s, float sp, int color, boolean bold) {
            TextView t = new TextView(c);
            t.setText(s == null ? "" : s);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            t.setTextColor(color);
            t.setLineSpacing(ScanDialog.dp(c, 2), 1f);
            if (bold) {
                t.setTypeface(t.getTypeface(), Typeface.BOLD);
            }
            return t;
        }

        /** 圆角按钮（与 ScanDialog 的 pill 一致：水平 16dp、垂直 10dp、圆角 12dp）。 */
        private TextView pill(Context c, String s, int bg, int fg) {
            TextView t = text(c, s, 14f, fg, false);
            t.setGravity(Gravity.CENTER);
            int px = ScanDialog.dp(c, 16);
            int py = ScanDialog.dp(c, 10);
            t.setPadding(px, py, px, py);
            t.setBackground(ScanDialog.rounded(bg, 12f, c));
            return t;
        }
    }

    /* ============================================================ 交互（薄壳 listener） */

    /*
     * 全部是**静态**嵌套类（且不是匿名类）：build-tools 34 的 d8 解析
     * 「非静态内部类 / 构造器里的匿名类」时会内部 NPE（详见 ScanDialog 头注释与最小复现）。
     */

    static final class RescanClick implements View.OnClickListener {

        private final Ui mUi;

        RescanClick(Ui ui) {
            mUi = ui;
        }

        @Override
        public void onClick(View v) {
            mUi.onRescan();
        }
    }

    /**
     * 扫描弹窗关掉之后的回调（v1.0.0）：把面板上「最近扫描」一行刷新成刚跑完的结论。
     *
     * 具名静态类 —— 不能写成匿名 Runnable（d8 的 non-static 嵌套类解析缺陷，见上面的说明）。
     */
    static final class RefreshRecent implements Runnable {

        private final Ui mUi;

        RefreshRecent(Ui ui) {
            mUi = ui;
        }

        @Override
        public void run() {
            mUi.refreshRecent();
        }
    }

    static final class CopyClick implements View.OnClickListener {

        private final Ui mUi;

        CopyClick(Ui ui) {
            mUi = ui;
        }

        @Override
        public void onClick(View v) {
            mUi.onCopy();
        }
    }

    static final class CloseClick implements View.OnClickListener {

        private final Ui mUi;

        CloseClick(Ui ui) {
            mUi = ui;
        }

        @Override
        public void onClick(View v) {
            mUi.dismiss();
        }
    }

    /** 一个开关的监听：只认自己的 key，逻辑落在 Ui 里。 */
    static final class ToggleSwitch implements CompoundButton.OnCheckedChangeListener {

        private final Ui mUi;
        private final String mKey;

        ToggleSwitch(Ui ui, String key) {
            mUi = ui;
            mKey = key;
        }

        @Override
        public void onCheckedChanged(CompoundButton button, boolean isChecked) {
            mUi.onToggled(mKey, isChecked);
        }
    }

    static final class DismissListener implements android.content.DialogInterface.OnDismissListener {

        private final Ui mUi;

        DismissListener(Ui ui) {
            mUi = ui;
        }

        @Override
        public void onDismiss(android.content.DialogInterface d) {
            mUi.onDialogDismissed();
        }
    }
}
