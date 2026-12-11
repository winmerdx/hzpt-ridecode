/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 登录态判定（三级降级）。A 层钩子只在「已登录」时跳过「信息已过期」退出。
 * input   : 目标进程的 Context + ClassLoader（Bootstrap.install 时捕获）
 * output  : isLoggedIn() —— 只回答「现在是不是登录态」；lastLevel() 告诉调用方走的是哪一级
 *
 * 为什么需要它（宁可少拦一次的保守取舍）
 * --------------------------------------
 * 「信息已过期」这条事件在**未登录/游客态**下是 App 的正常行为（本来就该把用户请回首页去登录）。
 * 如果我们无条件拦掉它，游客从快捷方式进码会停在一个空白的码页上 —— 那是比"跳回首页"更糟的
 * 体验。所以拦截必须带登录态条件：**已登录 + 过期信号** 才跳过。
 *
 * 三级降级（越靠前越可信）
 * ------------------------
 *   ① 反射调 mb.k#d()Z —— 报告 §5.3 已核对：d() 读 prefs 的 user_id，==0 时返回 true，
 *      即 d()==true 表示「需要登录」。所以 已登录 == !d()。
 *      mb.k 有一个 public static b()Lmb/k; 单例入口（smali_classes5/mb/k.smali），
 *      拿不到单例时再试「静态字段」→「无参构造」，全失败才降级。
 *   ② 读目标 App 自己的 SharedPreferences：遍历 /data/data/<pkg>/shared_prefs/*.xml，
 *      任何键名含 token（含 user_token）且值为非空字符串 → 已登录。
 *      （bb.b.H1 == "user_token"，见报告 §3.2；不假设它是唯一键，所以扫全部 key。）
 *   ③ 都拿不到 → **视为已登录**并放行用户目标（"快捷方式能用"优先），日志写明走的是第③级。
 *
 * 缓存：结果缓存 2s（EventBus 里可能连续来几条事件）。只缓存「值」，级别字符串一起更新。
 * 本类不 import 任何框架类型；反射失败一律不抛。
 */
package io.github.winmerdx.ridecode;

import android.content.Context;
import android.content.SharedPreferences;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Locale;
import java.util.Map;

public final class LoginState {

    /** 结果缓存时长（毫秒）。登录态是低频变化的，2s 足够便宜。 */
    private static final long TTL_MS = 2000L;

    private static volatile Context sContext;
    private static volatile ClassLoader sClassLoader;

    private static volatile long sAtMs;
    private static volatile boolean sValue;
    private static volatile String sLevel = "未判定";
    private static volatile String sWhy = "";

    private LoginState() {
    }

    /** Bootstrap 里调用一次，把 Context / ClassLoader 交给本类。 */
    public static void install(Context ctx, ClassLoader cl) {
        if (ctx != null) {
            sContext = ctx;
        }
        if (cl != null) {
            sClassLoader = cl;
        }
    }

    /* ------------------------------------------------------------ 主判定 */

    /** @return 当前是否已登录（三级降级，永不抛异常）。 */
    public static boolean isLoggedIn() {
        long now = System.currentTimeMillis();
        if (sAtMs != 0 && now - sAtMs < TTL_MS) {
            return sValue;
        }
        boolean value;
        String level;
        String why;

        Boolean gate = probeLoginGate();                 // ① !<loginClass>#d()（v1.0.1 起多候选）
        if (gate != null) {
            value = gate.booleanValue();
            level = "①" + gateClassSimple() + "#d()";
            why = value ? "user_id!=0（d() 返回 false）" : "user_id==0（d() 返回 true，需要登录）";
        } else {
            Boolean token = probeTokenPrefs();           // ② prefs 里的 token
            if (token != null) {
                value = token.booleanValue();
                level = "②SharedPreferences";
                why = value ? "存在非空 token 键" : "所有 prefs 里都没有非空 token 键";
            } else {
                value = true;                            // ③ 兜底
                level = "③兜底";
                why = "① ②都不可用，按「优先让快捷方式能用」视为已登录";
            }
        }

        boolean levelChanged = !level.equals(sLevel);
        boolean valueChanged = sAtMs != 0 && value != sValue;
        sValue = value;
        sLevel = level;
        sWhy = why;
        sAtMs = now;

        if (levelChanged || valueChanged) {
            Log.i("login: 判定=" + (value ? "已登录" : "未登录")
                    + " 级别=" + level + " 依据=" + why
                    + (level.indexOf("③") >= 0 ? "  ← 走了兜底（前两级都拿不到）" : ""));
        }
        return value;
    }

    /** 上一次判定的级别（日志/弹窗用）。 */
    public static String lastLevel() {
        return sLevel;
    }

    /** "已登录（①mb.k#d()）" 形式，弹窗里一行。 */
    public static String describe() {
        boolean v = isLoggedIn();
        return (v ? "已登录" : "未登录") + "（" + sLevel + "）";
    }

    /* ------------------------------------------------------------ ① <loginClass>#d() */

    /** ①级实际命中的类名（v1.0.1：3.5.14 是 mb.k，3.5.13 是 lb.k）。 */
    private static volatile String sGateClass = null;

    /** 弹窗/日志里只显示末段：mb.k / lb.k。 */
    private static String gateClassSimple() {
        String n = sGateClass;
        if (n == null || n.length() == 0) {
            return "mb.k";
        }
        int dot = n.lastIndexOf('.');
        return dot < 0 ? n : n.substring(dot + 1);
    }

    /** 目标 App 的 versionCode（拿不到就 -1，候选表会退回固定顺序）。 */
    private static int appVersionCode() {
        Context ctx = sContext;
        if (ctx == null) {
            return -1;
        }
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(Targets.TARGET_PACKAGE, 0);
            return pi == null ? -1 : pi.versionCode;
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 反射调登录门的 `d()Z`，按 `!d()` 解释。
     *
     * <p>v1.0.1：类名不再写死。按「版本表 → 3.5.14 名 → 3.5.13 名」逐个试，
     * 命中哪个记在 {@link #sGateClass} 里 —— 混淆名一换版本就换（mb→lb），
     * 但这一级的语义（`d()` 为 true 表示需要登录）两版完全一致（docs/16 §2）。
     *
     * @return null = 这一级拿不到（所有候选都没有/单例拿不到/调用失败），调用方继续降级
     */
    private static Boolean probeLoginGate() {
        String[] names = Targets.loginClassCandidates(appVersionCode());
        for (int i = 0; i < names.length; i++) {
            Class<?> k = Hooker.findClass(names[i], sClassLoader);
            if (k == null) {
                continue;                          // 这一版没这个名字：试下一个
            }
            Boolean r = probeLoginGateOn(k);
            if (r != null) {
                if (!names[i].equals(sGateClass)) {
                    Log.i("login: ①级类 = " + names[i] + "（候选 " + (i + 1) + "/" + names.length + "）");
                }
                sGateClass = names[i];
                return r;
            }
        }
        return null;
    }

    /** 在已解析出来的类上取 `d()Z`。 */
    private static Boolean probeLoginGateOn(Class<?> k) {
        try {
            Object inst = instanceOf(k);
            Method d = k.getDeclaredMethod("d");
            if (d.getReturnType() != boolean.class && d.getReturnType() != Boolean.class) {
                return null;
            }
            d.setAccessible(true);
            Object r = d.invoke(inst);             // 静态方法时 inst 被忽略
            if (!(r instanceof Boolean)) {
                return null;
            }
            // d() == true 表示「需要登录」（user_id==0）→ 已登录 = !d()
            return Boolean.valueOf(!((Boolean) r).booleanValue());
        } catch (Throwable t) {
            Log.w("login: ①mb.k#d() 失败，降级到 ②: " + Log.brief(t));
            return null;
        }
    }

    /**
     * 拿 mb.k 的实例：静态无参工厂（b()Lmb/k;）→ 静态字段 → 无参构造。
     * 三个都失败才返回 null（说明这一级不可用，交给 ② ）。
     */
    private static Object instanceOf(Class<?> k) {
        // (a) 静态、零参、返回类型就是 k 的方法（3.5.14 里是 mb.k#b()）
        try {
            Method[] ms = k.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (!Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (m.getParameterTypes().length != 0) {
                    continue;
                }
                if (m.getReturnType() != k) {
                    continue;
                }
                m.setAccessible(true);
                Object o = m.invoke(null);
                if (o != null) {
                    return o;
                }
            }
        } catch (Throwable ignored) {
        }
        // (b) 静态字段，类型是 k
        try {
            Field[] fs = k.getDeclaredFields();
            for (int i = 0; i < fs.length; i++) {
                Field f = fs[i];
                if (!Modifier.isStatic(f.getModifiers()) || f.getType() != k) {
                    continue;
                }
                f.setAccessible(true);
                Object o = f.get(null);
                if (o != null) {
                    return o;
                }
            }
        } catch (Throwable ignored) {
        }
        // (c) 无参构造（mb.k 只有 <init>()V 与合成构造，正常情况走不到这里）
        try {
            Constructor<?> c = k.getDeclaredConstructor();
            c.setAccessible(true);
            return c.newInstance();
        } catch (Throwable ignored) {
        }
        Log.w("login: 拿不到 mb.k 实例（单例/字段/无参构造都失败），降级到 ②");
        return null;
    }

    /* ------------------------------------------------------------ ② prefs token */

    /**
     * 遍历目标 App 的 shared_prefs，找任何「键名含 token 且值非空」的项。
     *
     * @return null = 这一级不可用（没有 Context / 读不到 shared_prefs 目录）
     */
    private static Boolean probeTokenPrefs() {
        Context ctx = sContext;
        if (ctx == null) {
            return null;
        }
        try {
            java.io.File dir = new java.io.File(ctx.getApplicationInfo().dataDir, "shared_prefs");
            String[] names = dir.list();
            if (names == null || names.length == 0) {
                return null;                       // 目录读不到：这一级不算「未登录」，交给 ③
            }
            boolean sawAny = false;
            for (int i = 0; i < names.length; i++) {
                String file = names[i];
                if (file == null || !file.endsWith(".xml")) {
                    continue;
                }
                sawAny = true;
                String prefsName = file.substring(0, file.length() - 4);
                if (State.PREFS_NAME.equals(prefsName)) {
                    continue;                      // 我们自己的 prefs，里面没有登录态
                }
                SharedPreferences sp;
                try {
                    sp = ctx.getSharedPreferences(prefsName, Context.MODE_PRIVATE);
                } catch (Throwable ignored) {
                    continue;
                }
                Map<String, ?> all = sp.getAll();
                if (all == null) {
                    continue;
                }
                for (Map.Entry<String, ?> e : all.entrySet()) {
                    String key = e.getKey();
                    if (key == null) {
                        continue;
                    }
                    String lk = key.toLowerCase(Locale.US);
                    if (lk.indexOf("token") < 0) {
                        continue;
                    }
                    Object v = e.getValue();
                    if (v instanceof String && ((String) v).trim().length() > 0) {
                        // 只记「文件名/键名」，绝不打印值（脱敏）
                        Log.i("login: ②命中 " + prefsName + " 的键 " + key + "（值非空，内容不打印）");
                        return Boolean.TRUE;
                    }
                }
            }
            if (!sawAny) {
                return null;
            }
            return Boolean.FALSE;
        } catch (Throwable t) {
            Log.w("login: ②prefs 扫描失败，降级到 ③: " + Log.brief(t));
            return null;
        }
    }
}
