/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 业务钩子体（T1-A / T1-B / T1-G 三个 before 短路钩子）。
 *           把 Targets 里的 kind 翻译成实际判断。v1.7.0 起 T3-E（置空回首页）已删除；
 *           v1.8.0 起 T1-C 会话自愈整层删除（docs/13-drop-t1c.md）—— 1006 只拦不修。
 *           v1.4.0：G 层抑制「后台超时重启」（栈顶是码页 + 已登录才拦，见 docs/07）。
 * input   : Hooker.TargetCallback 在「原方法执行前」转发进来的 (thisObject, args)
 * output  : true = 跳过原方法体；false = 放行原逻辑
 *
 * 纪律（一条都不能破）
 * -------------------
 * 1 失败即放行：本类所有分支 try/catch，任何异常/不确定都返回 false（让 App 照原样跑）。
 * 2 绝不伪造对象：只对 **void** 方法说「跳过」；返回类型不是 void 时一律放行并记一次 WARN。
 *   跳过 void 方法的语义是「什么都不做」，不产生任何伪造的返回值。
 * 3 观察优先：每次命中先打一行 `observed ... acting=...`，让「钩子没命中」和「命中但值不对」
 *   在日志里能分开；同一个挂钩点只在**首次命中**打完整签名（避免刷屏）。
 * 4 反射靠降级：ib.z 与 cn.yimatong.bean.Req 都是混淆/第三方类，**不假设字段名**：
 *    布尔字段扫描（类型优先，名字只用来在多个布尔字段里挑）→ 零参 boolean 方法；
 *    错误码 getCode() → 字段 code → toString()。
 */
package io.github.winmerdx.ridecode;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

final class HookImpl {

    /** 每个挂钩点的命中次数（用于「首次打完整签名」）。 */
    private static final Map<String, Integer> HITS = new HashMap<String, Integer>();

    /** 只报一次的告警（类型不符 / 读不到字段），避免每次调用刷屏。 */
    private static final Map<String, Boolean> WARNED = new HashMap<String, Boolean>();

    private HookImpl() {
    }

    /* ============================================================ 入口 */

    /**
     * 原方法执行前的短路判定。
     *
     * @return true = 跳过原方法体（只有 void 方法会被真正跳过）
     */
    static boolean beforeSkip(Targets.Target t, Method m, Object self, Object[] args) {
        try {
            switch (t.kind) {
                case Targets.KIND_A_EXPIRY_EVENT:
                    return aEvent(t, m, args);
                case Targets.KIND_B_SDK1006:
                    return bSdk1006(t, m, self, args);
                case Targets.KIND_G_BG_RESTART:
                    return gSuppressRestart(t, m);
                case Targets.KIND_MODE:
                default:
                    return false;                  // 观察/强制返回值交给 after()
            }
        } catch (Throwable x) {
            Log.w(t.layer + " 钩子体异常已放行 {id=" + t.id + "}: " + Log.brief(x));
            return false;
        }
    }

    /* ============================================================ T1-A：过期事件 */

    private static boolean aEvent(Targets.Target t, Method m, Object[] args) {
        if (!isVoid(t, m)) {
            return false;                          // 铁律 2：非 void 不跳过
        }
        Object event = firstArg(args);
        if (event == null) {
            observe(t, "event=null", "-", "pass", "事件对象为空，无法判定，放行原逻辑");
            return false;
        }
        // 事件类型守卫：paramTypes==null 时我们会按名挂所有重载，这里必须挡住别的事件类型
        String eventClass = event.getClass().getName();
        if (!"ib.z".equals(eventClass)) {
            warnOnce(t, "event-class",
                    "事件对象类型是 " + eventClass + " 而不是 ib.z，本钩子只处理 ib.z，已放行");
            return false;
        }

        Boolean flag = readBoolean(event);
        if (flag == null) {
            warnOnce(t, "flag", "读不出 ib.z 的布尔字段（结构可能变了），已放行，不做任何改写");
            return false;
        }
        boolean loggedIn = LoginState.isLoggedIn();
        boolean expired = flag.booleanValue();

        if (!expired) {
            // flag=false：不是「信息已过期」信号（例如 App 主动通知刷新），一律放行
            observe(t, "event.flag=false", String.valueOf(loggedIn), "pass",
                    "非过期信号，放行原逻辑");
            return false;
        }
        if (!loggedIn) {
            // 未登录/游客态：原逻辑（toast 过期 + finish 回首页引导登录）是**正确**行为
            observe(t, "event.flag=true", "false", "pass",
                    "未登录态，放行原逻辑（用户本该被请去登录）");
            return false;
        }

        observe(t, "event.flag=true", "true", "skip",
                "已登录 + 过期信号 → 不 toast、不 finish");
        // 用户反馈问题时唯一的证据来源：一行说清「为什么没跳首页」
        Log.i("T1-A: " + simpleName(t.className) + "#" + m.getName()
                + " event.flag=true loggedIn=true -> skip finish()"
                + " (原逻辑会 toast 过期并 finish)");
        return true;
    }

    /* ============================================================ T1-B：SDKErr1006 */

    /**
     * 1006 命中 → **只拦不修**：不投递 `ib.z(true)`，页面留在码页。
     *
     * 为什么只拦：当前这次 onError 的错误对象是**已经发生**的事实，放行它就会
     * post ib.z(true) → CarYardsActivity toast「信息已过期」+ finish() → 回首页。
     * 拦掉它，页面留在码页上，用户下拉刷新 / 重新进页面即可重新取码。
     *
     * v1.8.0 删除了原来挂在这里的 T1-C「会话自愈」（重建 OneCard + 重跑 t3）：
     * 真机从未触发，且它的成因假设是错的 —— 见 docs/13-drop-t1c.md §1。
     */
    private static boolean bSdk1006(Targets.Target t, Method m, Object self, Object[] args) {
        if (!isVoid(t, m)) {
            return false;
        }
        Object req = firstArg(args);
        if (req == null) {
            observe(t, "req=null", "-", "pass", "错误对象为空，放行原逻辑");
            return false;
        }
        String[] code = readCode(req);             // {code, 来源}
        if (code == null) {
            warnOnce(t, "code", "读不出 Req 的错误码（getCode/字段/toString 都失败），已放行");
            return false;
        }
        String value = code[0];
        if (!is1006(value)) {
            observe(t, "code=" + brief(value), "-", "pass", "非 1006（来源 " + code[1] + "），放行原逻辑");
            return false;
        }
        observe(t, "code=" + brief(value), "-", "skip",
                "命中 1006（来源 " + code[1] + "）→ 拦掉 ib.z(true)，页面留在码页");
        Log.i("T1-B: " + simpleName(t.className) + "#" + m.getName()
                + " code=" + brief(value) + " -> skip post ib.z(true)"
                + " (原逻辑会投递过期事件并被 A 层/CarYardsActivity 消费)");
        return true;
    }

    /* ============================================================ T1-G：后台超时重启 */

    /**
     * 后台超时重启的抑制判定（v1.4.0）。
     *
     * 被挂钩的是 `mb.j#c()V` —— 方法体只有一件事：
     *   `if (background_time!=0 && 阈值!=0 && now-bg>阈值) mb.h.D1(true)`
     * `D1(true)` 会 ARouter 到 `/app/splash`（带 `isfrombackground=true`）重新拉起 Splash，
     * Splash 到达后自 finish → 露出首页。于是「闲置超过阈值后点快捷方式」必然闪一下回首页。
     *
     * 判定（两条都必须成立才跳过，否则一律放行原逻辑）：
     *   ① 栈顶是乘车码页（`TopActivity.isRideCodePage()`）；
     *   ② 已登录（`LoginState.isLoggedIn()`）—— 未登录时回到 Splash/登录页是**正确**行为。
     *
     * 为什么「跳过整个 c()」而不去改 `mb.h#D1`：
     *   c() 除了这一次 D1 调用没有任何副作用（不写 prefs、不发事件），跳过 == 「这次不重启」；
     *   而 D1 是「重启首页」的唯一生产点入口，动它会波及 Splash 自己的正常启动流程。
     *   保持单一着力点，回退只需把 `Targets.ENABLE_G` 改回 false。
     */
    private static boolean gSuppressRestart(Targets.Target t, Method m) {
        if (!isVoid(t, m)) {
            return false;                          // 铁律 2：非 void 不跳过
        }
        // v1.0.0：**这一层没有运行时开关**。阻断后台超时重启是模块的核心能力，装上就生效 ——
        // 内部版 1.5.0–1.8.1 曾给这一层配过一个开关，被操作方要求删除：
        // 「这说模块的核心能力呀」，用户不该有机会把它关掉、然后误以为模块坏了。
        // 想回到原行为只能改 Targets.ENABLE_G 重新构建（构建期常量，见 docs/01 §3）。
        String top = TopActivity.shortName();
        boolean ride = TopActivity.isRideCodePage();
        boolean loggedIn = LoginState.isLoggedIn();

        if (!ride) {
            observe(t, "top=" + (top == null ? "null" : top),
                    String.valueOf(loggedIn), "pass",
                    "栈顶不是乘车码页 → 后台超时重启照原逻辑走（用户本该回到 Splash/首页）");
            return false;
        }
        if (!loggedIn) {
            observe(t, "top=" + top, "false", "pass",
                    "未登录态 → 放行（本来就该回 Splash 去登录）");
            return false;
        }

        observe(t, "top=" + top, "true", "skip",
                "栈顶是码页 + 已登录 → 不重启 Splash（原逻辑会 D1(true)）");
        // 用户反馈问题时唯一的证据来源：一行说清「为什么没有重启」
        Log.i("T1-G: 阻断后台超时重启 (top=" + top
                + ", loggedIn=true, 原逻辑会 D1(true)→Splash→首页)");
        // 与观测层同一时间轴：TRACE: #N T.bg.restart suppressed top=<类名>
        Trace.suppressed("T.bg.restart", "top=" + top);
        // 同一进程内首次阻断给一条 Toast（用户不看日志也能知道这次为什么没跳）
        Notifier.bgRestartSuppressed(Bootstrap.context());
        return true;
    }

    /* ============================================================ 反射工具 */

    /** 铁律 2：只有 void 方法允许「跳过」。 */
    private static boolean isVoid(Targets.Target t, Method m) {
        Class<?> rt = m.getReturnType();
        if (rt == void.class || rt == Void.class) {
            return true;
        }
        warnOnce(t, "void", "返回类型是 " + rt.getName() + "，不是 void；本钩子只做「跳过」，已放行");
        return false;
    }

    private static Object firstArg(Object[] args) {
        if (args == null || args.length == 0) {
            return null;
        }
        return args[0];
    }

    /**
     * 从事件对象里读出那个布尔字段（不假设字段名）。
     *
     * 顺序：① 声明的 boolean/Boolean 字段（名字命中 a/z/flag/isExpire 优先；
     *       只有一个布尔字段时直接用）；② 零参 boolean 方法（a()Z / z()Z / isXxx()Z）。
     *
     * @return null = 读不出来（调用方必须放行）
     */
    private static Boolean readBoolean(Object target) {
        Class<?> c = target.getClass();

        // ① 字段
        try {
            Field[] fs = c.getDeclaredFields();
            Field only = null;
            Field preferred = null;
            int boolCount = 0;
            for (int i = 0; i < fs.length; i++) {
                Field f = fs[i];
                Class<?> ft = f.getType();
                if (ft != boolean.class && ft != Boolean.class) {
                    continue;
                }
                if (f.isSynthetic()) {
                    continue;
                }
                boolCount++;
                if (only == null) {
                    only = f;
                }
                String n = f.getName();
                if ("a".equals(n) || "z".equals(n) || "flag".equals(n)
                        || "isExpire".equals(n) || "bFlag".equals(n)) {
                    preferred = f;
                }
            }
            Field use = preferred != null ? preferred : (boolCount == 1 ? only : null);
            if (use != null) {
                use.setAccessible(true);
                Object v = use.get(target);
                if (v instanceof Boolean) {
                    return (Boolean) v;
                }
            }
        } catch (Throwable ignored) {
        }

        // ② 零参 boolean 方法
        try {
            Method[] ms = c.getDeclaredMethods();
            Method candidate = null;
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (m.getParameterTypes().length != 0) {
                    continue;
                }
                if (m.getReturnType() != boolean.class && m.getReturnType() != Boolean.class) {
                    continue;
                }
                String n = m.getName();
                if ("a".equals(n) || "z".equals(n)) {
                    candidate = m;
                    break;
                }
                if (candidate == null && n.startsWith("is")) {
                    candidate = m;
                }
            }
            if (candidate != null) {
                candidate.setAccessible(true);
                Object v = candidate.invoke(target);
                if (v instanceof Boolean) {
                    return (Boolean) v;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 读错误码：getCode() → 字段 code → toString()。
     *
     * @return {code, 来源说明}；null = 三路都拿不到
     */
    private static String[] readCode(Object req) {
        // ① getCode()
        try {
            Method g = req.getClass().getDeclaredMethod("getCode");
            g.setAccessible(true);
            Object v = g.invoke(req);
            if (v instanceof String && ((String) v).length() > 0) {
                return new String[]{(String) v, "getCode()"};
            }
        } catch (Throwable ignored) {
        }
        // ② 字段 code（Req 是 Parcelable，字段名 code/msg/data 未被混淆）
        try {
            Field f = req.getClass().getDeclaredField("code");
            f.setAccessible(true);
            Object v = f.get(req);
            if (v instanceof String && ((String) v).length() > 0) {
                return new String[]{(String) v, "字段 code"};
            }
        } catch (Throwable ignored) {
        }
        // ③ toString()（Req#toString 会把 code/msg 拼进去）
        try {
            String s = String.valueOf(req);
            if (s != null && s.length() > 0) {
                return new String[]{s, "toString()"};
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 1006 判定：精确 "SDKErr1006" 优先，其次任何形式的 "1006"（字段名/toString 双路）。 */
    private static boolean is1006(String code) {
        if (code == null) {
            return false;
        }
        if ("SDKErr1006".equals(code)) {
            return true;
        }
        return code.indexOf("1006") >= 0;
    }

    /* ============================================================ 日志 */

    /**
     * 观察行。首次命中打完整签名，之后只打「层号 + 关键值 + acting」。
     *
     * 例：observed com.x.Y#onEventMainThread(ib.z) event.flag=true loggedIn=true (acting=skip)
     */
    private static void observe(Targets.Target t, String what, String loginText,
                                String acting, String why) {
        int n = bump(t.id + "#" + t.methodName);
        String who;
        if (n == 1) {
            who = t.signature();                   // 首次：完整签名
        } else {
            who = t.id;
        }
        // 统一前缀：每行都以层号开头（T1-A / T1-B / T1-G / PROBE），logcat 里可直接分类
        StringBuilder sb = new StringBuilder(120);
        sb.append(t.layer).append(" observed ").append(who).append(' ').append(what);
        if (!"-".equals(loginText)) {
            sb.append(" loggedIn=").append(loginText);
        }
        sb.append(" (acting=").append(acting).append(')');
        if (n == 1 && why != null) {
            sb.append(" — ").append(why);
        }
        Log.i(sb.toString());
    }

    private static synchronized int bump(String key) {
        Integer old = HITS.get(key);
        int v = old == null ? 1 : old.intValue() + 1;
        HITS.put(key, Integer.valueOf(v));
        return v;
    }

    private static void warnOnce(Targets.Target t, String key, String msg) {
        boolean first;
        synchronized (WARNED) {
            String k = t.id + "#" + key;
            if (WARNED.containsKey(k)) {
                first = false;
            } else {
                WARNED.put(k, Boolean.TRUE);
                first = true;
            }
        }
        if (first) {
            Log.w(t.layer + " " + t.id + ": " + msg);
        }
    }

    private static String simpleName(String className) {
        int dot = className.lastIndexOf('.');
        return dot < 0 ? className : className.substring(dot + 1);
    }

    private static String brief(String s) {
        if (s == null) {
            return "null";
        }
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }
}
