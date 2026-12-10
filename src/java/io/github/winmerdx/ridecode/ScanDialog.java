/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 「方法扫描」弹窗（v1.5.0 重做）。纯代码构建的自适应卡片，扫描是**一条一条在过**。
 * input   : Activity（宿主）+ ScanReport（Bootstrap 建好的那份）+ ModulePrefs（弹窗开关）
 * output  : 一个非阻塞 Dialog（扫描中 → 扫描完成两个状态）+ 每项一行 `SCAN:` 日志
 *
 * 为什么推倒重来
 * -------------
 * v1.4.0 的 AlertDialog 是**一大坨纯文本**（当时 11 项 × 3 行 + 环境行；v1.8.1 起 6 项），用户的原话是
 * 「信息太多、刷屏」。他要的其实是三件事：
 *   1) 扫描中：只看到「在扫描、一条一条在过」，不要刷屏；
 *   2) 扫描结束：**通过的不用看**，只列没过的 + 可能原因；
 *   3) 全部通过：一句「全部方法扫描通过」就够。
 * 所以这里分成两个状态机（见 docs/09-scan-ui.md 的状态图），并且：
 *   * 扫描中只显示：`正在检查 3 / 7` + 当前项名字 + 一条进度条；
 *   * 完成时通过的项**一个都不列**；可选未命中折叠成一行可展开；
 *   * 失败项给「原因 + 建议」，能直接反馈给作者。
 *
 * 三条硬约束（沿用 v1.3.0 真机教训，一个字都没放松）
 * ------------------------------------------------
 *   1) **不引用宿主任何资源 id**：没有 layout/string/drawable 引用，全部字符串是这个类的字面量，
 *      圆角/颜色/字号全部是 dp/sp + 自绘。宿主换主题、换资源名都不会让这里崩或变形。
 *   2) **非阻塞**：show() 之后立即 return，扫描在 daemon 线程里跑，回调派发回主线程。
 *   3) **只在活着的宿主上弹**：挂 Activity.onResume，onResume 之后再等 1.2s 确认宿主还活着；
 *      宿主提前销毁（存活 <1s）→ 不写戳，把名额让给下一个 Activity（进程内最多 3 次）。
 *      全程 try/catch —— 弹窗失败绝不允许影响目标 App（铁律：失败即放行）。
 *
 * 对外 API（下一个任务的设置页直接复用）
 * --------------------------------------
 *   ScanDialog.show(activity)   打开弹窗并跑一轮可观察扫描（不受 scanPopupEnabled 影响 ——
 *                               用户主动点开的就应该弹；那面开关只门控「启动时自动弹」）。
 *   ScanDialog.show(activity, onDismissed)
 *                               同上，另外在弹窗关闭后回调一次（v1.0.0：设置面板用它刷新
 *                               「最近扫描」一行 —— 从面板点「重新扫描」关掉弹窗后回到面板，
 *                               面板上必须已经是这一轮的结论）。
 */
package io.github.winmerdx.ridecode;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class ScanDialog {

    /* ============================================================ 触发门控（v1.3.0 语义） */

    /** 已经**成功显示**过一次（只有真 show 成功才置位）。 */
    private static final AtomicBoolean sShown = new AtomicBoolean(false);

    /** 是否有一次「等 1.2s 后再弹」已经排进主线程队列。 */
    private static final AtomicBoolean sScheduled = new AtomicBoolean(false);

    /** 弹不出来时的兜底摘要 Toast（本进程只弹一条）。 */
    private static final AtomicBoolean sFallbackToastShown = new AtomicBoolean(false);

    /** 本轮进程已经尝试过几次。 */
    private static final AtomicInteger sAttempts = new AtomicInteger(0);

    /** onResume 之后先等这么久再弹：给宿主 1.2s 存活窗口。 */
    private static final long ALIVE_DELAY_MS = 1200;

    /** 进程内最多重试次数。 */
    private static final int MAX_ATTEMPTS = 3;

    private static volatile String sProcessName = "?";

    /** 当前开着的那个弹窗（防止同时开两个）。 */
    private static volatile Ui sCurrent;

    private ScanDialog() {
    }

    /* ============================================================ 安装：Activity.onResume */

    /**
     * 挂 `android.app.Activity#onResume()`。
     *
     * 为什么不用 onCreate：要「宿主 onResume 之后并且存活 ≥1.2s 才弹」，onResume 才是
     * 「这个页面真的让用户看到了」的信号。框架级挂钩与业务混淆无关，页面改名也不会失效。
     */
    public static void install(ClassLoader cl, String processName) {
        sProcessName = processName == null ? "?" : processName;
        try {
            Class<?> activity = Class.forName("android.app.Activity", false, cl);
            java.lang.reflect.Method onResume = activity.getDeclaredMethod("onResume");
            HookApi.hookMethod(onResume, new ResumedHook(cl));
            Log.i("dialog: 已挂钩 Activity.onResume（弹窗入口就绪 · 存活校验 "
                    + ALIVE_DELAY_MS + "ms）");
        } catch (Throwable t) {
            Log.e("dialog: 挂 Activity.onResume 失败，本轮不会自动弹窗"
                    + "（摘要 Toast 走兜底，完整结果仍打 SCAN: 日志）", t);
        }
    }

    static final class ResumedHook extends HookApi.Callback {

        private final ClassLoader mCl;

        ResumedHook(ClassLoader cl) {
            mCl = cl;
        }

        @Override
        public Object after(Object thisObject, Object[] args, Object result) {
            try {
                if (!(thisObject instanceof Activity)) {
                    return HookApi.KEEP;
                }
                Activity activity = (Activity) thisObject;
                // 只要目标 App 自己的 Activity（排除系统对话框、输入法等外部 Activity）
                if (mCl != null && activity.getClass().getClassLoader() != mCl) {
                    return HookApi.KEEP;
                }
                String name = activity.getClass().getName();
                if (name.toLowerCase(java.util.Locale.US).indexOf("splash") >= 0) {
                    Log.i("dialog: 跳过启动页 " + name);
                    return HookApi.KEEP;
                }
                Log.i("dialog: 候选宿主 Activity = " + name);
                maybeSchedule(activity, name);
            } catch (Throwable t) {
                Log.w("dialog: Activity.onResume 钩子异常（已忽略）: " + Log.brief(t));
            }
            return HookApi.KEEP;
        }
    }

    private static void maybeSchedule(Activity activity, String name) {
        try {
            if (sShown.get()) {
                return;
            }
            if (!due(activity)) {
                return;
            }
            if (sAttempts.get() >= MAX_ATTEMPTS) {
                Log.w("dialog: 已试满 " + MAX_ATTEMPTS + " 次仍未显示成功，本次启动不再尝试"
                        + "（完整结果见 SCAN: 日志行）");
                showFallbackToast(activity);
                return;
            }
            if (!sScheduled.compareAndSet(false, true)) {
                return;                           // 已经有一次在排队
            }
            int attempt = sAttempts.incrementAndGet();
            long resumeAt = System.currentTimeMillis();
            Log.i("dialog: 已安排 " + ALIVE_DELAY_MS + "ms 后校验宿主存活并弹窗（attempt "
                    + attempt + "/" + MAX_ATTEMPTS + "，宿主=" + name + "）");
            new Handler(Looper.getMainLooper())
                    .postDelayed(new ShowTask(activity, resumeAt, attempt), ALIVE_DELAY_MS);
        } catch (Throwable t) {
            sScheduled.set(false);
            Log.e("dialog: 安排显示失败（已忽略）", t);
        }
    }

    /**
     * 门控（**只读**，不做任何落盘）：自动弹窗要不要弹。
     *
     * 语义：模块版本变化 / 目标 App versionCode 变化 / 首次安装 / 上一轮扫描全部未命中
     * （或从未成功扫描过）→ 该弹。**外加 v1.5.0 的用户开关 `scanPopupEnabled`。**
     * 写 lastShownStamp 由真正 show 成功后的 {@link Ui#markShown} 负责。
     */
    private static boolean due(Activity activity) {
        State state = State.get(activity);
        boolean firstInstall = state.isFirstInstall();
        boolean enabled = ModulePrefs.scanPopup();
        boolean force = state.forceShowNextLaunch();
        boolean lastScanEmpty = state.lastScanEmpty();

        int appCode = readVersionCode(activity);
        String stamp = stampOf(appCode);
        boolean stampChanged = !stamp.equals(state.lastShownStamp());

        Log.i("dialog: 门控 first=" + firstInstall
                + " stampChanged=" + stampChanged
                + " force=" + force
                + " lastScanEmpty=" + lastScanEmpty
                + " enabled=" + enabled
                + " stamp=" + stamp);

        if (!enabled) {
            return false;
        }
        return firstInstall || stampChanged || force || lastScanEmpty;
    }

    private static String stampOf(int appCode) {
        return BuildInfo.VERSION_NAME + "/" + BuildInfo.VERSION_CODE + "/" + appCode;
    }

    private static int readVersionCode(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(Targets.TARGET_PACKAGE, 0).versionCode;
        } catch (Throwable t) {
            Log.w("dialog: 读目标 versionCode 失败: " + Log.brief(t));
            return -1;
        }
    }

    /* ============================================================ 存活校验后真正显示 */

    static final class ShowTask implements Runnable {

        private final Activity mActivity;

        /** onResume 的时刻：用来算宿主存活了多久。 */
        private final long mResumeAt;

        private final int mAttempt;

        ShowTask(Activity activity, long resumeAt, int attempt) {
            mActivity = activity;
            mResumeAt = resumeAt;
            mAttempt = attempt;
        }

        @Override
        public void run() {
            boolean success = false;
            try {
                if (sShown.get()) {
                    return;
                }
                long alive = System.currentTimeMillis() - mResumeAt;
                String aliveText = "存活 " + alive + "ms";

                if (mActivity.isFinishing() || mActivity.isDestroyed()) {
                    // 宿主提前销毁 → 不写戳，把名额让给下一个 Activity
                    Log.w("dialog: 宿主提前销毁（" + aliveText + "），下次启动重试（不写 lastShownStamp）"
                            + " —— attempt " + mAttempt + "/" + MAX_ATTEMPTS);
                    return;
                }

                success = show(mActivity);
                if (success) {
                    Log.i("dialog: 已显示扫描弹窗（" + aliveText + "，attempt "
                            + mAttempt + "/" + MAX_ATTEMPTS + "）");
                } else {
                    Log.w("dialog: 显示返回 false（" + aliveText + "，attempt "
                            + mAttempt + "/" + MAX_ATTEMPTS + "）");
                }
            } catch (Throwable t) {
                // 弹窗失败绝不影响 App
                Log.e("dialog: 显示失败（已忽略，未写戳）", t);
            } finally {
                if (success) {
                    sShown.set(true);
                }
                sScheduled.set(false);            // 释放名额：没显示成功就让下一个 Activity 再试
            }
        }
    }

    /* ============================================================ 对外 API */

    /**
     * 打开弹窗并**立即返回**（扫描在后台线程跑，回调派发回主线程）。
     *
     * 刻意**不看** `scanPopupEnabled`：这是「用户主动要看」的入口（设置页 / 重新扫描）。
     * 那个开关门控的是「启动时自动弹」（{@link #maybeSchedule}）。
     *
     * @return true = 已经开了；false = 已有一个开着 / 参数不合法 / 构建 UI 抛异常
     */
    public static boolean show(final Activity activity) {
        return show(activity, null);
    }

    /**
     * 同上，另外在**弹窗关闭之后**回调一次 `onDismissed`（可能为 null）。
     *
     * 只给「从设置面板点进来的那次」用：面板不关，弹窗压在它上面，关掉弹窗就回到面板；
     * 面板靠这个回调把「最近扫描」一行刷新成刚跑完的结论。
     */
    public static boolean show(final Activity activity, final Runnable onDismissed) {
        if (activity == null) {
            return false;
        }
        if (sCurrent != null) {
            Log.i("dialog: 已经有一个弹窗开着，忽略重复调用");
            return false;
        }
        final Ui ui;
        try {
            ui = new Ui(activity, onDismissed);
        } catch (Throwable t) {
            Log.e("dialog: 构建界面失败（已忽略，不影响 App）", t);
            return false;
        }
        try {
            ui.show();
        } catch (Throwable t) {
            Log.e("dialog: show 失败（已忽略，不影响 App）", t);
            return false;
        }
        sCurrent = ui;
        ui.startScan();
        return true;
    }

    /** 当前是否已经有一个扫描弹窗开着（设置面板据此给出不误导的提示）。 */
    public static boolean isShowing() {
        return sCurrent != null;
    }

    /** 弹不出来时的兜底：一条两行 Toast（用户不用 adb 也知道这一轮结论）。 */
    private static void showFallbackToast(final Activity activity) {
        if (!ModulePrefs.scanPopup()) {
            return;
        }
        if (!sFallbackToastShown.compareAndSet(false, true)) {
            return;
        }
        try {
            final ScanReport r = ScanReport.get();
            String text = r == null
                    ? "HZPT 扫描 · 报告缺失\n请在 LSPosed/npatch 里启用本模块后重启 App"
                    : "HZPT 扫描 · " + (r.allPassed() ? "全部通过 ✅"
                    : (r.failures().size() + " 项未通过 ❌"))
                    + "\n详情 logcat -s HZPT（弹窗没能显示，结果已写 SCAN: 日志）";
            activity.runOnUiThread(new FallbackToastTask(activity, text));
            Log.i("dialog: 兜底 Toast 已排队 -> " + text.replace('\n', '|'));
        } catch (Throwable t) {
            sFallbackToastShown.set(false);
            Log.w("dialog: 兜底 Toast 安排失败（已忽略）: " + Log.brief(t));
        }
    }

    /** 兜底 Toast 的 Runnable（具名类：见 ScanRunner 头注释里的 d8 说明）。 */
    private static final class FallbackToastTask implements Runnable {

        private final Activity mActivity;
        private final String mText;

        FallbackToastTask(Activity activity, String text) {
            mActivity = activity;
            mText = text;
        }

        @Override
        public void run() {
            try {
                Context app = mActivity.getApplicationContext();
                Toast.makeText(app == null ? mActivity : app, mText, Toast.LENGTH_LONG).show();
            } catch (Throwable t) {
                sFallbackToastShown.set(false);
                Log.w("dialog: 兜底 Toast 失败（名额已还回）: " + Log.brief(t));
            }
        }
    }

    /* ============================================================ 弹窗本体 */

    /**
     * 一个有状态的弹窗实例：视图、两个状态（扫描中 / 完成）、重扫。
     *
     * 它是 {@link ScanRunner.Listener} —— 扫描流的所有事件都回到这里（已在主线程）。
     */
    static final class Ui implements ScanRunner.Listener {

        private static final int STATE_SCANNING = 0;
        private static final int STATE_DONE = 1;

        /** 抢不到扫描线程时的重试上限（每 500ms 一次，≈3s）。 */
        private static final int MAX_START_RETRY = 6;

        private final Activity mActivity;
        private final Palette mPal;
        private final Dialog mDialog;
        private final Handler mHandler = new Handler(Looper.getMainLooper());

        private final LinearLayout mScanGroup;
        private final LinearLayout mDoneGroup;
        private final TextView mProgressHead;
        private final TextView mProgressItem;
        private final Bar mBar;
        private final TextView mResultTitle;
        private final TextView mResultSub;
        private final TextView mMeta;
        private final MaxScroll mFailScroll;
        private final LinearLayout mFailList;
        private final TextView mOptionalRow;
        private final LinearLayout mOptionalBox;
        private final TextView mRescan;

        private int mState = STATE_SCANNING;
        private int mTotal;
        private int mStartRetry;

        /** 已经关掉了：任何迟到的重试 / 回调都不许再把界面拉起来。 */
        private boolean mClosed;

        private boolean mOptionalExpanded;

        /** 关掉之后要回调谁（v1.0.0：设置面板用它刷新「最近扫描」一行）；null = 没人等。 */
        private final Runnable mOnDismissed;

        Ui(Activity activity, Runnable onDismissed) {
            mActivity = activity;
            mOnDismissed = onDismissed;
            mPal = Palette.of(activity);

            LinearLayout root = new LinearLayout(activity);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackground(rounded(mPal.card, 16f, activity));

            // v1.7.1：**没有顶部色条**（用户要求去掉）—— 卡片顶部直接是标题。
            // 状态语义不丢：结果标题的文字颜色仍然按 通过/异常 变色（见 setDone）。
            LinearLayout body = new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(activity, 20);
            body.setPadding(pad, dp(activity, 16), pad, dp(activity, 16));
            root.addView(body, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // ---- 标题 + 副标题
            TextView title = text(activity, "方法扫描", 18f, mPal.text, true);
            body.addView(title);
            TextView sub = text(activity, "模块 " + BuildInfo.VERSION_NAME + " · "
                    + HookApi.frameworkName() + " API " + HookApi.apiVersion(),
                    13f, mPal.sub, false);
            sub.setPadding(0, dp(activity, 4), 0, 0);
            body.addView(sub);

            // ---- 扫描中
            mScanGroup = new LinearLayout(activity);
            mScanGroup.setOrientation(LinearLayout.VERTICAL);
            mScanGroup.setPadding(0, dp(activity, 18), 0, 0);
            body.addView(mScanGroup, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            mProgressHead = text(activity, "正在检查 0 / 0", 20f, mPal.text, true);
            mScanGroup.addView(mProgressHead);

            mProgressItem = text(activity, "准备中…", 14f, mPal.sub, false);
            mProgressItem.setSingleLine(true);
            mProgressItem.setEllipsize(android.text.TextUtils.TruncateAt.END);
            mProgressItem.setPadding(0, dp(activity, 6), 0, dp(activity, 14));
            mScanGroup.addView(mProgressItem);

            mBar = new Bar(activity, mPal.track, mPal.blue, dp(activity, 6));
            mScanGroup.addView(mBar, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 6)));

            // ---- 扫描完成（默认隐藏）
            mDoneGroup = new LinearLayout(activity);
            mDoneGroup.setOrientation(LinearLayout.VERTICAL);
            mDoneGroup.setPadding(0, dp(activity, 18), 0, 0);
            mDoneGroup.setVisibility(View.GONE);
            body.addView(mDoneGroup, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            mResultTitle = text(activity, "", 20f, mPal.text, true);
            mDoneGroup.addView(mResultTitle);

            mResultSub = text(activity, "", 13f, mPal.sub, false);
            mResultSub.setPadding(0, dp(activity, 6), 0, 0);
            mDoneGroup.addView(mResultSub);

            mMeta = text(activity, "", 12f, mPal.sub, false);
            mMeta.setPadding(0, dp(activity, 2), 0, 0);
            mDoneGroup.addView(mMeta);

            // 失败项：可滚动，最高约屏高 40%
            int screenH = activity.getResources().getDisplayMetrics().heightPixels;
            mFailList = new LinearLayout(activity);
            mFailList.setOrientation(LinearLayout.VERTICAL);
            mFailScroll = new MaxScroll(activity, (int) (screenH * 0.40f));
            mFailScroll.setPadding(0, dp(activity, 12), 0, 0);
            mFailScroll.setVerticalScrollBarEnabled(true);
            mFailScroll.addView(mFailList, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            mFailScroll.setVisibility(View.GONE);
            mDoneGroup.addView(mFailScroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // 可选未命中：折叠一行，点开展开
            mOptionalRow = text(activity, "", 13f, mPal.sub, false);
            mOptionalRow.setPadding(0, dp(activity, 12), 0, 0);
            mOptionalRow.setVisibility(View.GONE);
            mDoneGroup.addView(mOptionalRow);

            mOptionalBox = new LinearLayout(activity);
            mOptionalBox.setOrientation(LinearLayout.VERTICAL);
            mOptionalBox.setPadding(dp(activity, 10), dp(activity, 6), 0, 0);
            mOptionalBox.setVisibility(View.GONE);
            mDoneGroup.addView(mOptionalBox);

            // ---- 底部按钮
            LinearLayout buttons = new LinearLayout(activity);
            buttons.setOrientation(LinearLayout.HORIZONTAL);
            buttons.setGravity(Gravity.END);
            buttons.setPadding(0, dp(activity, 18), 0, 0);
            body.addView(buttons, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            mRescan = pill(activity, "重新扫描", mPal.btnPrimary, mPal.btnPrimaryText);
            LinearLayout.LayoutParams lpRescan = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lpRescan.rightMargin = dp(activity, 10);
            buttons.addView(mRescan, lpRescan);
            mRescan.setOnClickListener(new RescanClick(this));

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

        /* ---- 交互（供下面几个 listener 调用；逻辑留在 Ui 里，listener 只是薄壳） */

        void onRescanClicked() {
            startScan();
        }

        void onCloseClicked() {
            dismiss();
        }

        void toggleOptional(int count) {
            mOptionalExpanded = !mOptionalExpanded;
            mOptionalBox.setVisibility(mOptionalExpanded ? View.VISIBLE : View.GONE);
            updateOptionalRow(count);
        }

        void onDialogDismissed() {
            mClosed = true;
            ScanRunner.cancel();
            if (sCurrent == Ui.this) {
                sCurrent = null;
            }
            // 关掉之后通知等着的那个界面（设置面板：刷新「最近扫描」）。
            // 回调本身绝不许把关闭流程带崩 —— 面板刷新失败不影响 App。
            Runnable cb = mOnDismissed;
            if (cb != null) {
                try {
                    cb.run();
                } catch (Throwable t) {
                    Log.w("dialog: 关闭回调失败（已忽略）: " + Log.brief(t));
                }
            }
        }

        /* ------------------------------------------------ 显示 / 关闭 */

        void show() {
            mDialog.show();
            Window w = mDialog.getWindow();
            if (w != null) {
                // 背景透明：圆角由我们自己画的卡片提供（不引用宿主任何 drawable）
                w.setBackgroundDrawable(new ColorDrawable(0));
                int screenW = mActivity.getResources().getDisplayMetrics().widthPixels;
                int width = (int) Math.min(screenW * 0.90f, dp(mActivity, 420));
                if (width < dp(mActivity, 260)) {
                    width = (int) (screenW * 0.90f);
                }
                w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            markShown();
        }

        /** 只有真的 show 出来了才写戳（v1.3.0 的教训：先落盘再 show 会「丢一次就永远丢」）。 */
        private void markShown() {
            try {
                State state = State.get(mActivity);
                state.installId();
                state.setLastShownStamp(stampOf(readVersionCode(mActivity)));
                if (state.forceShowNextLaunch()) {
                    state.setForceShowNextLaunch(false);
                }
            } catch (Throwable t) {
                Log.w("dialog: 落盘 lastShownStamp 失败（下次可能重复弹，无副作用）: " + Log.brief(t));
            }
        }

        void dismiss() {
            try {
                mDialog.dismiss();
            } catch (Throwable t) {
                Log.w("dialog: dismiss 失败（已忽略）: " + Log.brief(t));
            }
        }

        /* ------------------------------------------------ 扫描 */

        /** 回到「扫描中」态并起一轮扫描（首次显示与「重新扫描」共用）。 */
        void startScan() {
            mState = STATE_SCANNING;
            mOptionalExpanded = false;
            mStartRetry = 0;
            mScanGroup.setVisibility(View.VISIBLE);
            mDoneGroup.setVisibility(View.GONE);
            mProgressHead.setText("正在检查 0 / 0");
            mProgressItem.setText("准备中…");
            mBar.setFraction(0f);
            mRescan.setAlpha(0.45f);
            mRescan.setClickable(false);
            launchScan();
        }

        /**
         * 真正起扫描。
         *
         * 抢不到（上一轮的 daemon 线程还没退出 —— 例如用户关掉弹窗后马上又打开）时**不能干等**：
         * 每 500ms 重试一次，最多 6 次（≈3s）；还抢不到就如实说「扫描未启动」，
         * 而不是让界面永远停在「准备中…」。
         */
        private void launchScan() {
            if (mClosed) {
                Log.i("dialog: 弹窗已关闭，放弃这次重试");
                return;
            }
            ScanReport report = ScanReport.get();
            if (report == null) {
                // 理论上不会发生（Bootstrap 先跑）；真发生了就自己造一份，别让界面卡在「准备中」
                report = new ScanReport();
                report.moduleVersion = BuildInfo.VERSION_NAME;
                report.moduleVersionCode = BuildInfo.VERSION_CODE;
                report.buildStamp = BuildInfo.BUILD_STAMP;
                report.packageName = Targets.TARGET_PACKAGE;
                report.processName = sProcessName;
                report.mainProcess = Bootstrap.isMainProcess(sProcessName);
                report.backend = HookApi.backendName();
                report.apiVersion = HookApi.apiVersion();
                report.frameworkName = HookApi.frameworkName();
                report.frameworkVersion = HookApi.frameworkVersion();
                ScanReport.set(report);
                Log.w("dialog: ScanReport 缺失，已临时新建一份（Bootstrap 可能没跑完）");
            }
            Log.i("dialog: 开始扫描（main=" + report.mainProcess
                    + "，宿主=" + mActivity.getClass().getName() + "）");
            if (ScanRunner.start(Bootstrap.classLoader(), report, report.mainProcess, this)) {
                return;
            }
            if (++mStartRetry <= MAX_START_RETRY) {
                Log.w("dialog: 扫描没抢到（上一轮未结束），500ms 后重试 #" + mStartRetry
                        + "/" + MAX_START_RETRY);
                mHandler.postDelayed(new StartRetry(this), 500);
                return;
            }
            Log.e("dialog: 扫描起不来（已重试 " + MAX_START_RETRY + " 次），如实告知用户");
            showCannotStart();
        }

        /** 扫描起不来时的一个诚实终态（不冒充「全部通过」）。 */
        private void showCannotStart() {
            mState = STATE_DONE;
            mScanGroup.setVisibility(View.GONE);
            mDoneGroup.setVisibility(View.VISIBLE);
            mResultTitle.setTextColor(mPal.orange);
            mResultTitle.setText("扫描未启动");
            mResultSub.setText("上一轮扫描还没结束，请点「重新扫描」再试");
            mMeta.setText("");
            mFailScroll.setVisibility(View.GONE);
            mOptionalRow.setVisibility(View.GONE);
            mOptionalBox.setVisibility(View.GONE);
            mRescan.setAlpha(1f);
            mRescan.setClickable(true);
        }

        /* ------------------------------------------------ ScanRunner.Listener（主线程） */

        @Override
        public void onStart(int total) {
            mTotal = total;
            if (mState != STATE_SCANNING) {
                return;
            }
            mProgressHead.setText("正在检查 0 / " + total);
            mBar.setFraction(0f);
        }

        @Override
        public void onItemStart(Targets.Target t, int index, int total) {
            if (mState != STATE_SCANNING) {
                return;
            }
            if (total != mTotal) {
                mTotal = total;
            }
            mProgressHead.setText("正在检查 " + index + " / " + total);
            mProgressItem.setText(t == null ? "…" : t.shortSignature());
            mBar.setFraction(total <= 0 ? 0f : (index - 1) / (float) total);
        }

        @Override
        public void onItemDone(Targets.Target t, ScanReport.Entry e, int index, int total) {
            if (e != null) {
                // 完整明细仍然进日志（弹窗可能一闪就被关掉）—— 每项一行，格式与 v1.3.0 一致
                Log.i("SCAN: " + e.glyph() + "[" + e.layer + "] " + e.statusWord() + " "
                        + e.id + " · " + e.title + " · " + e.signature
                        + (e.isFailure() ? " ｜" + e.reasonText() : ""));
            }
            if (mState != STATE_SCANNING) {
                return;
            }
            mBar.setFraction(total <= 0 ? 0f : index / (float) total);
        }

        @Override
        public void onFinish(ScanRunner.Summary s) {
            try {
                // v1.0.0：手动「重新扫描」也要刷新「最近扫描」的时间戳。
                // 以前只有 Bootstrap 启动那轮会 ScanHistory.record，于是设置面板上会出现
                // 「刚扫完，但最近扫描还写着冷启动那一刻」—— 计数是活的（statusText 读活报告），
                // 时间却是旧的（timeText 读快照），自相矛盾。
                // 只主进程写（与 Bootstrap 同一纪律），失败不影响界面。
                if (s != null && s.total > 0 && Bootstrap.isMainProcess(sProcessName)) {
                    ScanHistory.record(s);
                }
            } catch (Throwable t) {
                Log.w("dialog: 落盘「最近扫描」快照失败（已忽略）: " + Log.brief(t));
            }
            try {
                setDone(s);
            } catch (Throwable t) {
                Log.w("dialog: 渲染结果失败（已忽略）: " + Log.brief(t));
            }
        }

        /* ------------------------------------------------ 渲染「扫描完成」 */

        private void setDone(ScanRunner.Summary s) {
            mState = STATE_DONE;
            mScanGroup.setVisibility(View.GONE);
            mDoneGroup.setVisibility(View.VISIBLE);
            mRescan.setAlpha(1f);
            mRescan.setClickable(true);

            ScanReport report = ScanReport.get();
            if (s == null) {
                s = new ScanRunner.Summary(report, 0, 0, 0, 0, 0, 0);
            }

            if (s.allPassed) {
                mResultTitle.setTextColor(mPal.green);
                mResultTitle.setText("✅ 全部方法扫描通过");
                mFailScroll.setVisibility(View.GONE);

                // A/B 全落空时不能只报「通过」——那是 primary 层的事实，必须显式说出来
                if (report != null && report.mainProcess && report.primaryMissing()) {
                    mResultTitle.setTextColor(mPal.orange);
                    mResultTitle.setText("⚠️ A/B 两层未命中");
                    mResultSub.setText("模块未生效：目标方法未找到，可能 App 已更新");
                } else {
                    mResultSub.setText(s.countText());
                }
            } else {
                mResultTitle.setTextColor(mPal.orange);
                mResultTitle.setText(s.failed + " 项未通过");
                mResultSub.setText(s.countText());
            }
            mMeta.setText(s.metaText());

            // 失败项逐行列出（通过的一项都不列 —— 这就是「不刷屏」）
            List<ScanReport.Entry> fails = report == null ? null : report.failures();
            if (fails != null && !fails.isEmpty()) {
                mFailList.removeAllViews();
                for (int i = 0; i < fails.size(); i++) {
                    mFailList.addView(failRow(fails.get(i), i == fails.size() - 1));
                }
                mFailScroll.setVisibility(View.VISIBLE);
            } else {
                mFailScroll.setVisibility(View.GONE);
            }

            // 可选未命中：折叠成一行
            List<ScanReport.Entry> opt = report == null ? null : report.optionalMisses();
            mOptionalBox.removeAllViews();
            if (opt != null && !opt.isEmpty()) {
                for (int i = 0; i < opt.size(); i++) {
                    ScanReport.Entry e = opt.get(i);
                    TextView line = text(mActivity, "· " + e.title + "：" + e.reasonText(),
                            12f, mPal.sub, false);
                    line.setPadding(0, dp(mActivity, 2), 0, 0);
                    mOptionalBox.addView(line);
                }
                mOptionalRow.setVisibility(View.VISIBLE);
                mOptionalBox.setVisibility(mOptionalExpanded ? View.VISIBLE : View.GONE);
                updateOptionalRow(opt.size());
                mOptionalRow.setOnClickListener(new OptionalToggle(this, opt.size()));
            } else {
                mOptionalRow.setVisibility(View.GONE);
                mOptionalBox.setVisibility(View.GONE);
            }

            Log.i("SCAN: —— 本轮共 " + s.total + " 项，通过 " + s.passed
                    + "，未通过 " + s.failed + "，可选未命中 " + s.optionalMissed
                    + "，常量关闭 " + s.disabled + "，用时 " + s.elapsedMs + "ms");
        }

        private void updateOptionalRow(int n) {
            mOptionalRow.setText("另有 " + n + " 项可选未命中（不影响使用）"
                    + (mOptionalExpanded ? " ▴" : " ▾"));
        }

        /** 一个失败项：`❌ 检查项名` + 缩进原因 + 缩进建议。 */
        private View failRow(ScanReport.Entry e, boolean last) {
            LinearLayout block = new LinearLayout(mActivity);
            block.setOrientation(LinearLayout.VERTICAL);
            if (!last) {
                block.setPadding(0, 0, 0, dp(mActivity, 12));
            }

            TextView head = text(mActivity, "❌ " + e.title, 14f, mPal.text, false);
            block.addView(head);

            TextView why = text(mActivity, e.reasonText(), 13f, mPal.sub, false);
            why.setPadding(dp(mActivity, 16), dp(mActivity, 3), 0, 0);
            block.addView(why);

            String advice = e.advice;
            if (advice != null && advice.length() > 0) {
                TextView sug = text(mActivity, "→ " + advice, 12f, mPal.orange, false);
                sug.setPadding(dp(mActivity, 16), dp(mActivity, 2), 0, 0);
                block.addView(sug);
            }
            return block;
        }

        /* ------------------------------------------------ 视图工具（全部不引用宿主资源） */

        private TextView text(Context c, String s, float sp, int color, boolean bold) {
            TextView t = new TextView(c);
            t.setText(s == null ? "" : s);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            t.setTextColor(color);
            t.setLineSpacing(dp(c, 2), 1f);
            if (bold) {
                t.setTypeface(t.getTypeface(), Typeface.BOLD);
            }
            return t;
        }

        private TextView pill(Context c, String s, int bg, int fg) {
            TextView t = text(c, s, 14f, fg, false);
            t.setGravity(Gravity.CENTER);
            int px = dp(c, 16);
            int py = dp(c, 10);
            t.setPadding(px, py, px, py);
            t.setBackground(rounded(bg, 12f, c));
            return t;
        }
    }

    /* ============================================================ 交互（薄壳 listener） */

    /*
     * 这四个必须是**静态**嵌套类，而且不能写成匿名类 —— 不是风格问题：
     * build-tools 34 的 d8（R8 8.2.2-dev）解析「非静态内部类」（带 this$0 且外层本身是嵌套类时）
     * 会内部 NPE（`Cannot invoke "String.length()" because "<parameter1>" is null`，
     * 崩在 graph.u2 构造上）。实测最小复现：A{B{非静态 C}} → A$B$C.class 必崩。
     * 静态类没有 this$0，绕开它；逻辑全部留在 Ui 里，这里只传一个引用。
     */

    static final class RescanClick implements View.OnClickListener {

        private final Ui mUi;

        RescanClick(Ui ui) {
            mUi = ui;
        }

        @Override
        public void onClick(View v) {
            mUi.onRescanClicked();
        }
    }

    static final class CloseClick implements View.OnClickListener {

        private final Ui mUi;

        CloseClick(Ui ui) {
            mUi = ui;
        }

        @Override
        public void onClick(View v) {
            mUi.onCloseClicked();
        }
    }

    /** 展开 / 收起「另有 N 项可选未命中」。 */
    static final class OptionalToggle implements View.OnClickListener {

        private final Ui mUi;
        private final int mCount;

        OptionalToggle(Ui ui, int count) {
            mUi = ui;
            mCount = count;
        }

        @Override
        public void onClick(View v) {
            mUi.toggleOptional(mCount);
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

    /** 「扫描线程没抢到」之后的 500ms 重试（具名静态类，同样是为了绕开 d8 的 non-static 问题）。 */
    static final class StartRetry implements Runnable {

        private final Ui mUi;

        StartRetry(Ui ui) {
            mUi = ui;
        }

        @Override
        public void run() {
            mUi.launchScan();
        }
    }

    /* ============================================================ 自绘控件 */

    /** 进度条：自绘两条圆角矩形（轨道 + 填充），不依赖任何 ProgressBar style 资源。 */
    static final class Bar extends View {

        private final Paint mTrack = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int mHeight;
        private float mFraction;

        Bar(Context c, int trackColor, int fillColor, int heightPx) {
            super(c);
            mTrack.setColor(trackColor);
            mFill.setColor(fillColor);
            mHeight = heightPx;
        }

        void setFraction(float f) {
            if (f < 0f) {
                f = 0f;
            }
            if (f > 1f) {
                f = 1f;
            }
            mFraction = f;
            invalidate();
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), mHeight);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float h = getHeight();
            float w = getWidth();
            float r = h / 2f;
            canvas.drawRoundRect(0f, 0f, w, h, r, r, mTrack);
            float fw = w * mFraction;
            if (fw > 0f) {
                // 进度很小时也保留一个圆头，避免看起来像「没动」
                if (fw < h) {
                    fw = h;
                }
                canvas.drawRoundRect(0f, 0f, fw, h, r, r, mFill);
            }
        }
    }

    /** 有最大高度的 ScrollView（失败项最多占约屏高 40%，超过就滚动）。 */
    static final class MaxScroll extends ScrollView {

        private final int mMaxHeight;

        MaxScroll(Context c, int maxHeight) {
            super(c);
            mMaxHeight = maxHeight;
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, heightSpec);
            int h = getMeasuredHeight();
            if (mMaxHeight > 0 && h > mMaxHeight) {
                setMeasuredDimension(getMeasuredWidth(), mMaxHeight);
            }
        }
    }

    /* ============================================================ 配色 / 尺寸 */

    /** 浅色与深色两套常量（夜间用 `uiMode & UI_MODE_NIGHT_MASK` 判断）。 */
    static final class Palette {

        final int card;
        final int text;
        final int sub;
        final int track;
        final int blue;
        final int green;
        final int orange;
        final int btnPrimary;
        final int btnPrimaryText;
        final int btnGhost;
        final int btnGhostText;

        private Palette(boolean night) {
            if (night) {
                card = 0xFF1E2023;
                text = 0xFFECEDEF;
                sub = 0xFF9AA0A8;
                track = 0xFF33373C;
                blue = 0xFF5B9BF3;
                green = 0xFF4CD07D;
                orange = 0xFFF0A85C;
                btnPrimary = 0xFF3C7FE0;
                btnPrimaryText = 0xFFFFFFFF;
                btnGhost = 0xFF2A2E33;
                btnGhostText = 0xFFB9BFC7;
            } else {
                card = 0xFFFFFFFF;
                text = 0xFF17181A;
                sub = 0xFF7A7F87;
                track = 0xFFEBEDF0;
                blue = 0xFF2F80ED;
                green = 0xFF27AE60;
                orange = 0xFFF2994A;
                btnPrimary = 0xFF2F80ED;
                btnPrimaryText = 0xFFFFFFFF;
                btnGhost = 0xFFF1F3F5;
                btnGhostText = 0xFF4A5058;
            }
        }

        static Palette of(Context ctx) {
            boolean night = false;
            try {
                night = (ctx.getResources().getConfiguration().uiMode
                        & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            } catch (Throwable ignored) {
                // 读不到主题就按浅色处理（宁可亮一点，也别黑底黑字）
            }
            return new Palette(night);
        }
    }

    /* ============================================================ 资源无关的 dp / drawable */

    static int dp(Context c, float v) {
        try {
            return (int) (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                    c.getResources().getDisplayMetrics()) + 0.5f);
        } catch (Throwable t) {
            return (int) v;
        }
    }

    /** 四角圆角矩形。 */
    static GradientDrawable rounded(int color, float radiusDp, Context ctx) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }
}
