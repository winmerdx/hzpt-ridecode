/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 注入后的启动流程（Bootstrap.run）。Application 活起来之后才跑，只跑一次。
 * input   : 目标进程的 Context / ClassLoader / 进程名
 * output  : 已安装的钩子 + 填好的 ScanReport（+ 安排补扫）
 *
 * 时序（为什么要等 Application）
 * -----------------------------
 * attachBaseContext 时拿不到稳定 Context（有些壳会换 base），也还没有 Application；
 * 业务类的 ClassLoader 也可能没热身。所以：
 *   attachBaseContext  → 只捕获 Context（+ 一个 2s 兜底，防止某些 App 不调 onCreate）
 *   Application.onCreate 之后 → Bootstrap.run()：挂 Activity.onCreate（弹窗入口）、
 *                               跑目标表扫描、安排补扫。
 * 这个顺序保证「第一个 Activity 起来之前，钩子和报告都已经就绪」。
 */
package io.github.winmerdx.ridecode;

import android.content.Context;

public final class Bootstrap {

    /** 只跑一次。双入口（legacy+modern 都被调用）时这里也挡一道。 */
    private static final java.util.concurrent.atomic.AtomicBoolean sRan =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static volatile Context sContext;
    private static volatile ClassLoader sClassLoader;
    private static volatile String sProcessName = "?";
    private static volatile boolean sMainProcess = true;

    private Bootstrap() {
    }

    /**
     * 阶段 2 是否已经跑过（v1.1.1）。
     *
     * 三条 Context 捕获路径（ContextWrapper#attachBaseContext /
     * Instrumentation#callApplicationOnCreate / Application#onCreate）都会调 {@link #run}，
     * 靠这个读开关实现「谁先到谁拉起、后来的不再重跑」。
     */
    public static boolean hasRun() {
        return sRan.get();
    }

    /**
     * 当前捕获到的 Context（可能为 null）。
     *
     * v1.4.0 起给 T1-G 用：钩子在 `BaseMvpActivity#onStart()` 里命中时，需要 Context 才能
     * 弹那条「已阻止后台超时重启」的 Toast。拿不到只是少一条 Toast，不影响阻断本身。
     */
    static Context context() {
        return sContext;
    }

    /**
     * 捕获到的业务 ClassLoader（可能为 null）。
     *
     * v1.5.0 起给 ScanDialog 的「重新扫描」用：弹窗是用户随时点开的，那时必须拿**同一个**
     * ClassLoader 去反射，否则会在这个进程里另起一份类（钩子挂错地方）。
     * null 时 Hooker 会自己回落到本模块的 ClassLoader。
     */
    static ClassLoader classLoader() {
        return sClassLoader;
    }

    /* ------------------------------------------------------------ 捕获 */

    /** Application.attachBaseContext 里调用：只记 Context，不做重活。 */
    public static void attach(Context context, ClassLoader cl, String processName) {
        if (context != null && sContext == null) {
            sContext = context;
        }
        if (cl != null && sClassLoader == null) {
            sClassLoader = cl;
        }
        if (processName != null) {
            sProcessName = processName;
            sMainProcess = isMainProcess(processName);
        }
    }

    /**
     * 判定主进程：进程名等于包名，或没有 ":"（部分框架传空/包名）。
     * 判不出来时**当作主进程**——宁可多挂一次（幂等），也不要静默不挂。
     */
    public static boolean isMainProcess(String processName) {
        if (processName == null || processName.length() == 0) {
            return true;
        }
        if (Targets.TARGET_PACKAGE.equals(processName)) {
            return true;
        }
        return processName.indexOf(':') < 0;
    }

    /* ------------------------------------------------------------ 主流程 */

    /** Application.onCreate 之后调用。幂等：第二次直接返回。 */
    public static void run(Context context) {
        if (!sRan.compareAndSet(false, true)) {
            Log.i("bootstrap: 已经跑过，跳过");
            return;
        }
        long startedAt = System.currentTimeMillis();
        try {
            if (context != null && sContext == null) {
                sContext = context;
            }
            ClassLoader cl = sClassLoader != null ? sClassLoader : Bootstrap.class.getClassLoader();

            ScanReport report = new ScanReport();
            report.moduleVersion = BuildInfo.VERSION_NAME;
            report.moduleVersionCode = BuildInfo.VERSION_CODE;
            report.buildStamp = BuildInfo.BUILD_STAMP;
            report.packageName = Targets.TARGET_PACKAGE;
            report.processName = sProcessName;
            report.mainProcess = sMainProcess;
            report.backend = HookApi.backendName();
            report.apiVersion = HookApi.apiVersion();
            report.frameworkName = HookApi.frameworkName();
            report.frameworkVersion = HookApi.frameworkVersion();
            ScanReport.set(report);
            fillAppVersion(report);
            // 注：自愈**不再**在这里无条件触发（v1.1.0 起按需）——见下面首轮扫描之后那一小段。

            Log.i("bootstrap: backend=" + report.backend
                    + " api=" + report.apiVersion
                    + " framework=" + report.frameworkName + " " + report.frameworkVersion
                    + " proc=" + report.processName + " main=" + report.mainProcess
                    + " app=" + report.appVersionName + "/" + report.appVersionCode);

            // 1) 弹窗入口必须先就绪：它挂在 Activity.onResume 上，比业务扫描更早被需要。
            ScanDialog.install(cl, sProcessName);

            // 1.05) v1.6.0 设置页入口：挂 SystemSettingActivity#initView（after）。
            //       必须排在第一个 Activity 起来之前 —— 用户随时可能点「我的 → 齿轮」。
            //       它内部全程 try/catch：挂不上只是设置页里少一行入口，不影响任何业务钩子。
            SettingsEntry.install(cl);

            // 1.1) v1.5.0 偏好层：三个开关落在目标 App 自己的 prefs 里，首次运行写默认值。
            //      必须在任何门控（Notifier/T1-G/弹窗）之前装好 —— 装不上也只是回落默认值。
            ModulePrefs.install(context);
            Log.i("prefs: " + ModulePrefs.describe());

            // 1.5) 登录态判定器拿到 Context/ClassLoader（A 层钩子要用它决定「该不该拦」）。
            LoginState.install(sContext, cl);

            // 2) 业务目标表。子进程默认不挂（见 Targets.PROC_MAIN 注释）。
            if (sMainProcess) {
                // 2.0) 观测层（v1.3.0）：先装追踪点，再装业务钩子 ——
                //      这样「谁进来、谁调了 C0、谁 finish 了」从第一刻起就有记录。
                //      它只记录、不改任何返回值（Targets.ENABLE_TRACE 默认开）。
                Trace.install(cl);
                // 2.05) 栈顶追踪（v1.4.0）：T1-G 的唯一输入。必须排在业务扫描之前 ——
                //       第一个页面 onStart 时 `mb.j#c()` 就要读它，晚一步 G 层就只能放行。
                TopActivity.install();
                Hooker.scan(cl, report, true, false);
                // 2.1) v1.1.0 运行期自愈（**按需**）：首轮扫描有缺口才去扫目标 dex。
                //      表/别名能全命中时完全不跑 —— 省掉一次 106 MB 的 origin.apk 抽取 + 0.7s 扫描。
                //      自愈结果落地后，3) 的补扫会自动把缺的项补挂上。
                if (sMainProcess && report.appVersionCode > 0) {
                    if (report.primaryMissing() || report.missingRequiredCount() > 0) {
                        Log.i("heal: 首轮有缺口（missing=" + report.missingRequiredCount()
                                + " primaryMissing=" + report.primaryMissing() + "）→ 启动自愈");
                        SelfHeal.ensure(sContext, report.appVersionCode);
                    } else {
                        Log.i("heal: 首轮全命中，跳过自愈（省一次 dex 扫描）");
                        SelfHeal.markSkipped("首轮全命中");
                    }
                }
                // 2.5) 环境探针 + 登录态：只做存在性检查 / 三级降级判定，不挂钩。
                collectEnvProbes(report, cl);
                report.loginNote = LoginState.describe();
            } else {
                Hooker.markAllSkipped(report, "子进程，按目标表配置不挂业务钩子");
                Log.i("bootstrap: 子进程，业务钩子跳过");
            }

            // 3) 补扫：业务类常常懒加载，第一轮 MISSING 不代表 App 更新了。
            scheduleRescan(cl);

            // 4) 记录本轮扫描的健康度（弹窗门控用）+ 给用户一条「模块活着」的即时反馈。
            recordScanHealth(report);
            // 4.5) v1.3.0：把完整扫描文本按行打成 `SCAN:` 日志 ——
            //      即使弹窗一次都没显示出来（瞬时宿主），日志导出里也能看到全部 6 项状态。
            logScanLines(report);
            String installFailure = Notifier.installFailure();
            if (installFailure == null) {
                Notifier.injected(sContext, sProcessName);
            } else {
                Notifier.failedNow(sContext, installFailure);
            }

            Log.i("bootstrap: 完成，用时 " + (System.currentTimeMillis() - startedAt) + " ms");
        } catch (Throwable t) {
            // 整个 bootstrap 失败也必须放行：目标 App 照常启动，用户从 Toast/弹窗/日志看到原因。
            Log.e("bootstrap: 整体失败（已放行，不影响 App 启动）", t);
            Notifier.failedNow(sContext, Log.brief(t));
        }
    }

    /* ------------------------------------------------------------ 扫描文本（v1.3.0） */

    /**
     * 把完整扫描文本按行打成 `SCAN:` 日志。
     *
     * 为什么单独做这件事：v1.2.0 的全部扫描结论只存在于弹窗里，而弹窗在瞬时宿主上
     * **可能一次都看不到**（真机实测：日志说「已显示」，用户说「没弹窗」）。
     * 打成多行日志后，用户导出 LSPosed 日志就能看到全部 6 项状态，不再依赖弹窗。
     */
    private static void logScanLines(ScanReport report) {
        try {
            if (report == null) {
                Log.i("SCAN: 报告缺失（Hooker 没跑）");
                return;
            }
            String text = report.toText();
            String[] lines = text.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                Log.i("SCAN: " + lines[i]);
            }
            Log.i("SCAN: —— 以上共 " + lines.length + " 行（弹窗没显示也能从这里读全）");
        } catch (Throwable t) {
            Log.w("SCAN: 输出失败（已忽略）: " + Log.brief(t));
        }
    }

    /* ------------------------------------------------------------ 扫描健康度 */

    /**
     * 记录「这一轮扫描到底有没有命中」，供弹窗门控使用（v1.1.1）。
     *
     * 为什么需要：v1.1.0 的弹窗只在版本戳变化时弹**一次**。如果那唯一的一次恰好是坏的
     * （注入失败 / 方法全 MISSING），用户之后再也不会看到任何提示，于是感觉「好像也没发生什么」。
     * 现在把结论落盘：本轮全部未命中 → 下次启动继续弹，直到出现一次有效扫描为止。
     *
     * 只在主进程写：子进程的「全部 SKIPPED」不是失败，不能污染主进程的判定。
     */
    private static void recordScanHealth(ScanReport report) {
        if (!sMainProcess) {
            return;
        }
        Context ctx = sContext;
        if (ctx == null) {
            return;
        }
        try {
            boolean empty = report == null || report.nothingWorked();
            State.get(ctx).setLastScanEmpty(empty);
            if (empty) {
                Log.w("bootstrap: 本轮扫描全部未命中 —— 下次启动仍会弹窗（避免「只弹一次但那次是坏的」）");
            }
            // v1.6.0：顺手落一份「最近扫描」快照，供设置页入口行与设置面板跨进程读取
            //（进程内优先读 ScanReport.get()，见 ScanHistory.statusText 的两级读取）。
            ScanHistory.record(report);
        } catch (Throwable t) {
            Log.w("bootstrap: 记录扫描健康度失败（已忽略）: " + Log.brief(t));
        }
    }

    /* ------------------------------------------------------------ 补扫 */

    /**
     * 3s / 10s 各补扫一次（只重试上一轮没挂上的项）。
     * 全部挂上就不再排下一轮，避免无意义唤醒。
     */
    private static void scheduleRescan(final ClassLoader cl) {
        try {
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            h.postDelayed(new Rescan(cl), 3000);
            h.postDelayed(new Rescan(cl), 10000);
        } catch (Throwable t) {
            Log.w("bootstrap: 无法安排补扫: " + Log.brief(t));
        }
    }

    private static final class Rescan implements Runnable {

        private final ClassLoader mCl;

        Rescan(ClassLoader cl) {
            mCl = cl;
        }

        @Override
        public void run() {
            try {
                ScanReport report = ScanReport.get();
                if (report == null || !sMainProcess) {
                    return;
                }
                if (report.pendingCount() == 0 && report.hookedCount() > 0) {
                    return;                        // 全部挂上（含可选项）就不用再扫
                }
                Log.i("bootstrap: 补扫开始");
                Hooker.scan(mCl, report, true, true);
            } catch (Throwable t) {
                Log.w("bootstrap: 补扫失败（已忽略）: " + Log.brief(t));
            }
        }
    }

    /* ------------------------------------------------------------ 环境探针 */

    /**
     * 环境存在性检查：只 Class.forName，**不挂钩**。
     *
     * 用途：判断「App 结构是否整体变化」。五个探针（码页容器 / 公交卡码子页 / 首页 / 启动页 /
     * 登录态门面）只要有一个不见了，就说明 TARGETS 的类名/方法名都得重新核对 —— 这比只看
     * 「A 项 MISSING」更能区分「方法改名」和「整个模块都装错了地方」。
     */
    private static void collectEnvProbes(ScanReport report, ClassLoader cl) {
        String[] probes = Targets.ENV_PROBES;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < probes.length; i++) {
            boolean present;
            try {
                present = Hooker.findClass(probes[i], cl) != null;
            } catch (Throwable t) {
                present = false;
            }
            report.addEnvProbe(probes[i], present);
            sb.append(i == 0 ? "" : " ").append(probes[i]).append('=').append(present ? "ok" : "missing");
        }
        Log.i("env: " + sb);
    }

    /* ------------------------------------------------------------ 目标 App 版本 */

    private static void fillAppVersion(ScanReport report) {
        Context ctx = sContext;
        if (ctx == null) {
            return;
        }
        try {
            android.content.pm.PackageInfo pi =
                    ctx.getPackageManager().getPackageInfo(Targets.TARGET_PACKAGE, 0);
            report.appVersionCode = pi.versionCode;
            report.appVersionName = pi.versionName == null ? "?" : pi.versionName;
        } catch (Throwable t) {
            Log.w("bootstrap: 读取目标 App 版本失败: " + Log.brief(t));
        }
    }
}
