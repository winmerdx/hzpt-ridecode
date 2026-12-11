/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 按 Targets.TARGETS 逐项反射查找并挂钩，每项结果写进 ScanReport
 * input   : 目标进程的 ClassLoader + 当前 ScanReport
 * output  : 已安装的钩子；ScanReport 里的 FOUND/HOOKED/MISSING/ERROR/SKIPPED + 详情
 *
 * 铁律落实（构建指南 ④ 五条）
 * --------------------------
 *  1 失败即放行   → TargetCallback 里每个分支都 try/catch，异常只记日志、返回 KEEP。
 *  2 绝不伪造对象 → 只有 boolean/int/long/String 四种返回类型允许改写，类型不符直接不动手。
 *  3 跳过对象契约 → 我们不做通配扫描，只按表精确/按名挂钩，不存在命中 hashCode 的风险；
 *                   额外再挡一道：equals/hashCode/toString/clone/finalize 一律拒绝挂钩。
 *  4 去重         → 对 (Method) 做进程内 Set 去重，补扫不会重复挂。
 *  5 观察模式     → 每次命中先打「原值」，再决定改不改。猜错时日志里看得见。
 *
 * v1.1.0 增补（只增不改）：TargetCallback.beforeSkip 把 before 阶段转给 HookImpl，
 * 让 A/B/E 三个「拦住这一步」的钩子能短路 void 方法；其余逻辑与 v1.0.0 一致。
 *
 * v1.5.0 增补：可观察的扫描流
 * --------------------------
 * scan(cl, report, onlyPending, cb) 多了一个回调：**逐项**报告 onItemStart/onItemDone，
 * 每项之间 sleep 60~90ms。这是给 ScanDialog 的「一条一条在过、不刷屏」用的观感节奏；
 * 传 cb=null（Bootstrap 启动期那一轮）时**一秒都不多睡** —— 启动期慢 = 弹窗窗口漂移。
 */
package io.github.winmerdx.ridecode;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class Hooker {

    /** 对象契约方法：即使表里写错也不挂（铁律 3）。 */
    private static final Set<String> FORBIDDEN = Collections.unmodifiableSet(
            new HashSet<String>(java.util.Arrays.asList(
                    "equals", "hashCode", "toString", "clone", "finalize", "getClass", "notify",
                    "notifyAll", "wait")));

    /** 已经挂过的 Method，防重复挂钩（铁律 4）。 */
    private static final Set<String> HOOKED = Collections.synchronizedSet(new HashSet<String>());

    private Hooker() {
    }

    /* ------------------------------------------------------------ 扫描 */

    /**
     * 逐项回调（v1.5.0）。**在调用 scan 的那个线程上同步回调** ——
     * 需要主线程的调用方（ScanRunner）自己负责派发。
     */
    public interface Callback {

        /** 开始处理某一项（UI 用它显示「正在检查 N / M · 当前项名字」）。 */
        void onItemStart(Targets.Target t);

        /** 某一项有结论了（结果模型与日志读的是同一个 Entry）。 */
        void onItemDone(Targets.Target t, ScanReport.Entry e);

        /** 整轮结束。 */
        void onComplete(int processed, long elapsedMs);
    }

    /** 每项之间的观感停顿（只在有回调时生效）。 */
    private static final int PACE_MIN_MS = 60;
    private static final int PACE_MAX_MS = 90;

    /**
     * 跑一轮扫描（无回调，启动期用；不 sleep）。
     *
     * @param onlyPending true = 只重试上一轮 MISSING 的项（补扫用）
     * @return 本轮实际处理的目标项数
     */
    public static int scan(ClassLoader cl, ScanReport report, boolean mainProcess, boolean onlyPending) {
        return scan(cl, report, mainProcess, onlyPending, null);
    }

    /**
     * 跑一轮扫描，逐项回调（v1.5.0）。
     *
     * @param cb null = 不打节奏、不回调（启动期那一轮）；非 null = 每项 60~90ms
     */
    public static int scan(ClassLoader cl, ScanReport report, boolean mainProcess,
                           boolean onlyPending, Callback cb) {
        // v1.5.0：串行化。补扫（+3s/+10s，主线程 Handler）和弹窗的「重新扫描」（daemon 线程）
        // 可能同时想写同一份 ScanReport，两轮交错会把 mEntries 写乱。
        // 锁在 report 上：谁先拿到谁先跑完（带回调的一轮约 1s，补扫最多等这一下，无副作用）。
        if (report == null) {
            return 0;
        }
        synchronized (report) {
            return scanLocked(cl, report, mainProcess, onlyPending, cb);
        }
    }

    private static int scanLocked(ClassLoader cl, ScanReport report, boolean mainProcess,
                                  boolean onlyPending, Callback cb) {
        long startedAt = System.currentTimeMillis();
        Targets.Target[] list = Targets.forProcess(mainProcess);
        int processed = 0;

        for (int i = 0; i < list.length; i++) {
            Targets.Target t = list[i];
            if (onlyPending) {
                // 只重试「还没挂上」的项：已挂钩/已找到的不用再看。
                // 可选未命中（SKIPPED）也要重试 —— 类可能是懒加载的。
                // 刻意关掉的项（DISABLED）永不重试：它本来就不该挂上。
                int st = report.statusOf(t.id);
                if (st == ScanReport.STATUS_HOOKED || st == ScanReport.STATUS_FOUND
                        || st == ScanReport.STATUS_DISABLED) {
                    continue;
                }
            }
            processed++;
            if (cb != null) {
                fireStart(cb, t);
            }
            ScanReport.Entry e;
            try {
                e = hookOne(cl, t, report);
            } catch (Throwable x) {
                // 单项爆炸绝不允许打断整轮（更没有理由影响 App）
                e = entry(t, ScanReport.STATUS_ERROR, "扫描该项时抛异常: " + Log.brief(x),
                        ScanReport.REASON_INTERNAL, null);
            }
            report.put(e);
            Log.i("SCAN: target " + t.id + " => " + e.label()
                    + (e.detail.length() > 0 ? " (" + e.detail + ")" : "")
                    + (e.isFailure() ? " ｜原因: " + e.reasonText() : ""));
            if (cb != null) {
                fireDone(cb, t, e);
                // 只在「还有下一项」时停顿：最后一项之后立刻收尾，用户不会等一个空窗
                if (i < list.length - 1) {
                    pace();
                }
            }
        }

        report.finishScan(startedAt, processed);
        Log.i(report.summaryLine());
        if (cb != null) {
            try {
                cb.onComplete(processed, report.scanMs);
            } catch (Throwable t) {
                Log.w("scan: onComplete 回调异常（已忽略）: " + Log.brief(t));
            }
        }
        return processed;
    }

    /** 本轮目标表里一共有多少项（弹窗在收到第一条回调之前就要显示「/ 7」）。 */
    public static int targetCount(boolean mainProcess) {
        try {
            return Targets.forProcess(mainProcess).length;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void fireStart(Callback cb, Targets.Target t) {
        try {
            cb.onItemStart(t);
        } catch (Throwable x) {
            Log.w("scan: onItemStart 回调异常（已忽略）: " + Log.brief(x));
        }
    }

    private static void fireDone(Callback cb, Targets.Target t, ScanReport.Entry e) {
        try {
            cb.onItemDone(t, e);
        } catch (Throwable x) {
            Log.w("scan: onItemDone 回调异常（已忽略）: " + Log.brief(x));
        }
    }

    /** 每项之间 60~90ms 的观感停顿（被中断就立刻返回，绝不吞 InterruptedException）。 */
    private static void pace() {
        long ms = PACE_MIN_MS + (long) (Math.random() * (PACE_MAX_MS - PACE_MIN_MS + 1));
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
        }
    }

    /** 非主进程：把所有项标成 SKIPPED，让弹窗如实说明「为什么这里没钩子」。 */
    public static void markAllSkipped(ScanReport report, String why) {
        long startedAt = System.currentTimeMillis();
        Targets.Target[] list = Targets.forProcess(false);
        for (int i = 0; i < list.length; i++) {
            Targets.Target t = list[i];
            report.put(new ScanReport.Entry(t.id, t.layer, t.title, t.signature(), t.expectation(),
                    t.optional, !t.optional, ScanReport.STATUS_SKIPPED, why,
                    ScanReport.REASON_SKIPPED, "非主进程，按设计不挂业务钩子"));
        }
        report.finishScan(startedAt, list.length);
    }

    /* ------------------------------------------------------------ 单项 */

    private static ScanReport.Entry hookOne(ClassLoader cl, Targets.Target t, ScanReport report) {
        // 0) 常量关闭的项：不挂钩，也不去解析它的类（弹窗显示 ⚪DISABLED）。
        //    这是本模块的「开关」：改 Targets.ENABLE_* 后重建即生效（v1.5.0 起还有 ModulePrefs
        //    的四个运行时开关，但**常量关闭优先**——它是构建期的取舍，不是用户偏好）。
        if (!t.enabled) {
            return entry(t, ScanReport.STATUS_DISABLED, "Targets 里 enabled=false",
                    ScanReport.REASON_DISABLED, "本次构建刻意关闭，不是故障");
        }
        Class<?> cls = null;
        String usedClass = null;
        String[] candidates = Targets.candidateClassNames(t, report == null ? -1 : report.appVersionCode);
        for (int i = 0; i < candidates.length; i++) {
            try {
                Class<?> c = findClass(candidates[i], cl);
                if (c != null) {
                    cls = c;
                    usedClass = candidates[i];
                    break;
                }
            } catch (Throwable x) {
                return entry(t, ScanReport.STATUS_ERROR, "类加载异常: " + Log.brief(x),
                        ScanReport.REASON_INTERNAL, "反射加载类时抛异常，请附日志反馈");
            }
        }
        if (cls == null) {
            return entry(t, ScanReport.STATUS_MISSING, shortClass(t.className),
                    ScanReport.REASON_CLASS_MISSING,
                    "App 可能已更新（当前 " + appVersion(report) + "，适配 " + adaptation(report)
                            + "），已试候选 " + join(candidates) + "；请把版本号反馈给作者");
        }
        if (FORBIDDEN.contains(t.methodName)) {
            return entry(t, ScanReport.STATUS_ERROR, "拒绝挂钩对象契约方法",
                    ScanReport.REASON_INTERNAL, "目标表填错了（对象契约方法不允许挂钩）");
        }

        Method[] methods;
        // v1.0.2：参数类型也可能被自愈改写（3.5.13 的 ib.z → hb.x），所以按「有效参数」解析
        String[] effectiveParams = Targets.effectiveParamTypes(
                t, report == null ? -1 : report.appVersionCode);
        try {
            methods = resolveMethods(cls, t, cl, effectiveParams);
        } catch (Throwable x) {
            return entry(t, ScanReport.STATUS_ERROR, "解析方法异常: " + Log.brief(x),
                    ScanReport.REASON_INTERNAL, "反射解析方法时抛异常，请附日志反馈");
        }
        if (methods.length == 0) {
            // 签名不匹配：把**我们期望的签名**写进 detail，用户一眼能反馈给作者
            return entry(t, ScanReport.STATUS_MISSING, "期望 " + t.shortSignature(),
                    t.optional ? ScanReport.REASON_OPTIONAL_MISS : ScanReport.REASON_METHOD_MISSING,
                    t.optional
                            ? "可选目标，按设计可以缺（不影响使用）"
                            : "App 可能已更新（当前 " + appVersion(report)
                            + "）；若该页尚未进入过，重启 App 再试");
        }

        int hooked = 0;
        String lastError = null;
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            String key = key(m);
            if (HOOKED.contains(key)) {
                hooked++;                       // 上一轮已挂，算成功但不重复挂
                continue;
            }
            try {
                int n = HookApi.hookMethod(m, new TargetCallback(t, m));
                if (n > 0) {
                    HOOKED.add(key);
                    hooked += n;
                }
            } catch (Throwable x) {
                lastError = Log.brief(x);
                Log.e("SCAN: 挂钩失败 " + signature(m), x);
            }
        }

        if (hooked == 0) {
            return entry(t, ScanReport.STATUS_ERROR,
                    "框架拒绝: " + (lastError == null ? "未知原因" : lastError),
                    ScanReport.REASON_HOOK_FAILED,
                    "框架侧拒绝挂钩（方法可能被内联/无法 deoptimize），重启 App 再试；仍失败请附日志");
        }
        String detail = methods.length == 1
                ? signature(methods[0])
                : (methods.length + " 个重载");
        if (usedClass != null && !usedClass.equals(t.className)) {
            // 走的是版本表 / 别名：日志里要看得见「实际命中哪个名字」，排障时不用再猜。
            detail = detail + " 〔候选 " + usedClass + "〕";
        }
        return entry(t, ScanReport.STATUS_HOOKED, detail, ScanReport.REASON_OK, null);
    }

    private static ScanReport.Entry entry(Targets.Target t, int status, String detail,
                                          int reason, String advice) {
        return new ScanReport.Entry(t.id, t.layer, t.title, t.signature(), t.expectation(),
                t.optional, !t.optional, status, detail, reason, advice);
    }

    /** 目标 App 版本（「App 可能已更新」这条建议里要带上具体版本号，用户才能反馈）。 */
    private static String appVersion(ScanReport report) {
        if (report == null || report.appVersionName == null || report.appVersionName.length() == 0) {
            return "?";
        }
        return report.appVersionName + "/" + report.appVersionCode;
    }

    /** 这一版的适配状态（表精确命中 / 未适配但别名兜底 / 未知）。 */
    private static String adaptation(ScanReport report) {
        return TargetTable.label(report == null ? -1 : report.appVersionCode);
    }

    /** "lb.j,mb.j" —— 失败时把试过的候选都写出来，用户反馈一次就够。 */
    private static String join(String[] names) {
        if (names == null || names.length == 0) {
            return "（无）";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(names[i]);
        }
        return sb.toString();
    }

    private static String shortClass(String className) {
        if (className == null) {
            return "?";
        }
        int dot = className.lastIndexOf('.');
        return dot < 0 ? className : className.substring(dot + 1);
    }

    private static String key(Method m) {
        return m.getDeclaringClass().getName() + "#" + m.getName()
                + "#" + signature(m);
    }

    /* ------------------------------------------------------------ 反射工具 */

    /** Class.forName 不初始化、不抛异常。 */
    public static Class<?> findClass(String name, ClassLoader cl) {
        if (name == null) {
            return null;
        }
        try {
            return Class.forName(name, false,
                    cl != null ? cl : Hooker.class.getClassLoader());
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 按目标表定位方法。
     *  paramTypes == null → 所有同名重载
     *  length == 0        → 精确零参
     *  否则               → 精确签名；若失败且只有一个同名方法，就用它并记一笔
     */
    private static Method[] resolveMethods(Class<?> cls, Targets.Target t, ClassLoader cl,
                                           String[] paramTypes) {
        if (paramTypes == null) {
            return byName(cls, t.methodName);
        }
        Class<?>[] types = resolveTypes(paramTypes, cl);
        if (types != null) {
            try {
                Method m = cls.getDeclaredMethod(t.methodName, types);
                return new Method[]{m};
            } catch (Throwable ignored) {
            }
        }
        Method[] same = byName(cls, t.methodName);
        if (same.length == 1) {
            Log.w("SCAN: 目标 " + t.id + " 签名不符，采用唯一同名重载 " + signature(same[0]));
            return same;
        }
        return new Method[0];
    }

    private static Method[] byName(Class<?> cls, String name) {
        Method[] all = cls.getDeclaredMethods();
        java.util.ArrayList<Method> out = new java.util.ArrayList<Method>();
        for (int i = 0; i < all.length; i++) {
            if (all[i].getName().equals(name)) {
                out.add(all[i]);
            }
        }
        return out.toArray(new Method[0]);
    }

    /** 字符串类型名 → Class。基本类型走表，其余 Class.forName。任一失败即整体失败（返回 null）。 */
    private static Class<?>[] resolveTypes(String[] names, ClassLoader cl) {
        Class<?>[] out = new Class<?>[names.length];
        for (int i = 0; i < names.length; i++) {
            Class<?> c = primitive(names[i]);
            if (c == null) {
                c = findClass(names[i], cl);
                if (c == null) {
                    try {
                        c = Class.forName(names[i], false, Hooker.class.getClassLoader());
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (c == null) {
                Log.w("SCAN: 无法解析参数类型: " + names[i]);
                return null;
            }
            out[i] = c;
        }
        return out;
    }

    private static Class<?> primitive(String name) {
        if (name == null) {
            return null;
        }
        if ("boolean".equals(name)) {
            return boolean.class;
        }
        if ("byte".equals(name)) {
            return byte.class;
        }
        if ("char".equals(name)) {
            return char.class;
        }
        if ("short".equals(name)) {
            return short.class;
        }
        if ("int".equals(name)) {
            return int.class;
        }
        if ("long".equals(name)) {
            return long.class;
        }
        if ("float".equals(name)) {
            return float.class;
        }
        if ("double".equals(name)) {
            return double.class;
        }
        if ("void".equals(name)) {
            return void.class;
        }
        return null;
    }

    /** 人类可读签名：com.x.Y#a(java.lang.String,int) */
    public static String signature(Method m) {
        if (m == null) {
            return "?";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(m.getDeclaringClass().getName()).append('#').append(m.getName()).append('(');
        Class<?>[] ps = m.getParameterTypes();
        for (int i = 0; i < ps.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(ps[i].getName());
        }
        sb.append(')');
        if (!Modifier.isPublic(m.getModifiers())) {
            sb.append(" [non-public]");
        }
        return sb.toString();
    }

    /* ------------------------------------------------------------ 钩子体 */

    /**
     * 目标表的执行体。
     *
     * 顺序刻意是「先打日志、再判断要不要改值」：
     * 猜错时日志里能看到原值，而不是静默失效（铁律 5）。
     */
    static final class TargetCallback extends HookApi.Callback {

        private static final int LOG_FIRST_HITS = 5;
        private static final int LOG_EVERY = 200;

        private final Targets.Target mTarget;
        private final Method mMethod;
        private final java.util.concurrent.atomic.AtomicInteger mHits =
                new java.util.concurrent.atomic.AtomicInteger(0);

        /** 类型不符只报一次，避免每次调用刷屏。 */
        private volatile boolean mTypeWarned;

        TargetCallback(Targets.Target target, Method method) {
            mTarget = target;
            mMethod = method;
        }

        /**
         * 业务钩子（A/B/E）：原方法执行前的短路判定，实现全在 HookImpl。
         *
         * 放在这里而不是各 Target 里，是因为「一个 Callback 实例对应一个 Method」这件事
         * 只有 Hooker 知道；HookImpl 只需要 (target, method, thisObject, args) 四个入参。
         * 任何异常都由 HookImpl 内部吞掉并返回 false（放行）。
         */
        @Override
        public boolean beforeSkip(Object thisObject, Object[] args) {
            if (mTarget.kind == Targets.KIND_MODE) {
                return false;                     // 观察/强制返回值：不需要短路
            }
            try {
                return HookImpl.beforeSkip(mTarget, mMethod, thisObject, args);
            } catch (Throwable t) {
                Log.w(mTarget.layer + ": 短路判定异常已放行 {id=" + mTarget.id + "}: "
                        + Log.brief(t));
                return false;
            }
        }

        @Override
        public Object after(Object thisObject, Object[] args, Object result) {
            // 业务短路钩子（A/B/E）只在 before 阶段做事：legacy 侧短路后仍会进 after，
            // 这里直接放行，避免同一命中打两行日志。
            if (mTarget.kind != Targets.KIND_MODE) {
                return HookApi.KEEP;
            }
            int hit = mHits.incrementAndGet();
            try {
                if (hit <= LOG_FIRST_HITS || hit % LOG_EVERY == 0) {
                    Log.i(mTarget.layer + ": hit " + mTarget.id + " " + signature(mMethod)
                            + " -> " + Log.brief(result) + " (第 " + hit + " 次)");
                }
                return decide(result);
            } catch (Throwable t) {
                Log.w(mTarget.layer + ": 回调异常已放行 {id=" + mTarget.id + "}: " + Log.brief(t));
                return HookApi.KEEP;
            }
        }

        /** 按 mode 决定新返回值；一切不确定的情况都返回 KEEP（放行）。 */
        private Object decide(Object original) {
            switch (mTarget.mode) {
                case Targets.MODE_FORCE_TRUE:
                    return booleanOrKeep(true);
                case Targets.MODE_FORCE_FALSE:
                    return booleanOrKeep(false);
                case Targets.MODE_FORCE_INT:
                    return numberOrKeep();
                case Targets.MODE_FORCE_STRING:
                    return stringOrKeep();
                case Targets.MODE_OBSERVE:
                default:
                    return HookApi.KEEP;
            }
        }

        private Object booleanOrKeep(boolean value) {
            Class<?> rt = mMethod.getReturnType();
            if (rt == boolean.class || rt == Boolean.class) {
                return Boolean.valueOf(value);
            }
            warnTypeOnce("需要 boolean 返回值，实际 " + rt.getName());
            return HookApi.KEEP;
        }

        private Object numberOrKeep() {
            Class<?> rt = mMethod.getReturnType();
            int v = mTarget.intValue;
            if (rt == int.class || rt == Integer.class) {
                return Integer.valueOf(v);
            }
            if (rt == long.class || rt == Long.class) {
                return Long.valueOf(v);
            }
            warnTypeOnce("需要 int/long 返回值，实际 " + rt.getName());
            return HookApi.KEEP;
        }

        private Object stringOrKeep() {
            Class<?> rt = mMethod.getReturnType();
            if (rt == String.class) {
                return mTarget.strValue;
            }
            warnTypeOnce("需要 String 返回值，实际 " + rt.getName());
            return HookApi.KEEP;
        }

        private void warnTypeOnce(String why) {
            if (mTypeWarned) {
                return;
            }
            mTypeWarned = true;
            Log.e(mTarget.layer + ": 目标 " + mTarget.id + " 的改写被拒（" + why + "），已改为纯观察："
                    + signature(mMethod));
        }
    }
}
