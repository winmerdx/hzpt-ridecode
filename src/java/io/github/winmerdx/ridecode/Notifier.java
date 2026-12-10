/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 注入结果的**即时感知**反馈（v1.1.1）：一条 Toast，成功一条、失败一条。
 * input   : 目标进程的 Context + 进程名
 * output  : 主线程上的一条 Toast（+ 一行 HZPT 日志）
 *
 * 为什么值得为一行 Toast 单开一个类
 * -------------------------------
 * 用户很可能没有 adb、也不会去翻 LSPosed 日志。在「注入成功/失败」这件事上，
 * Toast 是他**唯一**能当场确认「模块活着」的信号 —— 弹窗只在版本变化时弹，
 * 一旦那一次是坏的，后面就再没有任何可见反馈（v1.1.0 的实际情况就是这样）。
 *
 * 三条纪律：
 *   1) 一律 post 到主线程（注入时可能在别的线程/极早阶段）。
 *   2) 全程 try/catch —— 弹 Toast 失败绝不允许影响目标 App（铁律：失败即放行）。
 *   3) 只弹一条：static AtomicBoolean 一次性守卫，主进程 + 子进程、三条捕获路径
 *      交汇时也只弹一次；子进程（:pushservice 等）直接不弹，免得一次启动弹两条。
 *
 * v1.5.0：这两条（成功/失败）现在受偏好 `ModulePrefs.injectToastEnabled` 管。
 * 判定做**两次**：调用点一次（早退省钱），ToastTask 里再一次 —— 因为最早那条路径
 * 在 attachBaseContext 阶段跑，那时还读不到 prefs，只能按默认放行；等 Runnable 真正
 * 跑到主线程时 Application 一定 attach 完了，那一次才是用户的真实选择。
 * T1-G 的「已阻止后台超时重启」不归这个开关管：v1.0.0 起它有**自己的**键
 * `bgRestartToastEnabled`（关掉只静音，阻断照做）。
 */
package io.github.winmerdx.ridecode;

import android.content.Context;
import android.widget.Toast;

import java.util.concurrent.atomic.AtomicBoolean;

public final class Notifier {

    /** 本进程只弹一条（成功与失败共享这个名额：说清楚「到底成没成」一件事）。 */
    private static final AtomicBoolean sShown = new AtomicBoolean(false);

    /** v1.4.0：T1-G 的「已阻止后台超时重启」提示，独立名额，一个进程只弹一次。 */
    private static final AtomicBoolean sGRestartShown = new AtomicBoolean(false);

    /** 装钩子阶段记录的失败原因；有 Context 之后补弹用（只在日志里用，绝不外泄堆栈）。 */
    private static volatile String sInstallFailure;

    private Notifier() {
    }

    /* ------------------------------------------------------------ 对外 */

    /**
     * 注入成功：模块已在目标进程里活起来（钩子装好 + Context 已捕获）。
     * 子进程不弹 —— 否则一次启动会出现「主进程一条 + pushservice 一条」。
     */
    public static void injected(Context ctx, String processName) {
        if (!Bootstrap.isMainProcess(processName)) {
            Log.i("toast: 子进程（" + processName + "）不弹注入提示，避免重复");
            return;
        }
        // v1.5.0：偏好的第一道门（这里读不到 prefs 时按默认 true 放行，
        // 真正的判定在 ToastTask 里再做一次 —— 那时 Application 已经 attach 完，一定读得到）
        if (!ModulePrefs.injectToast()) {
            Log.i("toast: injectToastEnabled=false，跳过注入成功提示");
            return;
        }
        String text = "HZPT 模块已注入 · "
                + HookApi.backendName() + "/api" + HookApi.apiVersion()
                + " · " + BuildInfo.VERSION_NAME;
        show(ctx, text, "backend=" + HookApi.backendName()
                + " api=" + HookApi.apiVersion()
                + " framework=" + HookApi.frameworkName() + " " + HookApi.frameworkVersion());
    }

    /**
     * 注入失败：给用户一条「失败了，去看日志」。
     *
     * 注意：如果三条 Context 捕获路径全挂（连钩子都没有），本进程根本没有 Context 可用，
     * 这里就弹不出来 —— 此时只记日志（见 {@link #markInstallFailed}），
     * 用户侧要从 LSPosed 模块日志里看那三行 ERROR。
     */
    public static void failedNow(Context ctx, String reason) {
        if (!ModulePrefs.injectToast()) {
            Log.i("toast: injectToastEnabled=false，跳过注入失败提示（原因仍进日志）: " + reason);
            return;
        }
        show(ctx, "HZPT 注入失败：见日志", reason);
    }

    /** 没有 Context 时的失败留痕（只写日志，不弹）。 */
    public static void markInstallFailed(String reason) {
        sInstallFailure = reason;
        Log.e("toast: 注入失败已记录 -> " + reason + "（本进程若无 Context 则无法弹 Toast）");
    }

    /**
     * v1.4.0：T1-G 首次阻断「后台超时重启」时给一条 Toast。
     *
     * 为什么值得弹：用户感知到的是「点了快捷方式却没跳首页」，如果不解释，他会以为模块坏了。
     * 一个进程只弹一次（自己一个名额，不占用 {@link #injected} 的那一个）——
     * 否则每次超时都会弹一条，反而变成骚扰。
     *
     * v1.0.0：这条现在有自己的开关 `bgRestartToastEnabled`。关掉之后**阻断照做、只是不弹** ——
     * 阻断本身没有开关（核心能力，见 docs/14），所以「静音」和「不拦」不再是一件事。
     */
    static void bgRestartSuppressed(Context ctx) {
        if (ctx == null) {
            Log.i("toast: 已阻止后台超时重启（无 Context，只记日志）");
            return;
        }
        if (!ModulePrefs.bgRestartToast()) {
            Log.i("toast: bgRestartToastEnabled=false，跳过「已阻止后台超时重启」提示"
                    + "（阻断本身不受影响，仍会留在乘车码页）");
            return;
        }
        if (!sGRestartShown.compareAndSet(false, true)) {
            return;
        }
        try {
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .post(new ToastTask(ctx, "已阻止后台超时重启（停留乘车码）",
                            ModulePrefs.KEY_BG_RESTART_TOAST));
            Log.i("toast: 已阻止后台超时重启（停留乘车码）");
        } catch (Throwable t) {
            sGRestartShown.set(false);            // 排不进队列就把名额还回去，下次再试
            Log.w("toast: 安排「已阻止后台超时重启」失败（已忽略）: " + Log.brief(t));
        }
    }

    /** 有没有记录过安装期失败（Bootstrap 起来后据此决定弹成功还是失败）。 */
    public static String installFailure() {
        return sInstallFailure;
    }

    /* ------------------------------------------------------------ 内部 */

    private static void show(final Context ctx, final String text, final String logDetail) {
        if (ctx == null) {
            Log.w("toast: 没有 Context，放弃显示「" + text + "」（详情仍会进日志）");
            return;
        }
        if (!sShown.compareAndSet(false, true)) {
            return;
        }
        try {
            // ⚠ 这里**不能**在 attachBaseContext 阶段调 ctx.getApplicationContext()：
            // 那一刻 ContextWrapper.mBase 还没赋上，会 NPE。改在 Runnable 里解析，
            // 那时 attach 早已完成（我们只是把显示排进主线程队列）。
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .post(new ToastTask(ctx, text));
            Log.i("toast: " + text + (logDetail == null ? "" : "  [" + logDetail + "]"));
        } catch (Throwable t) {
            Log.w("toast: 安排显示失败（已忽略）: " + Log.brief(t));
        }
    }

    static final class ToastTask implements Runnable {

        private final Context mCtx;
        private final String mText;

        /**
         * 门控这条 Toast 的偏好键（null = 不受任何偏好约束）。
         *
         * v1.5.0 时这里是个 boolean（只有「注入成功/失败」受管）；v1.0.0 起 G 层那条也有了
         * 自己的键，于是换成「键」而不是「布尔」—— 同一个 Runnable 能给不同 Toast 挂不同门。
         */
        private final String mPrefKey;

        ToastTask(Context ctx, String text) {
            this(ctx, text, ModulePrefs.KEY_INJECT_TOAST);
        }

        ToastTask(Context ctx, String text, String prefKey) {
            mCtx = ctx;
            mText = text;
            mPrefKey = prefKey;
        }

        @Override
        public void run() {
            try {
                Context app = mCtx;
                try {
                    Context c = mCtx.getApplicationContext();
                    if (c != null) {
                        app = c;
                    }
                } catch (Throwable ignored) {
                    // 拿不到 application context 就用传进来的这个（Application 本身就是 Context）
                }
                // 偏好的二次判定：attachBaseContext 阶段可能还读不到 prefs（按默认放行），
                // 到这里 Application 一定已经 attach，读得到就一定是用户的真实选择。
                if (mPrefKey != null && !ModulePrefs.get(mPrefKey, true)) {
                    Log.i("toast: " + mPrefKey + "=false（二次判定），不弹「" + mText + "」");
                    return;
                }
                Toast.makeText(app, mText, Toast.LENGTH_LONG).show();
            } catch (Throwable t) {
                // 弹 Toast 失败绝不影响 App；把名额还回去，让后续（Bootstrap.run）有机会重试一次
                sShown.set(false);
                Log.w("toast: 显示失败（已忽略，名额已还回）: " + Log.brief(t));
            }
        }
    }
}
