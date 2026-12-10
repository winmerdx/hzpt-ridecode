/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 唯一接触框架 API 的门面（facade）。legacy de.robv 与 modern libxposed 各一个后端，
 *           其它所有类只调本类，不 import 任何框架类型。
 * input   : 由 LegacyEntry / ModernEntry 在进程内 install 一次
 * output  : hookAllMethods / hookMethod / log / apiVersion / frameworkName / frameworkVersion
 *
 * 为什么必须收窄到一个文件（构建指南 ⑤-b 铁律 2 + 避坑 #21）
 * -------------------------------------------------------------
 * 同一个 APK 要同时活在两套框架里：
 *   LSPosed 2.2.x → 看到 META-INF/xposed/java_init.list，按 libxposed API 102 走，
 *                   并且**不**给 de.robv 桥（ModernEntry 的注释实测过 NoClassDefFoundError）。
 *   npatch / 旧框架 → 只认 assets/xposed_init，按 de.robv 走，根本没有 libxposed 类。
 * 于是「谁都不能在类加载期被对方拖下水」：两个后端是**独立的嵌套类**，只在对应入口
 * 那一行 new 出来。类在 ART 里是按需加载/按方法解析的，所以 modern 进程永远不会去解析
 * LegacyBackend 里那些 de.robv 引用，反之亦然。
 *
 * 注意：本类的方法签名里**不出现**任何框架类型（用 Object 传递模块实例），
 * 这样即使某个后端整体缺失，门面本身的签名也不会触发解析。
 *
 * 另一个 d8 约束（避坑 #6）：只用**具名**嵌套类，不用匿名类实现接口。
 */
package io.github.winmerdx.ridecode;

import java.lang.reflect.Method;

public final class HookApi {

    /* ============================================================ 回调协议 */

    /**
     * 哨兵：表示「不改写返回值，按原值放行」。
     *
     * 为什么不用 null：void 方法的返回值本来就是 null，用 null 当哨兵会把
     * 「Hook 想返回 null」和「Hook 不改」混成同一件事。
     */
    public static final class Keep {
        @Override
        public String toString() {
            return "KEEP";
        }
    }

    public static final Object KEEP = new Keep();

    /**
     * 一个钩子体。两个后端都把它翻译成自己的回调形态（legacy 的 before/after，
     * modern 的单 interceptor）。
     *
     * 约定：本类的实现**必须**自己 try/catch —— 后端也会兜一层，
     * 双保险是因为「钩子崩了不能崩目标进程」是硬要求，不是风格问题。
     */
    public abstract static class Callback {
        /**
         * 原方法执行前的「短路」判定（本模块唯一的框架层增补，v1.1.0 起）。
         *
         * 返回 true = **不执行原方法体**，直接按「void 方法什么都不做」返回。
         * 只允许对 void 方法短路：两个后端都会再校验一次返回类型，非 void 一律放行并记 WARN
         * （铁律 2「绝不伪造对象」的机器化保证 —— 短路一个非 void 方法等于伪造返回值）。
         *
         * 为什么需要它：A/B/E 三个挂钩点的语义是「拦住这一步」，而不是「改它的返回值」。
         * 只有 before 能表达这件事；after 阶段 finish()/post 都已经发生过了。
         */
        public boolean beforeSkip(Object thisObject, Object[] args) throws Throwable {
            return false;
        }

        /** 原方法执行前调用。参数可读；改写参数暂不支持（本模块不需要）。 */
        public void before(Object thisObject, Object[] args) throws Throwable {
        }

        /**
         * 原方法执行后调用（原方法已经跑完）。
         *
         * @param result 原返回值（void 方法为 null）
         * @return {@link #KEEP} 表示保留原值；其它值会被当作新返回值写回
         */
        public Object after(Object thisObject, Object[] args, Object result) throws Throwable {
            return KEEP;
        }

        /**
         * 原方法**抛出异常**时调用（v1.3.0 观测层新增；业务钩子用不到它）。
         *
         * 语义纪律：
         *   * 默认空实现 —— 不实现它的回调完全不受影响；
         *   * 这里**只能看**，绝不能吞掉或替换异常：后端会在调用后照原样把异常抛给上层；
         *   * 实现方必须自己 try/catch（后端也兜一层），异常绝不允许逃逸。
         */
        public void onThrow(Object thisObject, Object[] args, Throwable thrown) throws Throwable {
        }
    }

    /* ============================================================ 后端接口 */

    public interface Backend {
        /** "legacy" / "modern" —— 弹窗与日志里要显示到底连上哪个后端。 */
        String name();

        /** 后端自己的 API 版本：modern=libxposed API level，legacy=XposedBridge 版本号。 */
        int apiVersion();

        String frameworkName();

        String frameworkVersion();

        /** level 用 android.util.Log 的优先级常量。 */
        void log(int level, String message, Throwable t);

        /** 挂一个已解析的 Method。返回挂钩成功数（0 或 1）。 */
        int hookMethod(Method method, Callback cb) throws Throwable;

        /** 按名字挂该类的所有同名重载。返回挂钩成功数。 */
        int hookAllMethods(Class<?> cls, String methodName, Callback cb) throws Throwable;
    }

    private static volatile Backend sBackend;

    private HookApi() {
    }

    /* ============================================================ 安装（入口专用） */

    /**
     * legacy 后端。只允许 LegacyEntry 调用 —— 本方法体里 new 了 LegacyBackend，
     * 一旦执行就会解析 de.robv 类型，所以 modern 进程绝不能走到这里。
     */
    static Backend installLegacy(ClassLoader cl, String packageName, String processName) {
        Backend b = new LegacyBackend(packageName, processName);
        sBackend = b;
        return b;
    }

    /**
     * modern 后端。只允许 ModernEntry 调用。
     *
     * @param moduleInterface 框架传进来的 XposedModule 实例（声明为 Object，
     *                        这样门面的签名不带 libxposed 类型）
     */
    static Backend installModern(Object moduleInterface, String packageName, String processName) {
        Backend b = new ModernBackend(moduleInterface, packageName, processName);
        sBackend = b;
        return b;
    }

    public static boolean ready() {
        return sBackend != null;
    }

    public static String backendName() {
        Backend b = sBackend;
        return b == null ? "none" : b.name();
    }

    /* ============================================================ 门面方法 */

    public static int apiVersion() {
        Backend b = sBackend;
        if (b == null) {
            return 0;
        }
        try {
            return b.apiVersion();
        } catch (Throwable t) {
            return 0;
        }
    }

    public static String frameworkName() {
        Backend b = sBackend;
        if (b == null) {
            return "未连接";
        }
        try {
            String s = b.frameworkName();
            return s == null ? "未知" : s;
        } catch (Throwable t) {
            return "未知";
        }
    }

    public static String frameworkVersion() {
        Backend b = sBackend;
        if (b == null) {
            return "—";
        }
        try {
            String s = b.frameworkVersion();
            return s == null ? "未知" : s;
        } catch (Throwable t) {
            return "未知";
        }
    }

    public static void log(int level, String message, Throwable t) {
        Backend b = sBackend;
        if (b == null) {
            return;   // 未注入（或日志安装早于后端）：Log 已经写过 logcat 了
        }
        try {
            b.log(level, message, t);
        } catch (Throwable ignored) {
            // 框架日志失败绝不影响目标进程
        }
    }

    public static int hookMethod(Method method, Callback cb) throws Throwable {
        return require().hookMethod(method, cb);
    }

    public static int hookAllMethods(Class<?> cls, String methodName, Callback cb) throws Throwable {
        return require().hookAllMethods(cls, methodName, cb);
    }

    private static Backend require() {
        Backend b = sBackend;
        if (b == null) {
            throw new IllegalStateException("HookApi: backend 未安装（未注入？）");
        }
        return b;
    }

    /* ======================================================== 后端一：legacy */

    /**
     * de.robv.android.xposed 后端。**只**被 installLegacy 引用。
     * LSPosed 的 legacy 兼容桥、npatch、以及任何实现老 API 的框架都走这里。
     */
    static final class LegacyBackend implements Backend {

        private final String mPackageName;
        private final String mProcessName;

        LegacyBackend(String packageName, String processName) {
            mPackageName = packageName;
            mProcessName = processName;
        }

        @Override
        public String name() {
            return "legacy";
        }

        @Override
        public int apiVersion() {
            try {
                return de.robv.android.xposed.XposedBridge.getXposedVersion();
            } catch (Throwable t) {
                // 少数实现没有 native getXposedVersion，退回常量字段
                try {
                    return de.robv.android.xposed.XposedBridge.XPOSED_BRIDGE_VERSION;
                } catch (Throwable t2) {
                    return 0;
                }
            }
        }

        @Override
        public String frameworkName() {
            return "XposedBridge/legacy";
        }

        @Override
        public String frameworkVersion() {
            int v = apiVersion();
            return v > 0 ? String.valueOf(v) : "unknown";
        }

        @Override
        public void log(int level, String message, Throwable t) {
            try {
                de.robv.android.xposed.XposedBridge.log(message);
                if (t != null) {
                    de.robv.android.xposed.XposedBridge.log(t);
                }
            } catch (Throwable ignored) {
            }
        }

        @Override
        public int hookMethod(Method method, Callback cb) throws Throwable {
            if (method == null) {
                return 0;
            }
            de.robv.android.xposed.XposedBridge.hookMethod(method, new LegacyHook(cb, method));
            return 1;
        }

        @Override
        public int hookAllMethods(Class<?> cls, String methodName, Callback cb) throws Throwable {
            if (cls == null || methodName == null) {
                return 0;
            }
            java.util.Set<?> set =
                    de.robv.android.xposed.XposedBridge.hookAllMethods(cls, methodName,
                            new LegacyHook(cb, null));
            return set == null ? 0 : set.size();
        }
    }

    /** legacy 回调：老 API 本来就是 before/after 两段，和我们的 Callback 一一对应。 */
    static final class LegacyHook extends de.robv.android.xposed.XC_MethodHook {

        private final Callback mCb;

        /** 挂钩时已知的 Method（hookAllMethods 路径下为 null，届时候从 param 里取）。 */
        private final Method mKnownMethod;

        LegacyHook(Callback cb, Method knownMethod) {
            super();
            mCb = cb;
            mKnownMethod = knownMethod;
        }

        @Override
        protected void beforeHookedMethod(de.robv.android.xposed.XC_MethodHook.MethodHookParam param)
                throws Throwable {
            try {
                if (mCb.beforeSkip(param.thisObject, param.args) && isVoid(param.method, mKnownMethod)) {
                    // 短路：void 方法设结果 = 让它什么都不做，原方法体不会执行
                    param.setResult(null);
                    return;
                }
            } catch (Throwable t) {
                // 失败即放行（铁律 1）：不设结果、不设异常，让原方法照常跑
                Log.w("hook: beforeSkip 失败已放行: " + Log.brief(t));
            }
            try {
                mCb.before(param.thisObject, param.args);
            } catch (Throwable t) {
                Log.w("hook: before 失败已放行: " + Log.brief(t));
            }
        }

        @Override
        protected void afterHookedMethod(de.robv.android.xposed.XC_MethodHook.MethodHookParam param)
                throws Throwable {
            // v1.3.0：原方法抛异常时先通知回调（只读观察，不吞异常 —— 下面照旧把它抛回去）
            try {
                Throwable thrown = param.getThrowable();
                if (thrown != null) {
                    mCb.onThrow(param.thisObject, param.args, thrown);
                }
            } catch (Throwable t) {
                Log.w("hook: onThrow 失败已放行: " + Log.brief(t));
            }
            try {
                Object original = param.getResult();
                Object replaced = mCb.after(param.thisObject, param.args, original);
                if (replaced != KEEP) {
                    param.setResult(replaced);
                }
            } catch (Throwable t) {
                Log.w("hook: after 失败已放行: " + Log.brief(t));
            }
        }

        /** 铁律 2 的机器化保证：判不出是 void 就**不**短路。 */
        private static boolean isVoid(java.lang.reflect.Member fromParam, Method known) {
            Method m = known;
            if (m == null && fromParam instanceof Method) {
                m = (Method) fromParam;
            }
            if (m == null) {
                Log.w("hook: 拿不到 Method，无法确认返回类型，本次不短路（放行原方法）");
                return false;
            }
            Class<?> rt = m.getReturnType();
            if (rt == void.class || rt == Void.class) {
                return true;
            }
            Log.w("hook: " + m.getName() + " 返回 " + rt.getName() + " 不是 void，拒绝短路（绝不伪造对象）");
            return false;
        }
    }

    /* ======================================================== 后端二：modern */

    /**
     * io.github.libxposed.api（API 102）后端。**只**被 installModern 引用。
     * 单 interceptor 形态：before() → chain.proceed() → after()。
     */
    static final class ModernBackend implements Backend {

        private final io.github.libxposed.api.XposedInterface mApi;
        private final String mPackageName;
        private final String mProcessName;

        ModernBackend(Object moduleInterface, String packageName, String processName) {
            mApi = (io.github.libxposed.api.XposedInterface) moduleInterface;
            mPackageName = packageName;
            mProcessName = processName;
        }

        @Override
        public String name() {
            return "modern";
        }

        @Override
        public int apiVersion() {
            try {
                return mApi.getApiVersion();
            } catch (Throwable t) {
                return 0;
            }
        }

        @Override
        public String frameworkName() {
            try {
                return mApi.getFrameworkName();
            } catch (Throwable t) {
                return "unknown";
            }
        }

        @Override
        public String frameworkVersion() {
            try {
                return mApi.getFrameworkVersion();
            } catch (Throwable t) {
                return "unknown";
            }
        }

        @Override
        public void log(int level, String message, Throwable t) {
            try {
                if (t == null) {
                    mApi.log(level, Log.TAG, message);
                } else {
                    mApi.log(level, Log.TAG, message, t);
                }
            } catch (Throwable ignored) {
            }
        }

        @Override
        public int hookMethod(Method method, Callback cb) throws Throwable {
            if (method == null) {
                return 0;
            }
            io.github.libxposed.api.XposedInterface.HookBuilder builder = mApi.hook(method);
            applyProtective(builder);
            builder.intercept(new ModernHook(cb, method));
            return 1;
        }

        /**
         * 设 exceptionMode = PROTECTIVE，但**不在字节码里引用那个 enum 类型**。
         *
         * 为什么不用 setExceptionMode(ExceptionMode.PROTECTIVE) 直写：
         * build-tools 34 的 d8（8.2.2）在解析 io.github.libxposed.api.XposedInterface$ExceptionMode
         * 时会内部 NPE（"Cannot invoke String.length() because <parameter1> is null"），
         * 整个 dex 生成直接失败。这正是「部分 d8 版本对枚举会内部崩溃」那条坑。
         * 反射等价实现绕开它；语义上 module.prop 已声明 exceptionMode=protective 作为
         * 模块级默认，这里是双保险，失败也不影响（钩子体自身也全程 try/catch）。
         */
        private static void applyProtective(Object builder) {
            try {
                Class<?> iface = Class.forName(
                        "io.github.libxposed.api.XposedInterface$HookBuilder");
                Class<?> mode = Class.forName(
                        "io.github.libxposed.api.XposedInterface$ExceptionMode");
                Object protective = null;
                Object[] constants = mode.getEnumConstants();
                if (constants != null) {
                    for (int i = 0; i < constants.length; i++) {
                        if ("PROTECTIVE".equals(String.valueOf(constants[i]))) {
                            protective = constants[i];
                            break;
                        }
                    }
                }
                if (protective == null) {
                    return;
                }
                iface.getMethod("setExceptionMode", mode).invoke(builder, protective);
            } catch (Throwable ignored) {
                // 设不上就设不上：保护模式本来就是兜底，不是功能前提
            }
        }

        @Override
        public int hookAllMethods(Class<?> cls, String methodName, Callback cb) throws Throwable {
            if (cls == null || methodName == null) {
                return 0;
            }
            int hooked = 0;
            Method[] methods = cls.getDeclaredMethods();
            for (int i = 0; i < methods.length; i++) {
                if (!methodName.equals(methods[i].getName())) {
                    continue;
                }
                try {
                    hookMethod(methods[i], cb);
                    hooked++;
                } catch (Throwable t) {
                    Log.w("hook: 挂钩失败 " + methods[i].getName() + ": " + Log.brief(t));
                }
            }
            return hooked;
        }
    }

    /** modern 回调：把单 interceptor 展开成 before/proceed/after。 */
    static final class ModernHook implements io.github.libxposed.api.XposedInterface.Hooker {

        private final Callback mCb;

        /** 挂钩时已知的 Method：短路前要确认它是 void（铁律 2）。 */
        private final Method mMethod;

        ModernHook(Callback cb, Method method) {
            mCb = cb;
            mMethod = method;
        }

        @Override
        public Object intercept(io.github.libxposed.api.XposedInterface.Chain chain) throws Throwable {
            Object self = null;
            Object[] args = null;
            try {
                self = chain.getThisObject();
            } catch (Throwable ignored) {
            }
            try {
                java.util.List<Object> list = chain.getArgs();
                args = list == null ? null : list.toArray();
            } catch (Throwable ignored) {
            }
            // 短路（A/B/E）：只有 void 方法允许，且必须**不**调用 chain.proceed()
            try {
                if (mCb.beforeSkip(self, args) && isVoid()) {
                    return null;                       // void 方法「什么都不做」的返回值就是 null
                }
            } catch (Throwable t) {
                Log.w("hook: beforeSkip 失败已放行: " + Log.brief(t));
            }
            try {
                mCb.before(self, args);
            } catch (Throwable t) {
                Log.w("hook: before 失败已放行: " + Log.brief(t));
            }
            // 原方法必须跑（我们不伪造对象、不做短路），异常照原样抛给上层
            Object original;
            try {
                original = chain.proceed();
            } catch (Throwable thrown) {
                // v1.3.0：异常只观察，**绝不吞掉** —— 立刻原样抛回上层
                try {
                    mCb.onThrow(self, args, thrown);
                } catch (Throwable t) {
                    Log.w("hook: onThrow 失败已放行: " + Log.brief(t));
                }
                throw thrown;
            }
            try {
                Object replaced = mCb.after(self, args, original);
                if (replaced != KEEP) {
                    return replaced;
                }
            } catch (Throwable t) {
                Log.w("hook: after 失败已放行: " + Log.brief(t));
            }
            return original;
        }

        /** 铁律 2：判不出 void 就不短路。 */
        private boolean isVoid() {
            if (mMethod == null) {
                Log.w("hook: 拿不到 Method，无法确认返回类型，本次不短路（放行原方法）");
                return false;
            }
            Class<?> rt = mMethod.getReturnType();
            if (rt == void.class || rt == Void.class) {
                return true;
            }
            Log.w("hook: " + mMethod.getName() + " 返回 " + rt.getName()
                    + " 不是 void，拒绝短路（绝不伪造对象）");
            return false;
        }
    }
}
