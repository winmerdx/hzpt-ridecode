/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : v1.3.0 观测层（TRACE）。把「闲置后冷启动 → 回首页」的**真实出口**抓出来。
 *           本层只做一件事：记录事实。不拦截、不短路、不改任何返回值、不伪造对象。
 * input   : Targets.TRACE_POINTS（目标表里的追踪点清单）+ 目标进程的 ClassLoader
 * output  : 统一前缀 `TRACE:` 的日志行（带全局序号 AtomicInteger），同时进 logcat 与框架日志；
 *           ScanReport 里一节「追踪点 n/m 就位」（只显示，不参与「模块是否生效」判定）
 *
 * 为什么这一版必须是「观测版」
 * ---------------------------
 * v1.1.x / v1.2.0 的真机日志（当时的形态，还带着后来删除的 C/D/E/F 实验层）证明：
 * 注入与全部挂钩**都成功**（`scan: processed=10 hooked=5 missingRequired=0 disabled=4`、
 * `T1-C 5/5 可解析`），但整份 3.4 MB 日志里 `T1-A:` / `observed` / `session refresh`
 * **一条都没有** —— 说明 `onEventMainThread(ib.z)` 与 `onError(Req)` 这两条路**从来没被走到**。
 * 也就是说：1006 假设不是这条路径（或不是唯一路径）。在抓到真实出口之前再加任何
 * 「修复性」代码都只是继续猜。所以本层存在的意义就是**先取证**。
 *
 * 纪律（和业务钩子同源，一条都不能破）
 * ------------------------------------
 * 1 失败即放行：install / before / after / onThrow 每个入口自己 try/catch，
 *   任何异常只记一行 WARN，绝不影响目标 App。
 * 2 绝不改返回值：本类**没有** beforeSkip 实现（父类默认返回 false），after 永远返回
 *   HookApi.KEEP。对 `Activity#finish()` 只做 before 观察 —— 这一版不允许拦 finish。
 * 3 找不到就记 MISSING 继续：某个追踪点解析失败只让那一项标 MISSING，后面照挂。
 * 4 防刷屏：首次命中打**完整签名**，之后只打一行简写；热点（栈点）前 10 次 + 每 10 次，
 *   普通点前 20 次 + 每 20 次。**错误/异常每次都打**（不受节流影响）。
 *   v1.4.0 把节流分成了三档（`Targets.TR_FIRST_ONLY` / `TR_ALWAYS` / 默认）：
 *     · `T.act.onCreate/onResume/onStart/onStop` → 只打首次（一次性事实，重复打印只是噪音）；
 *     · `T.sys.finish` / `T.home.C0` / `T.sdk.checkToken` → 每次必打（真凶级，漏一次就断证据链）；
 *     · 其余点仍按上面的 10/20 节流。`THROW` 一如既往每次都打。
 * 5 栈只留业务帧：只打印 com.dtchuxing. / com.hzpt. / cn.yimatong. 开头的帧，最多 12 帧，
 *   并跳过本模块自己的机器帧（Trace/HookApi/Hooker）—— 否则栈顶永远是反射调用。
 * 6 敏感值脱敏：token 只打尾部 4 位（`***abcd(len=32)`）；Intent extras 只打 key + 类型，
 *   不打值。
 */
package io.github.winmerdx.ridecode;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

public final class Trace {

    /** 全局发生顺序号：所有追踪行共用，方便把「谁先谁后」对齐。 */
    private static final AtomicInteger SEQ = new AtomicInteger(0);

    /** Trace 类被加载的时刻：所有 `t=+Nms` 都以它为 0 点（进程内相对时间）。 */
    private static final long START_NS = System.nanoTime();

    /** 栈最多打多少帧（需求：≥12 帧）。 */
    private static final int MAX_FRAMES = 12;

    /** 栈点节流：前 N 次 + 每 M 次（栈块大，比普通行更谨慎）。 */
    private static final int STACK_FIRST_HITS = 10;
    private static final int STACK_EVERY = 10;

    /** 普通点节流：前 N 次 + 每 M 次。 */
    private static final int PLAIN_FIRST_HITS = 20;
    private static final int PLAIN_EVERY = 20;

    /** extras 最多列多少个 key（防止某个 Bundle 塞了 200 个键把日志刷爆）。 */
    private static final int MAX_EXTRA_KEYS = 20;

    /** 栈里允许出现的包前缀（其余一律过滤）。 */
    private static final String[] STACK_PREFIXES = {
            "com.dtchuxing.", "com.hzpt.", "cn.yimatong.",
    };

    private static volatile ClassLoader sClassLoader;

    private Trace() {
    }

    /* ============================================================ 安装 */

    /**
     * 挂上全部追踪点。**永不抛**：每一项单独 try/catch，失败只降级为 MISSING/ERROR。
     *
     * @param cl 目标进程的 ClassLoader（业务类只在这个 loader 里可见）
     */
    static void install(ClassLoader cl) {
        if (!Targets.ENABLE_TRACE) {
            Log.i("TRACE: 观测层已关闭（Targets.ENABLE_TRACE=false），本次不挂追踪点");
            return;
        }
        sClassLoader = cl;
        Targets.TracePoint[] points = Targets.TRACE_POINTS;
        ScanReport report = ScanReport.get();
        int total = points.length;
        int hooked = 0;
        int missing = 0;
        int error = 0;

        Log.i("TRACE: 观测层开始安装 —— 共 " + total + " 个追踪点（只观察，不改任何返回值）");

        for (int i = 0; i < total; i++) {
            Targets.TracePoint p = points[i];
            try {
                Class<?> cls = null;
                try {
                    cls = Class.forName(p.className, false, cl);
                } catch (Throwable notFound) {
                    cls = null;
                }
                if (cls == null) {
                    missing++;
                    note(report, p, ScanReport.STATUS_MISSING, "类不存在（App 可能已更新）");
                    Log.w("TRACE: install " + p.id + " => MISSING 类不存在: " + p.className);
                    continue;
                }

                Method m = findMethod(cls, p);
                if (m == null) {
                    missing++;
                    note(report, p, ScanReport.STATUS_MISSING, "方法不存在: " + p.methodName);
                    Log.w("TRACE: install " + p.id + " => MISSING 方法不存在: "
                            + p.className + "#" + p.methodName + signatureOfParamNames(p));
                    continue;
                }

                int n = HookApi.hookMethod(m, new TraceHook(p, m));
                if (n <= 0) {
                    error++;
                    note(report, p, ScanReport.STATUS_ERROR, "框架拒绝挂钩（返回 0）");
                    Log.e("TRACE: install " + p.id + " => ERROR 框架拒绝挂钩: " + sig(m));
                    continue;
                }
                hooked++;
                String declaredIn = m.getDeclaringClass().getName();
                note(report, p, ScanReport.STATUS_HOOKED, sig(m)
                        + (declaredIn.equals(p.className) ? "" : "（声明于 " + declaredIn + "）"));
                Log.i("TRACE: install " + p.id + " => ok " + sig(m)
                        + (declaredIn.equals(p.className) ? "" : "（声明于 " + declaredIn + "）"));
            } catch (Throwable t) {
                error++;
                note(report, p, ScanReport.STATUS_ERROR, Log.brief(t));
                Log.e("TRACE: install " + p.id + " => ERROR " + Log.brief(t), t);
            }
        }

        // 启动期一行总账：这一行就能判断「观测层到底有没有装起来」。
        Log.i("TRACE: 观测点就绪 " + hooked + "/" + total
                + "（MISSING=" + missing + " ERROR=" + error + "）");
        if (missing > 0) {
            Log.w("TRACE: 有 " + missing + " 个追踪点没找到 —— 按纪律只记 MISSING 继续，"
                    + "不影响其它追踪点与 A/B 业务层（App 小改版后属预期）");
        }
    }

    /** 把追踪点的结果写进 ScanReport 的独立一节（不影响「模块是否生效」判定）。 */
    private static void note(ScanReport report, Targets.TracePoint p, int status, String detail) {
        if (report == null) {
            return;
        }
        try {
            report.putTraceCheck(new ScanReport.Entry(p.id, Targets.LAYER_TRACE, p.title,
                    p.className + "#" + p.methodName + signatureOfParamNames(p), "→ 仅记录",
                    p.optional, false, status, detail));
        } catch (Throwable ignored) {
            // 报告写不进去也绝不影响挂钩
        }
    }

    /* ============================================================ 反射 */

    /**
     * 找方法：先本类，再**沿父类链**找（`onStop()` 声明在 BaseMvpActivity 上，
     * 不在 CarYardsActivity 里；`getDeclaredMethod` 只看本类，不查父类）。
     *
     * 沿父类找到的方法会挂在整个进程的所有子类上，所以调用方必须在钩子体里
     * 用 instance 过滤（TR_ONLY_INSTANCE / TR_PKG_PREFIX）把「别的 Activity」挡掉。
     */
    private static Method findMethod(Class<?> cls, Targets.TracePoint p) {
        Class<?>[] types;
        try {
            types = resolveTypes(p.paramTypes);
        } catch (Throwable t) {
            types = null;
        }
        Class<?> c = cls;
        int guard = 0;
        while (c != null && c != Object.class && guard++ < 16) {
            try {
                if (types != null) {
                    return c.getDeclaredMethod(p.methodName, types);
                }
                Method[] all = c.getDeclaredMethods();
                for (int i = 0; i < all.length; i++) {
                    if (all[i].getName().equals(p.methodName)) {
                        return all[i];
                    }
                }
            } catch (Throwable ignored) {
                // 本类没有 → 继续往上找
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Class<?>[] resolveTypes(String[] names) {
        if (names == null) {
            return null;
        }
        Class<?>[] out = new Class<?>[names.length];
        for (int i = 0; i < names.length; i++) {
            Class<?> c = primitive(names[i]);
            if (c == null) {
                try {
                    c = Class.forName(names[i], false, sClassLoader);
                } catch (Throwable ignored) {
                    c = null;
                }
            }
            if (c == null) {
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
        if ("int".equals(name)) {
            return int.class;
        }
        if ("long".equals(name)) {
            return long.class;
        }
        if ("short".equals(name)) {
            return short.class;
        }
        if ("byte".equals(name)) {
            return byte.class;
        }
        if ("char".equals(name)) {
            return char.class;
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

    private static String signatureOfParamNames(Targets.TracePoint p) {
        if (p.paramTypes == null) {
            return "(*)";
        }
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < p.paramTypes.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(p.paramTypes[i]);
        }
        return sb.append(')').toString();
    }

    static String sig(Method m) {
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
        return sb.append(')').toString();
    }

    /* ============================================================ 钩子体 */

    /**
     * 唯一一个追踪钩子体：行为完全由 Targets.TracePoint 的 flags 决定。
     *
     * 刻意**不**实现 beforeSkip（父类默认 false）—— 本层没有「短路」这个概念；
     * after 永远返回 KEEP。这两条合起来就是「本层绝不改行为」的机器化保证。
     */
    static final class TraceHook extends HookApi.Callback {

        private final Targets.TracePoint mP;
        private final Method mMethod;

        /** 该追踪点命中次数（首次打完整签名，之后简写）。 */
        private final AtomicInteger mHits = new AtomicInteger(0);

        TraceHook(Targets.TracePoint point, Method method) {
            mP = point;
            mMethod = method;
        }

        @Override
        public void before(Object thisObject, Object[] args) {
            try {
                if (!accept(thisObject)) {
                    return;
                }
                int seq = SEQ.incrementAndGet();
                pushEnter();
                int hit = mHits.incrementAndGet();
                if (!shouldPrint(hit)) {
                    return;
                }
                if (hit == 1) {
                    line(seq, mP.id + " => " + sig(mMethod) + " ENTER" + clock());
                } else {
                    line(seq, mP.id + " ENTER (第 " + hit + " 次)" + clock());
                }
                if ((mP.flags & Targets.TR_INTENT) != 0) {
                    logIntent(seq, thisObject, args);
                }
                if ((mP.flags & Targets.TR_ARGS) != 0) {
                    logArgs(seq, args);
                }
                if ((mP.flags & Targets.TR_TOKEN) != 0) {
                    logTokens(seq, args);
                }
                if ((mP.flags & Targets.TR_STACK) != 0) {
                    logStack(seq);
                }
            } catch (Throwable t) {
                // 追踪失败绝不影响目标 App（纪律 1）—— 但异常本身**每次都打**（纪律 4）
                Log.w("TRACE: " + mP.id + " before 失败（已放行）: " + Log.brief(t));
            }
        }

        @Override
        public Object after(Object thisObject, Object[] args, Object result) {
            boolean accepted;
            try {
                accepted = accept(thisObject);
            } catch (Throwable t) {
                accepted = false;
            }
            if (!accepted) {
                return HookApi.KEEP;             // before 里没参与记录，这里也不动计时栈
            }
            try {
                // 刚刚抛过异常的同一次调用：THROW 行已经打过了，这里不再补一条 EXIT（避免误导）
                boolean threw = Boolean.TRUE.equals(THREW.get());
                THREW.remove();
                if (threw) {
                    return HookApi.KEEP;
                }
                int hit = mHits.get();
                if (shouldPrint(hit)) {
                    int seq = SEQ.incrementAndGet();
                    String tail = " EXIT" + clock() + elapsed();
                    if ((mP.flags & Targets.TR_RET) != 0) {
                        line(seq, mP.id + " RETURN " + Log.brief(result) + tail);
                    } else {
                        line(seq, mP.id + tail);
                    }
                }
            } catch (Throwable t) {
                Log.w("TRACE: " + mP.id + " after 失败（已放行）: " + Log.brief(t));
            } finally {
                popEnter();
            }
            return HookApi.KEEP;                 // 永不改写返回值（纪律 2）
        }

        @Override
        public void onThrow(Object thisObject, Object[] args, Throwable thrown) {
            try {
                if (!accept(thisObject)) {
                    return;
                }
                THREW.set(Boolean.TRUE);
                int seq = SEQ.incrementAndGet();
                // 异常每次都打，不受节流影响（纪律 4）
                line(seq, mP.id + " THROW " + Log.brief(thrown) + elapsed());
            } catch (Throwable t) {
                Log.w("TRACE: " + mP.id + " onThrow 失败（已放行）: " + Log.brief(t));
            }
        }

        /* -------------------------------------------------- 过滤 */

        /**
         * instance 过滤。三条规则：
         *   TR_ONLY_INSTANCE → 调用者类名**必须等于** className（沿父类链挂钩时必须靠它兜住）
         *   TR_PKG_PREFIX    → 调用者类名**必须以 filterPrefix 开头**（框架类 Activity#finish 用）
         *   都没有           → 全部记录（方法本身只属于目标类，如 mb.h#C0 是静态方法）
         */
        private boolean accept(Object self) {
            int f = mP.flags;
            if ((f & Targets.TR_ONLY_INSTANCE) != 0) {
                return self != null && mP.className.equals(self.getClass().getName());
            }
            if ((f & Targets.TR_PKG_PREFIX) != 0) {
                if (self == null) {
                    return false;                // 静态方法不该带这个标记，防御一下
                }
                String n = self.getClass().getName();
                String prefix = mP.filterPrefix == null ? "com.dtchuxing." : mP.filterPrefix;
                return n.startsWith(prefix);
            }
            return true;
        }

        private boolean shouldPrint(int hit) {
            int f = mP.flags;
            // v1.4.0：两种极值，优先于下面按「栈点/普通点」的节流
            if ((f & Targets.TR_FIRST_ONLY) != 0) {
                return hit <= 1;                 // 一次性事实：只打首次
            }
            if ((f & Targets.TR_ALWAYS) != 0) {
                return true;                     // 真凶级：一次都不能漏
            }
            boolean stacky = (f & Targets.TR_STACK) != 0;
            int first = stacky ? STACK_FIRST_HITS : PLAIN_FIRST_HITS;
            int every = stacky ? STACK_EVERY : PLAIN_EVERY;
            return hit <= first || (every > 0 && hit % every == 0);
        }

        /* -------------------------------------------------- 内容 */

        private void logIntent(int seq, Object self, Object[] args) {
            Intent intent = null;
            try {
                if (self instanceof Activity) {
                    intent = ((Activity) self).getIntent();
                } else if (args != null && args.length > 0 && args[0] instanceof Intent) {
                    intent = (Intent) args[0];
                }
            } catch (Throwable t) {
                line(seq, mP.id + " intent 读取失败: " + Log.brief(t));
                return;
            }
            if (intent == null) {
                line(seq, mP.id + " intent=null（没有 Intent 或读不到）");
                return;
            }
            String action = intent.getAction();
            String comp;
            try {
                comp = intent.getComponent() == null
                        ? "null" : intent.getComponent().flattenToShortString();
            } catch (Throwable t) {
                comp = "?";
            }
            String data;
            try {
                data = intent.getData() == null ? "null" : String.valueOf(intent.getData());
            } catch (Throwable t) {
                data = "?";
            }
            int flags;
            try {
                flags = intent.getFlags();
            } catch (Throwable t) {
                flags = 0;
            }
            line(seq, mP.id + " intent action=" + action
                    + " comp=" + comp
                    + " data=" + data
                    + " flags=0x" + Integer.toHexString(flags));

            // extras 只打 key + 类型（不打值：避免把 token/手机号之类写进日志）
            Bundle extras = null;
            try {
                extras = intent.getExtras();
            } catch (Throwable t) {
                extras = null;
            }
            if (extras == null) {
                line(seq, mP.id + " intent extras=null");
                return;
            }
            StringBuilder sb = new StringBuilder();
            int n = 0;
            try {
                for (java.util.Iterator<String> it = extras.keySet().iterator(); it.hasNext(); ) {
                    String k = it.next();
                    if (n >= MAX_EXTRA_KEYS) {
                        sb.append(", …");
                        break;
                    }
                    String type;
                    try {
                        Object v = extras.get(k);
                        type = v == null ? "null" : v.getClass().getSimpleName();
                    } catch (Throwable t) {
                        type = "?";
                    }
                    if (n > 0) {
                        sb.append(", ");
                    }
                    sb.append(k).append(':').append(type);
                    n++;
                }
            } catch (Throwable t) {
                sb.append("（枚举 key 失败: ").append(Log.brief(t)).append('）');
            }
            line(seq, mP.id + " intent extras(" + n + ")=[" + sb + "]");
        }

        private void logArgs(int seq, Object[] args) {
            if (args == null) {
                line(seq, mP.id + " args=null");
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < args.length; i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(argText(args[i]));
            }
            line(seq, mP.id + " args(" + args.length + ")=[" + sb + "]");
        }

        /**
         * token 脱敏：只打尾部 4 位 + 长度。
         *
         * 覆盖两种入参形态：
         *   - String（`c.a#a(String)Z` —— 1006 的判定点）
         *   - InitParams 之类对象（`OneCard#init(InitParams, OnInitListener)` → 读 token 字段）
         */
        private void logTokens(int seq, Object[] args) {
            if (args == null || args.length == 0) {
                line(seq, mP.id + " token=?（无入参）");
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < args.length; i++) {
                Object a = args[i];
                if (a == null) {
                    continue;
                }
                if (a instanceof String) {
                    if (sb.length() > 0) {
                        sb.append(", ");
                    }
                    sb.append("arg").append(i).append('=').append(mask((String) a));
                    continue;
                }
                String t = tokenFieldOf(a);
                if (t != null) {
                    if (sb.length() > 0) {
                        sb.append(", ");
                    }
                    sb.append('[').append(a.getClass().getSimpleName()).append("].token=")
                            .append(mask(t));
                }
            }
            if (sb.length() == 0) {
                sb.append("（入参里没有 String/token 字段）");
            }
            line(seq, mP.id + " token " + sb);
        }

        /** 从对象里按名字读 token 字段：先精确 `token`，再任意名字含 token 的 String 字段。 */
        private String tokenFieldOf(Object o) {
            Class<?> c = o.getClass();
            try {
                Field f = c.getDeclaredField("token");
                f.setAccessible(true);
                Object v = f.get(o);
                if (v instanceof String) {
                    return (String) v;
                }
            } catch (Throwable ignored) {
            }
            try {
                Field[] fs = c.getDeclaredFields();
                for (int i = 0; i < fs.length; i++) {
                    if (fs[i].getType() != String.class) {
                        continue;
                    }
                    String n = fs[i].getName();
                    if (n != null && n.toLowerCase(java.util.Locale.US).indexOf("token") >= 0) {
                        fs[i].setAccessible(true);
                        Object v = fs[i].get(o);
                        if (v instanceof String) {
                            return (String) v;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        /**
         * 打印调用栈。这是本版最关键的能力：`mb.h#C0()` 与 `Activity#finish()` 的栈
         * 直接指出「谁把码页送回首页」。
         *
         * 只保留 com.dtchuxing. / com.hzpt. / cn.yimatong. 开头的帧（其余是系统/反射噪音），
         * 最多 12 帧；行首带同一个序号，方便把整块栈捞出来。
         */
        private void logStack(int seq) {
            StackTraceElement[] frames;
            try {
                frames = new Throwable().getStackTrace();
            } catch (Throwable t) {
                line(seq, mP.id + " stack=?（取栈失败: " + Log.brief(t) + "）");
                return;
            }
            int printed = 0;
            boolean skippingHead = true;
            for (int i = 0; i < frames.length && printed < MAX_FRAMES; i++) {
                StackTraceElement e = frames[i];
                String cn = e.getClassName() == null ? "" : e.getClassName();
                if (skippingHead) {
                    // 跳过栈顶的反射/本模块机器帧，否则前几帧永远是 java.lang.reflect.*
                    if (isMachinery(cn)) {
                        continue;
                    }
                    skippingHead = false;
                }
                if (!allowedFrame(cn)) {
                    continue;
                }
                printed++;
                line(seq, mP.id + "   at " + cn + "#" + e.getMethodName()
                        + "(" + (e.getFileName() == null ? "?" : e.getFileName())
                        + ":" + e.getLineNumber() + ")");
            }
            if (printed == 0) {
                line(seq, mP.id + " stack=（没有业务帧：可能是线程池/系统回调进来）");
            } else if (printed >= MAX_FRAMES) {
                line(seq, mP.id + " stack=（已截断到 " + MAX_FRAMES + " 帧）");
            }
        }

        private boolean isMachinery(String className) {
            return className.startsWith("io.github.winmerdx.ridecode.Trace")
                    || className.startsWith("io.github.winmerdx.ridecode.HookApi")
                    || className.startsWith("io.github.winmerdx.ridecode.Hooker")
                    || className.startsWith("java.lang.reflect.")
                    || className.startsWith("de.robv.")
                    || className.startsWith("io.github.libxposed.")
                    || className.startsWith("LSPosed")
                    || className.equals("android.os.Handler")
                    || className.equals("android.os.Looper")
                    || className.equals("android.app.ActivityThread");
        }

        private boolean allowedFrame(String className) {
            for (int i = 0; i < STACK_PREFIXES.length; i++) {
                if (className.startsWith(STACK_PREFIXES[i])) {
                    return true;
                }
            }
            return false;
        }
    }

    /* ============================================================ 工具 */

    /**
     * v1.4.0：业务层「阻断」发生时补一条 TRACE 行，格式与追踪行完全一致（共用同一个全局序号）。
     *
     * 用在 T1-G：`TRACE: #000123 T.bg.restart suppressed top=CarYardsActivity t=+...ms`
     * —— 这样「G 到底有没有拦、拦的时候栈顶是谁」和别的追踪事实能按同一时间轴对齐，
     * 不需要在两种日志格式之间换算。
     */
    static void suppressed(String pointId, String detail) {
        try {
            int seq = SEQ.incrementAndGet();
            String tail = (detail == null || detail.length() == 0) ? "" : (" " + detail);
            line(seq, pointId + " suppressed" + tail + clock());
        } catch (Throwable t) {
            Log.w("TRACE: 记录阻断行失败（已忽略）: " + Log.brief(t));
        }
    }

    /** 统一行格式：`TRACE: #<7位序号> <正文>`。 */
    private static void line(int seq, String body) {
        Log.i("TRACE: #" + pad(seq) + " " + body);
    }

    private static String pad(int seq) {
        String s = String.valueOf(seq);
        StringBuilder sb = new StringBuilder();
        for (int i = s.length(); i < 6; i++) {
            sb.append('0');
        }
        return sb.append(s).toString();
    }

    /** 进程内相对时间（毫秒），便于和 logcat 时间戳对齐。 */
    private static String clock() {
        long ms = (System.nanoTime() - START_NS) / 1000000L;
        return " t=+" + ms + "ms";
    }

    /**
     * 本次调用耗时（before → after）。
     *
     * 用**线程级栈**而不是单个变量：`OneCard#init` 内部会调 `c.a#a(String)`，
     * 嵌套调用若共用一个槽位，外层耗时就会被内层覆盖（算成 0ms）。
     */
    private static String elapsed() {
        try {
            java.util.ArrayList<long[]> st = ENTERS.get();
            if (st == null || st.isEmpty()) {
                return "";
            }
            long start = st.get(st.size() - 1)[0];
            long ms = (System.nanoTime() - start) / 1000000L;
            return " dt=" + ms + "ms";
        } catch (Throwable t) {
            return "";
        }
    }

    /** 记录一次进入（线程级栈，支持嵌套）。 */
    private static void pushEnter() {
        try {
            java.util.ArrayList<long[]> st = ENTERS.get();
            if (st == null) {
                st = new java.util.ArrayList<long[]>(4);
                ENTERS.set(st);
            }
            st.add(new long[]{System.nanoTime()});
        } catch (Throwable ignored) {
        }
    }

    /** 退出一次进入（与 pushEnter 严格配对；对不上时静默忽略，绝不抛）。 */
    private static void popEnter() {
        try {
            java.util.ArrayList<long[]> st = ENTERS.get();
            if (st != null && !st.isEmpty()) {
                st.remove(st.size() - 1);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 线程级进入时刻栈（支持嵌套调用）。 */
    private static final ThreadLocal<java.util.ArrayList<long[]>> ENTERS =
            new ThreadLocal<java.util.ArrayList<long[]>>();

    /** 同一次调用是否已经因为抛异常打过 THROW 行（避免 after 再补一条 EXIT）。 */
    private static final ThreadLocal<Boolean> THREW = new ThreadLocal<Boolean>();

    /** 脱敏：`***abcd(len=32)`。空串/短串也如实说明，绝不回显原文。 */
    static String mask(String s) {
        if (s == null) {
            return "null";
        }
        int len = s.length();
        if (len == 0) {
            return "empty";
        }
        if (len <= 4) {
            return "***" + s + "(len=" + len + ")";
        }
        return "***" + s.substring(len - 4) + "(len=" + len + ")";
    }

    private static String argText(Object a) {
        if (a == null) {
            return "null";
        }
        if (a instanceof String) {
            return mask((String) a);
        }
        if (a instanceof Integer || a instanceof Long || a instanceof Boolean
                || a instanceof Short || a instanceof Byte || a instanceof Character
                || a instanceof Float || a instanceof Double) {
            return String.valueOf(a);
        }
        if (a instanceof Intent) {
            return "Intent（详情见 intent 行）";
        }
        if (a instanceof Bundle) {
            Bundle b = (Bundle) a;
            int n = 0;
            try {
                n = b.keySet().size();
            } catch (Throwable ignored) {
            }
            return "Bundle(" + n + " keys)";
        }
        return a.getClass().getName();
    }
}
