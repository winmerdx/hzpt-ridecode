/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 把扫描做成「可观察的流」（v1.5.0）：后台线程逐项跑，主线程逐项回调。
 * input   : ClassLoader + 本进程的 ScanReport（Bootstrap 建好的那份，扫描结果写回同一份）
 * output  : Listener 的 4 个回调（onStart / onItemStart / onItemDone / onFinish）+ Summary
 *
 * 它和 Hooker.scan 的分工
 * ----------------------
 *   Hooker.scan(cb)   —— 懂「怎么挂」，在**调用它的线程**上同步回调（60~90ms 节奏）。
 *   ScanRunner.start  —— 懂「怎么不卡」，把扫描放到 daemon 线程，回调派发到主线程，
 *                        并保证 onFinish **恰好一次**（即使扫描中途抛异常）。
 *
 * 为什么必须有「恰好一次 onFinish」
 * ------------------------------
 * 弹窗的状态机只在 onFinish 那一刻从「扫描中」切到「结果」。少一次 → 永远停在进度条；
 * 多一次 → 结果被覆盖两次。所以这里用 AtomicBoolean 兜底，异常路径也走同一出口。
 *
 * 为什么要有「代数」（generation）
 * ------------------------------
 * 用户点「重新扫描」时上一轮的线程可能还没结束，它的迟到回调会把新界面打回旧状态。
 * 每次 start 自增一个代数，回调里对不上代数的、以及已经被 cancel 的，全部丢弃。
 *
 * 为什么全是「具名内部类」而不是匿名类
 * ----------------------------------
 * build-tools 34 的 d8（R8 8.2.2）在解析**构造器里创建的匿名类**时会内部 NPE
 * （`Cannot invoke "String.length()" because "<parameter1>" is null`，崩在 DexString 构造上）。
 * 这个 bug 与代码无关、与产物无关，纯粹是那一版 d8 的解析器缺陷；具名内部类不产生
 * EnclosingMethod 属性，绕开它，顺便与本模块其余 19 个类的写法保持一致（可读、可 grep）。
 */
package io.github.winmerdx.ridecode;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class ScanRunner {

    /* ------------------------------------------------------------ 对外协议 */

    /** 扫描流的事件（**全部在主线程回调**）。 */
    public interface Listener {

        /** 开跑：total = 本轮目标表项数（弹窗用它把「/ 7」先画出来）。 */
        void onStart(int total);

        /** 开始处理第 index 项（1-based）。 */
        void onItemStart(Targets.Target t, int index, int total);

        /** 第 index 项有结论了。 */
        void onItemDone(Targets.Target t, ScanReport.Entry e, int index, int total);

        /** 整轮结束（**恰好一次**）。 */
        void onFinish(Summary s);
    }

    /** 一轮扫描的汇总（弹窗「扫描完成」态直接读它）。 */
    public static final class Summary {

        /** 本轮目标表项数。 */
        public final int total;

        /** 通过项 = total - failed（可选未命中 / 常量关闭都算「不算失败」）。 */
        public final int passed;

        /** 真正的失败项数（弹窗标题里的 N）。 */
        public final int failed;

        /** 可选未命中数（折叠成一行）。 */
        public final int optionalMissed;

        /** 常量关闭数（⚪，不是故障）。 */
        public final int disabled;

        public final long elapsedMs;

        public final boolean allPassed;

        public final String backend;
        public final int apiVersion;
        public final String appVersion;
        public final int appVersionCode;

        Summary(ScanReport r, int total, int passed, int failed, int optionalMissed,
                int disabled, long elapsedMs) {
            this.total = total;
            this.passed = passed;
            this.failed = failed;
            this.optionalMissed = optionalMissed;
            this.disabled = disabled;
            this.elapsedMs = elapsedMs;
            this.allPassed = failed == 0;
            this.backend = r == null ? "none" : r.backend;
            this.apiVersion = r == null ? 0 : r.apiVersion;
            this.appVersion = r == null || r.appVersionName == null ? "?" : r.appVersionName;
            this.appVersionCode = r == null ? -1 : r.appVersionCode;
        }

        /** `6/6 项 · 用时 42ms` */
        public String countText() {
            return passed + "/" + total + " 项 · 用时 " + elapsedMs + "ms";
        }

        /** `modern · API 102 · 目标 3.5.14(111)` */
        public String metaText() {
            return backend + " · API " + apiVersion + " · 目标 " + appVersion + "(" + appVersionCode + ")";
        }

        @Override
        public String toString() {
            return "scan done: " + countText() + " failed=" + failed
                    + " optionalMissed=" + optionalMissed + " disabled=" + disabled
                    + " allPassed=" + allPassed + " [" + metaText() + "]";
        }
    }

    /* ------------------------------------------------------------ 状态 */

    /** 同一时刻只允许一轮扫描（两轮并发写同一个 ScanReport 会互相覆盖）。 */
    private static final AtomicBoolean sRunning = new AtomicBoolean(false);

    /** 代数：cancel / 新 start 都会 +1，旧回调据此丢弃。 */
    private static final AtomicInteger sGen = new AtomicInteger(0);

    private ScanRunner() {
    }

    /* ------------------------------------------------------------ 入口 */

    /**
     * 起一轮扫描（**立即返回**，不等结果）。
     *
     * @return false = 已有一轮在跑 / 参数不合法 / 起线程失败
     */
    public static boolean start(ClassLoader cl, ScanReport report,
                                boolean mainProcess, Listener listener) {
        if (listener == null) {
            return false;
        }
        if (!sRunning.compareAndSet(false, true)) {
            Log.w("scan: 上一轮还没结束，忽略这次 start");
            return false;
        }
        final int gen = sGen.incrementAndGet();
        final Handler main = new Handler(Looper.getMainLooper());
        final int total = Hooker.targetCount(mainProcess);

        Log.i("scan: 开始（gen=" + gen + " total=" + total + " main=" + mainProcess + "）");
        dispatch(main, gen, new StartNotice(listener, total));

        Worker worker = new Worker(cl, report, mainProcess, listener, main, gen, total);
        Thread thread = new Thread(worker, "hzpt-scan");
        thread.setDaemon(true);
        try {
            thread.start();
        } catch (Throwable t) {
            sRunning.set(false);
            Log.e("scan: 起扫描线程失败（已放行）", t);
            return false;
        }
        return true;
    }

    /** 丢弃当前这一轮的所有后续回调（用户关弹窗 / 重新扫描时用）。 */
    public static void cancel() {
        sGen.incrementAndGet();
        Log.i("scan: 已作废当前一轮的后续回调（gen -> " + sGen.get() + "）");
    }

    /* ------------------------------------------------------------ 主线程派发 */

    /** 派发到主线程；代数对不上就丢掉（省钱且避免旧界面被新回调打乱）。 */
    private static void dispatch(final Handler main, final int gen, final Runnable r) {
        try {
            main.post(new Guarded(gen, r));
        } catch (Throwable t) {
            Log.w("scan: 派发回调失败（已忽略）: " + Log.brief(t));
        }
    }

    /** 带代数校验的 Runnable（代数不符 = 这一轮已作废，直接丢）。 */
    private static final class Guarded implements Runnable {

        private final int mGen;
        private final Runnable mDelegate;

        Guarded(int gen, Runnable delegate) {
            mGen = gen;
            mDelegate = delegate;
        }

        @Override
        public void run() {
            if (mGen != sGen.get()) {
                return;
            }
            try {
                mDelegate.run();
            } catch (Throwable t) {
                Log.w("scan: 主线程回调异常（已忽略）: " + Log.brief(t));
            }
        }
    }

    /* ------------------------------------------------------------ 回调载体 */

    private static final class StartNotice implements Runnable {

        private final Listener mListener;
        private final int mTotal;

        StartNotice(Listener l, int total) {
            mListener = l;
            mTotal = total;
        }

        @Override
        public void run() {
            mListener.onStart(mTotal);
        }
    }

    private static final class ItemStartNotice implements Runnable {

        private final Listener mListener;
        private final Targets.Target mTarget;
        private final int mIndex;
        private final int mTotal;

        ItemStartNotice(Listener l, Targets.Target t, int index, int total) {
            mListener = l;
            mTarget = t;
            mIndex = index;
            mTotal = total;
        }

        @Override
        public void run() {
            mListener.onItemStart(mTarget, mIndex, mTotal);
        }
    }

    private static final class ItemDoneNotice implements Runnable {

        private final Listener mListener;
        private final Targets.Target mTarget;
        private final ScanReport.Entry mEntry;
        private final int mIndex;
        private final int mTotal;

        ItemDoneNotice(Listener l, Targets.Target t, ScanReport.Entry e, int index, int total) {
            mListener = l;
            mTarget = t;
            mEntry = e;
            mIndex = index;
            mTotal = total;
        }

        @Override
        public void run() {
            mListener.onItemDone(mTarget, mEntry, mIndex, mTotal);
        }
    }

    private static final class FinishNotice implements Runnable {

        private final Listener mListener;
        private final Summary mSummary;

        FinishNotice(Listener l, Summary s) {
            mListener = l;
            mSummary = s;
        }

        @Override
        public void run() {
            mListener.onFinish(mSummary);
        }
    }

    /* ------------------------------------------------------------ 扫描线程 */

    /** 干活的 Runnable：跑 Hooker.scan，把每项结果派发回主线程，最后**恰好一次** onFinish。 */
    private static final class Worker implements Runnable {

        private final ClassLoader mCl;
        private final ScanReport mReport;
        private final boolean mMainProcess;
        private final Listener mListener;
        private final Handler mMain;
        private final int mGen;
        private final int mTotal;

        /** 已处理到第几项（1-based；只在扫描线程里读写）。 */
        private int mIndex;

        Worker(ClassLoader cl, ScanReport report, boolean mainProcess, Listener listener,
               Handler main, int gen, int total) {
            mCl = cl;
            mReport = report;
            mMainProcess = mainProcess;
            mListener = listener;
            mMain = main;
            mGen = gen;
            mTotal = total;
        }

        @Override
        public void run() {
            long startedAt = System.currentTimeMillis();
            try {
                Hooker.scan(mCl, mReport, mMainProcess, false, new ScanCallback(this));
            } catch (Throwable t) {
                // 扫描线程的异常也走同一个出口：界面必须能离开「扫描中」
                Log.e("scan: 扫描线程异常（已转为结果态）", t);
            } finally {
                sRunning.set(false);
                Summary s = summarize(mReport, System.currentTimeMillis() - startedAt);
                Log.i("scan: " + s.toString());
                dispatch(mMain, mGen, new FinishNotice(mListener, s));
            }
        }

        /* ---- Hooker 的逐项回调落在扫描线程上，这里转成主线程事件 ---- */

        void onItemStarted(Targets.Target t) {
            mIndex++;
            dispatch(mMain, mGen, new ItemStartNotice(mListener, t, mIndex, mTotal));
        }

        void onItemFinished(Targets.Target t, ScanReport.Entry e) {
            dispatch(mMain, mGen, new ItemDoneNotice(mListener, t, e, mIndex, mTotal));
        }
    }

    /**
     * Hooker.Callback 的载体。
     *
     * **必须是静态类**：非静态内部类（带 this$0、且外层本身是嵌套类）会让 build-tools 34 的
     * d8 8.2.2 内部 NPE（详见 ScanDialog 里那四个 listener 的注释与最小复现）。
     */
    private static final class ScanCallback implements Hooker.Callback {

        private final Worker mWorker;

        ScanCallback(Worker worker) {
            mWorker = worker;
        }

        @Override
        public void onItemStart(Targets.Target t) {
            mWorker.onItemStarted(t);
        }

        @Override
        public void onItemDone(Targets.Target t, ScanReport.Entry e) {
            mWorker.onItemFinished(t, e);
        }

        @Override
        public void onComplete(int processed, long elapsedMs) {
            Log.i("scan: 逐项回调完成（processed=" + processed + " ms=" + elapsedMs + "）");
        }
    }

    /* ------------------------------------------------------------ 汇总 */

    private static Summary summarize(ScanReport r, long elapsedMs) {
        if (r == null) {
            return new Summary(null, 0, 0, 0, 0, 0, elapsedMs);
        }
        int total = r.entries().size();
        int failed = r.failures().size();
        int optionalMissed = r.optionalMisses().size();
        int disabled = r.count(ScanReport.STATUS_DISABLED);
        int passed = total - failed;
        if (passed < 0) {
            passed = 0;
        }
        return new Summary(r, total, passed, failed, optionalMissed, disabled, elapsedMs);
    }
}
