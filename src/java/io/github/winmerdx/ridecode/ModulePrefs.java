/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 模块偏好的唯一存储层（v1.5.0）。三个开关，全部落在**目标 App 自己的** prefs 里。
 * input   : 目标进程的 Context（Bootstrap.run 最早一次 install）
 * output  : scanPopupEnabled / injectToastEnabled / bgRestartToastEnabled
 *
 * 为什么要有这一层（而不是继续用 State 里零散的 boolean 字段）
 * ----------------------------------------------------------
 * 1) 下一个任务要做「应用内设置页」，它必须复用**同一套**键与语义。把键、默认值、读写方式
 *    收在一个类里，设置页就只需要 ModulePrefs.get / set，不必知道 prefs 文件名。
 * 2) 门控点分布在最快的路径上：T1-G 的 `mb.j#c()` 每次 onStart 都可能命中。
 *    指南 §7.2 的纪律是「per-call 门控不能每次读盘」—— 所以这里带 **≤500ms 的进程内缓存**：
 *    点开设置切开关 → 最多半秒后全进程生效，而热路径上一次读盘都不做。
 *
 * 三条纪律
 * --------
 *   * 读失败一律 **fail-open**：返回调用方给的 default（默认全 true）。开关坏掉也绝不能让
 *     A/B/G 的核心功能跟着失效（铁律：失败即放行）。
 *   * 首次运行把三个键全部写一遍（值 = 默认值）：设置页才能「读到真实状态」而不是「键不存在」。
 *   * 只在注入进程里读写 —— 和 State 同一个 prefs 文件，跨 uid 同步问题不存在（见 State 的头注释）。
 */
package io.github.winmerdx.ridecode;

import android.content.Context;
import android.content.SharedPreferences;

public final class ModulePrefs {

    /**
     * 与 State 同一个 prefs 文件：换名字等于把所有用户当成首次安装，还会丢掉 installId。
     *
     * v1.7.0：`State` 里原来那两个「弹窗开关」的转发方法与键名已删除，这里成为该开关的
     * 唯一定义（`KEY_SCAN_POPUP`）；State 只保留 installId / 时间戳 / 健康度这几样。
     */
    public static final String PREFS_NAME = State.PREFS_NAME;

    /* ------------------------------------------------------------ 三个键（设置页直接用） */

    /** 启动时是否弹「方法扫描」弹窗。 */
    public static final String KEY_SCAN_POPUP = "scanPopupEnabled";

    /** 注入成功/失败的那条 Toast。 */
    public static final String KEY_INJECT_TOAST = "injectToastEnabled";

    /**
     * 「已阻止后台超时重启」那条 Toast。
     *
     * **T1-G 本身没有开关**（v1.0.0 定稿）：阻断后台超时重启是模块的核心能力，
     * 装上就该生效，不该让用户有机会把它关掉、然后误以为模块坏了。
     * 所以内部版那个「阻断开关」的键与门控在 v1.0.0 里被**整条删除**（见 docs/14），
     * 只剩「弹不弹那条提示」这一个无关痛痒的选择。
     */
    public static final String KEY_BG_RESTART_TOAST = "bgRestartToastEnabled";

    /** 新键一律加在这里（顺序 = 日志与默认值的顺序）。 */
    private static final String[] KEYS = {
            KEY_SCAN_POPUP, KEY_INJECT_TOAST, KEY_BG_RESTART_TOAST
    };

    /** 与 KEYS 一一对应的默认值。全 true：装上就该工作，不需要用户先做任何事。 */
    private static final boolean[] DEFAULTS = { true, true, true };

    /** 缓存有效期（指南 §7.2：≤500ms）。 */
    private static final long CACHE_TTL_MS = 500L;

    private static volatile SharedPreferences sSp;

    private static volatile boolean sDefaultsWritten;

    private static final java.util.concurrent.ConcurrentHashMap<String, Node> CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Node>();

    private ModulePrefs() {
    }

    /* ------------------------------------------------------------ 安装 */

    /**
     * 拿到 prefs 并把缺失的键写成默认值。幂等，可以在任何时刻重复调用。
     *
     * **刻意容忍失败**：v1.1.1 的教训是 `attachBaseContext` 阶段 `mBase` 还没赋上，
     * 那时调 `getSharedPreferences` 会 NPE。这里 catch 住直接返回，调用方拿 default，
     * 等 Application.onCreate 之后 Bootstrap 会再 install 一次（那次一定成功）。
     */
    public static void install(Context ctx) {
        if (ctx == null) {
            return;
        }
        if (sSp != null) {
            writeDefaults();
            return;
        }
        synchronized (ModulePrefs.class) {
            if (sSp != null) {
                return;
            }
            Context app = ctx;
            try {
                Context c = ctx.getApplicationContext();
                if (c != null) {
                    app = c;
                }
            } catch (Throwable ignored) {
                // attachBaseContext 阶段：拿不到 application context 就用传进来的这个
            }
            try {
                sSp = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            } catch (Throwable t) {
                Log.w("prefs: 取 SharedPreferences 失败（本次全部走默认值）: " + Log.brief(t));
                return;
            }
            writeDefaults();
        }
    }

    /** 没有 install 过就从 Bootstrap 的 Context 兜底装一次。返回是否可用。 */
    private static boolean ensure() {
        if (sSp != null) {
            return true;
        }
        install(Bootstrap.context());
        return sSp != null;
    }

    /**
     * 首次运行写入三个默认值（键已存在就不动）。
     *
     * 为什么要写：设置页要显示「开关现在是开还是关」，键不存在的话只能靠代码默认值猜；
     * 写一遍之后 prefs 里就是事实。
     */
    private static void writeDefaults() {
        if (sDefaultsWritten) {
            return;
        }
        SharedPreferences sp = sSp;
        if (sp == null) {
            return;
        }
        try {
            SharedPreferences.Editor e = null;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < KEYS.length; i++) {
                if (sp.contains(KEYS[i])) {
                    continue;
                }
                if (e == null) {
                    e = sp.edit();
                }
                e.putBoolean(KEYS[i], DEFAULTS[i]);
                sb.append(i == 0 ? "" : " ").append(KEYS[i]).append('=').append(DEFAULTS[i]);
            }
            if (e != null) {
                e.apply();
                Log.i("prefs: 首次运行写入默认值 -> " + sb);
            }
            sDefaultsWritten = true;
        } catch (Throwable t) {
            Log.w("prefs: 写默认值失败（已忽略，读取仍走默认值）: " + Log.brief(t));
        }
    }

    /* ------------------------------------------------------------ 读写 */

    /**
     * 读一个开关。带 ≤500ms 进程内缓存；读不到 prefs 时返回 def（fail-open）。
     *
     * @param key 上面三个 KEY_* 之一（也接受设置页自定义的 bool 键）
     * @param def 读不到/读失败时的值
     */
    public static boolean get(String key, boolean def) {
        if (key == null) {
            return def;
        }
        SharedPreferences sp = sSp;
        if (sp == null && !ensure()) {
            return def;                            // 本进程还没有 prefs：走默认
        }
        sp = sSp;
        if (sp == null) {
            return def;
        }
        long now = System.currentTimeMillis();
        Node cached = CACHE.get(key);
        if (cached != null && now - cached.at <= CACHE_TTL_MS) {
            return cached.value;
        }
        boolean v;
        try {
            v = sp.getBoolean(key, def);
        } catch (Throwable t) {
            Log.w("prefs: 读 " + key + " 失败（用默认 " + def + "）: " + Log.brief(t));
            v = def;
        }
        CACHE.put(key, new Node(v, now));
        return v;
    }

    /** 写一个开关：落盘 + **立刻**刷新缓存（设置页切完马上生效，不用等 TTL）。 */
    public static void set(String key, boolean value) {
        if (key == null) {
            return;
        }
        if (sSp == null && !ensure()) {
            return;
        }
        SharedPreferences sp = sSp;
        if (sp == null) {
            return;
        }
        try {
            sp.edit().putBoolean(key, value).apply();
        } catch (Throwable t) {
            Log.w("prefs: 写 " + key + " 失败（已忽略）: " + Log.brief(t));
            return;
        }
        CACHE.put(key, new Node(value, System.currentTimeMillis()));
        Log.i("prefs: " + key + " = " + value);
    }

    /* ------------------------------------------------------------ 非布尔值（v1.6.0） */

    /*
     * 设置页要存两样**不是开关**的东西：上一次扫描的计数快照（ScanHistory）与一点文本元信息。
     * 它们和三个开关放在同一个 prefs 文件里（同一个进程、同一套 fail-open 纪律），
     * 但**不进 KEYS/DEFAULTS**：那两张表是「三个开关」的事实来源，
     * 混进非布尔键会让首次运行写默认值那段逻辑变得含义不明（boolean 表写不了字符串）。
     *
     * 不走 500ms 缓存：这几个值只在打开设置页/画入口行时读一次，
     * 缓存省不了什么，反而会引入「刚写的读不到」这种最难查的时序问题。
     */

    /** 读一个字符串；读不到/读失败返回 def（fail-open）。 */
    public static String getString(String key, String def) {
        if (key == null) {
            return def;
        }
        if (sSp == null && !ensure()) {
            return def;
        }
        SharedPreferences sp = sSp;
        if (sp == null) {
            return def;
        }
        try {
            String v = sp.getString(key, def);
            return v == null ? def : v;
        } catch (Throwable t) {
            Log.w("prefs: 读 " + key + " 失败（用默认值）: " + Log.brief(t));
            return def;
        }
    }

    /** 写一个字符串（落盘 + 立即可读）。 */
    public static void putString(String key, String value) {
        if (key == null) {
            return;
        }
        if (sSp == null && !ensure()) {
            return;
        }
        SharedPreferences sp = sSp;
        if (sp == null) {
            return;
        }
        try {
            sp.edit().putString(key, value == null ? "" : value).apply();
        } catch (Throwable t) {
            Log.w("prefs: 写 " + key + " 失败（已忽略）: " + Log.brief(t));
        }
    }

    public static int getInt(String key, int def) {
        if (key == null) {
            return def;
        }
        if (sSp == null && !ensure()) {
            return def;
        }
        SharedPreferences sp = sSp;
        if (sp == null) {
            return def;
        }
        try {
            return sp.getInt(key, def);
        } catch (Throwable t) {
            Log.w("prefs: 读 " + key + " 失败（用默认值）: " + Log.brief(t));
            return def;
        }
    }

    public static void putInt(String key, int value) {
        if (key == null) {
            return;
        }
        if (sSp == null && !ensure()) {
            return;
        }
        SharedPreferences sp = sSp;
        if (sp == null) {
            return;
        }
        try {
            sp.edit().putInt(key, value).apply();
        } catch (Throwable t) {
            Log.w("prefs: 写 " + key + " 失败（已忽略）: " + Log.brief(t));
        }
    }

    public static long getLong(String key, long def) {
        if (key == null) {
            return def;
        }
        if (sSp == null && !ensure()) {
            return def;
        }
        SharedPreferences sp = sSp;
        if (sp == null) {
            return def;
        }
        try {
            return sp.getLong(key, def);
        } catch (Throwable t) {
            Log.w("prefs: 读 " + key + " 失败（用默认值）: " + Log.brief(t));
            return def;
        }
    }

    public static void putLong(String key, long value) {
        if (key == null) {
            return;
        }
        if (sSp == null && !ensure()) {
            return;
        }
        SharedPreferences sp = sSp;
        if (sp == null) {
            return;
        }
        try {
            sp.edit().putLong(key, value).apply();
        } catch (Throwable t) {
            Log.w("prefs: 写 " + key + " 失败（已忽略）: " + Log.brief(t));
        }
    }

    /* ------------------------------------------------------------ 三个门控（调用点只读这里） */

    /** 启动时弹不弹扫描结果（默认 true）。 */
    public static boolean scanPopup() {
        return get(KEY_SCAN_POPUP, true);
    }

    /** 注入成功/失败 Toast（默认 true）。 */
    public static boolean injectToast() {
        return get(KEY_INJECT_TOAST, true);
    }

    /*
     * v1.0.0：内部版那个「阻断后台超时重启」开关的键与读取方法已整条删除 ——
     * 阻断是核心能力，不提供关闭入口（见 HookImpl.gSuppressRestart 与 docs/14）。
     */

    /** 阻断时那条「已阻止后台超时重启」Toast（默认 true；关掉只静音，不影响阻断本身）。 */
    public static boolean bgRestartToast() {
        return get(KEY_BG_RESTART_TOAST, true);
    }

    /* ------------------------------------------------------------ 诊断 */

    /** 一行三个开关（进日志：用户反馈「某功能没生效」时先看这行）。 */
    public static String describe() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < KEYS.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(KEYS[i]).append('=').append(get(KEYS[i], DEFAULTS[i]));
        }
        return sb.toString();
    }

    /** 缓存条目：值 + 读到的时刻。不可变，换新对象而不是改字段（并发读不用锁）。 */
    private static final class Node {

        final boolean value;
        final long at;

        Node(boolean value, long at) {
            this.value = value;
            this.at = at;
        }
    }
}
