/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 注入入口（幂等）+ 进程过滤 + 分阶段安装（先 Application 生命周期，后 Bootstrap）
 * input   : 入口类传来的 ClassLoader / 包名 / 进程名
 * output  : 目标进程内的钩子；失败只记日志，绝不抛给框架
 *
 * 幂等为什么是硬需求
 * ----------------
 * legacy 与 modern 两个入口可能**都被调用**（LSPosed 双描述符、npatch 兼容层、
 * 热重载后的二次分发）。第二次进入如果又挂一遍，同一个方法会有两份回调：
 * 观察类会日志翻倍，改写类会出现「谁最后设的算谁的」，排查成本极高。
 * 所以用 static AtomicBoolean 做进程级一次性守卫：CAS 失败立即返回。
 *
 * ★ v1.1.0 为什么完全没生效（v1.1.1 修的坑，别再踩）
 * ------------------------------------------------
 * v1.1.0 里这一步是：
 *
 *     Class<?> application = Class.forName("android.app.Application", ...);
 *     Method attachBaseContext = application.getDeclaredMethod("attachBaseContext", Context.class);
 *     //                                                     ^^^^^^^^^^^^^^^^^^^^^^^^ 必抛
 *
 * `attachBaseContext(Context)` **并不声明在 android.app.Application 上**，它声明在父类
 * `android.content.ContextWrapper`。`getDeclaredMethod` 只看本类自己声明的方法（不看父类），
 * 于是这一行 100% 抛：
 *
 *     java.lang.NoSuchMethodException: android.app.Application.attachBaseContext [class android.content.Context]
 *
 * 而当时整个安装过程被 `Injector.install` 外层的 try/catch 包住 —— 一条异常就把剩下的
 * 挂钩全部吞掉，最终「一个钩子都没挂、没有弹窗、没有日志、行为不变」。
 * 真机 LSPosed 日志（logs\lsposed-20261207\log\modules_*.log）里每次启动都是这三行。
 *
 * 结论（写死在这里，后续任何改动都要守住）：
 *   1) 找 `attachBaseContext` 必须用 `ContextWrapper.class.getDeclaredMethod(...)`；
 *   2) 框架层安装**不能再有「一条路径失败 = 全盘放弃」**的结构：每一步单独 try/catch，
 *      失败只跳过那一步（v1.1.1 起 installContextHooks 返回成功条数，永不抛）。
 *
 * 本类不 import 任何框架类型（只有 HookApi 碰框架），
 * 因此 modern 进程里加载本类不会去解析 de.robv，反之亦然。
 */
package io.github.winmerdx.ridecode;

import android.app.Application;
import android.content.Context;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Injector {

    /** 唯一注入白名单（与 Targets 同源，避免两处漂移）。 */
    public static final String TARGET_PKG = Targets.TARGET_PACKAGE;

    /** 进程级一次性守卫。 */
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);

    /**
     * 阶段 1 的「只取第一次有效 Context」守卫。
     *
     * 为什么需要：ContextWrapper#attachBaseContext 会对 Application / Activity / Service /
     * 每一个 ContextThemeWrapper 都触发一次。只在第一次拿到有效 Context 时落定，
     * 之后一律直接放行 —— 否则后面某个 Activity 的 attach 会把 Application 参考顶掉，
     * 我们就会拿着一个随时会 destroy 的 Activity 当全局 Context 用。
     */
    private static final AtomicBoolean CONTEXT_CAPTURED = new AtomicBoolean(false);

    /** 兜底：某些 App 不调 Application.onCreate，attachBaseContext 后 2s 强制跑一次。 */
    private static final long FALLBACK_DELAY_MS = 2000;

    private Injector() {
    }

    /**
     * 两个入口的唯一交汇点。可以重复调用，只有第一次生效。
     */
    public static void install(ClassLoader cl, String packageName, String processName) {
        if (packageName == null || !TARGET_PKG.equals(packageName)) {
            // 不在作用域内：静默返回，不在别人的进程里制造日志噪音。
            return;
        }
        if (!INSTALLED.compareAndSet(false, true)) {
            Log.i("inject: 已注入过，忽略重复调用（backend=" + HookApi.backendName()
                    + ", proc=" + processName + "）");
            return;
        }
        try {
            Log.i("inject: 开始 pkg=" + packageName
                    + " proc=" + processName
                    + " backend=" + HookApi.backendName()
                    + " api=" + HookApi.apiVersion()
                    + " framework=" + HookApi.frameworkName() + " " + HookApi.frameworkVersion()
                    + " module=" + BuildInfo.VERSION_NAME + " (" + BuildInfo.BUILD_STAMP + ")");
            int paths = installContextHooks(cl, packageName, processName);
            if (paths == 0) {
                // 三条都没挂上 = 本进程不会有任何钩子。这时连 Context 都拿不到，
                // 所以没法弹失败 Toast —— 只能把原因写进日志（用户侧靠 LSPosed 日志定位）。
                Log.e("inject: Context 捕获路径 0/3 全部失败 —— 本进程不会挂任何钩子，"
                        + "原因见上面三条 ERROR（大概率是 API 等级/框架不支持该签名）");
                Notifier.markInstallFailed("Context 捕获路径 0/3");
            } else {
                Log.i("inject: Context 捕获路径就绪 " + paths
                        + "/3（任一先到即触发 Bootstrap；互相隔离，互不牵连）");
            }
        } catch (Throwable t) {
            // 兜底：installContextHooks 内部已逐步 try/catch，理论上到不了这里。
            // 真到了这里也绝不把异常抛回框架，目标 App 照常启动。
            Log.e("inject: 安装过程抛出未预期异常（已放行，App 不受影响）: " + Log.brief(t), t);
            Notifier.markInstallFailed(Log.brief(t));
        }
    }

    /* ------------------------------------------------------------ 分阶段安装 */

    /**
     * 阶段 1：多路兜底地捕获 Context（+ 顺带把阶段 2 的 Bootstrap 触发权也交给它）。
     *
     * 三条路径**彼此隔离**：每一步单独 try/catch，失败只跳过那一步，绝不中断后续。
     * 这直接针对 v1.1.0 的翻车点（一条 NoSuchMethodException 吞掉整个安装）。
     *
     * @return 成功挂上的路径条数（0..3）。0 意味着本进程没救，但也不会抛。
     */
    private static int installContextHooks(ClassLoader cl, String packageName, String processName) {
        int ok = 0;

        // ── 路径 1：ContextWrapper#attachBaseContext(Context) ──────────────────────
        // 为什么是 ContextWrapper 而不是 Application：见文件头「v1.1.0 为什么完全没生效」。
        // Application / Activity / Service 都继承 ContextWrapper，挂这里覆盖面最大。
        final String p1 = "android.content.ContextWrapper#attachBaseContext(android.content.Context)";
        try {
            Class<?> wrapper = Class.forName("android.content.ContextWrapper", false, cl);
            Method attachBaseContext = wrapper.getDeclaredMethod("attachBaseContext", Context.class);
            ok += HookApi.hookMethod(attachBaseContext, new AttachHook(cl, processName));
            Log.i("inject: [1/3] " + p1 + " 已挂钩");
        } catch (Throwable t) {
            Log.e("inject: [1/3] " + p1 + " 挂钩失败 -> " + Log.brief(t), t);
        }

        // ── 路径 2：Instrumentation#callApplicationOnCreate(Application) ───────────
        // 每个进程恰好一次，参数里直接就是 Application 实例（最干净的 Context 来源）。
        final String p2 = "android.app.Instrumentation#callApplicationOnCreate(android.app.Application)";
        try {
            Class<?> instrumentation = Class.forName("android.app.Instrumentation", false, cl);
            Method callAppOnCreate =
                    instrumentation.getDeclaredMethod("callApplicationOnCreate", Application.class);
            ok += HookApi.hookMethod(callAppOnCreate, new CallApplicationOnCreateHook(cl, processName));
            Log.i("inject: [2/3] " + p2 + " 已挂钩");
        } catch (Throwable t) {
            Log.e("inject: [2/3] " + p2 + " 挂钩失败 -> " + Log.brief(t), t);
        }

        // ── 路径 3：Application#onCreate() ────────────────────────────────────────
        // 兜底，同时是阶段 2 的正规触发点：onCreate 确实声明在 Application 上，
        // getDeclaredMethod 在这里是合法的（v1.1.0 的错只错在 attachBaseContext）。
        final String p3 = "android.app.Application#onCreate()";
        try {
            Class<?> application = Class.forName("android.app.Application", false, cl);
            Method onCreate = application.getDeclaredMethod("onCreate");
            ok += HookApi.hookMethod(onCreate, new CreateHook(cl, processName));
            Log.i("inject: [3/3] " + p3 + " 已挂钩");
        } catch (Throwable t) {
            Log.e("inject: [3/3] " + p3 + " 挂钩失败 -> " + Log.brief(t), t);
        }

        return ok;
    }

    /* ------------------------------------------------------------ Context 选择 */

    /**
     * 从钩子回调里挑一个「最像全局 Context」的对象。
     *
     * 优先级：Application 实例 > 调用者本身是 Context（Activity/Service）> base context。
     * Application 永远排第一：它是进程级单例，生命周期最长，getApplicationContext() 也稳。
     */
    private static Context pickContext(Object thisObject, Object[] args) {
        if (thisObject instanceof Application) {
            return (Context) thisObject;
        }
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof Application) {
                    return (Context) args[i];
                }
            }
        }
        if (thisObject instanceof Context) {
            return (Context) thisObject;
        }
        if (args != null && args.length > 0 && args[0] instanceof Context) {
            return (Context) args[0];
        }
        return null;
    }

    /**
     * 「Application 已经活起来了」之后的统一收口：落定 Context、补跑 Bootstrap（幂等）。
     * 三条路径都走这里，所以任何一条先到都能把阶段 2 拉起来。
     */
    private static void onApplicationReady(Context ctx, ClassLoader cl, String processName,
                                          String source) {
        if (ctx == null) {
            Log.w("inject: " + source + " 没拿到可用 Context，本次跳过（已放行）");
            return;
        }
        CONTEXT_CAPTURED.set(true);
        Bootstrap.attach(ctx, cl, processName);
        boolean ran = Bootstrap.hasRun();
        Log.i("inject: " + source + " 触发阶段 2（Context="
                + ctx.getClass().getName() + "，bootstrap 已跑过=" + ran + "）");
        if (!ran) {
            Bootstrap.run(ctx);
        }
    }

    /* ------------------------------------------------------------ 路径 1 的钩子体 */

    /** ContextWrapper#attachBaseContext：只捕获 Context（+ 兜底定时器），不做重活。 */
    static final class AttachHook extends HookApi.Callback {

        private final ClassLoader mCl;
        private final String mProcessName;

        AttachHook(ClassLoader cl, String processName) {
            mCl = cl;
            mProcessName = processName;
        }

        @Override
        public void before(Object thisObject, Object[] args) {
            try {
                Context ctx = pickContext(thisObject, args);
                if (ctx == null) {
                    return;                       // 不是我们关心的对象，直接放行
                }
                // 只取第一次有效 Context，之后每条 attach 都直接放行（Activity/Service 会反复触发）。
                if (!CONTEXT_CAPTURED.compareAndSet(false, true)) {
                    return;
                }
                Bootstrap.attach(ctx, mCl, mProcessName);
                Log.i("inject: attachBaseContext 已捕获 Context=" + ctx.getClass().getName());
                scheduleFallback(ctx);
                Notifier.injected(ctx, mProcessName);
            } catch (Throwable t) {
                Log.w("inject: attachBaseContext 处理失败（已忽略，不影响 App）: " + Log.brief(t));
            }
        }
    }

    /* ------------------------------------------------------------ 路径 2 的钩子体 */

    /** Instrumentation#callApplicationOnCreate：每个进程一次，参数就是 Application。 */
    static final class CallApplicationOnCreateHook extends HookApi.Callback {

        private final ClassLoader mCl;
        private final String mProcessName;

        CallApplicationOnCreateHook(ClassLoader cl, String processName) {
            mCl = cl;
            mProcessName = processName;
        }

        @Override
        public Object after(Object thisObject, Object[] args, Object result) {
            try {
                Context ctx = pickContext(thisObject, args);
                // 这里对应「阶段 2 也要能被阶段 1 的任一路径触发」：
                // attachBaseContext 没来得及（或被壳吞了）时，本回调补一次 Bootstrap（幂等）。
                onApplicationReady(ctx, mCl, mProcessName, "Instrumentation#callApplicationOnCreate");
            } catch (Throwable t) {
                Log.e("inject: callApplicationOnCreate 回调失败（已放行）: " + Log.brief(t), t);
            }
            return HookApi.KEEP;                  // void 方法，原样放行
        }
    }

    /* ------------------------------------------------------------ 路径 3 的钩子体 */

    /** Application#onCreate：before 不动手，after 跑 Bootstrap（"在其后执行 Bootstrap.run()"）。 */
    static final class CreateHook extends HookApi.Callback {

        private final ClassLoader mCl;
        private final String mProcessName;

        CreateHook(ClassLoader cl, String processName) {
            mCl = cl;
            mProcessName = processName;
        }

        @Override
        public Object after(Object thisObject, Object[] args, Object result) {
            try {
                Context ctx = pickContext(thisObject, args);
                onApplicationReady(ctx, mCl, mProcessName, "Application#onCreate");
            } catch (Throwable t) {
                Log.e("inject: Bootstrap 调用失败（已放行）", t);
            }
            // 不改写 Application.onCreate 的返回值（void），原样放行
            return HookApi.KEEP;
        }
    }

    /* ------------------------------------------------------------ 兜底定时器 */

    /**
     * 兜底：2s 后如果 Bootstrap 还没跑（说明 App 没调 Application.onCreate），
     * 用捕获到的 Context 强跑一次。Bootstrap 自带 once 守卫，所以这里是安全的。
     */
    private static void scheduleFallback(final Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed(new Fallback(ctx), FALLBACK_DELAY_MS);
        } catch (Throwable t) {
            Log.w("inject: 兜底定时器安排失败: " + Log.brief(t));
        }
    }

    static final class Fallback implements Runnable {

        private final Context mCtx;

        Fallback(Context ctx) {
            mCtx = ctx;
        }

        @Override
        public void run() {
            try {
                if (Bootstrap.hasRun()) {
                    return;
                }
                Log.w("inject: 2s 内没等到 Application.onCreate，兜底跑一次 Bootstrap");
                Bootstrap.run(mCtx);
            } catch (Throwable t) {
                Log.w("inject: 兜底 Bootstrap 失败: " + Log.brief(t));
            }
        }
    }
}
