/*
 * project : hzpt-ridecode (LSPosed / npatch module for com.dtdream.publictransit)
 * purpose : 运行期自愈 —— 目标 App 一升级，就在这里按**结构指纹**把挂钩点重新定位出来，
 *           结果按 versionCode 缓存进 prefs；下次同一个版本直接读缓存。
 *           效果：App 换版本不再需要重新编译模块（只要指纹还能认出实现形态）。
 * input   : Context（目标 App 的）+ 目标 App 的 versionCode（Bootstrap.fillAppVersion 之后才知道）
 * output  : ModulePrefs 里的 heal.<code>.* 映射；供 Targets/Hooker 查候选类名与 A 层参数类型
 * note    : 三条铁律：
 *           1) 全程 try/catch —— 自愈失败只意味着「退回版本表 + 别名」，绝不影响注入；
 *           2) 只在后台线程跑一次（每版本一次），扫描预算受 DexIndex 的 marker 过滤保护；
 *           3) 结果只是**候选的第一顺位**，不是唯一来源：没命中就继续按表/别名找。
 */
package io.github.winmerdx.ridecode;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class SelfHeal {

    /** 指纹标记：只解析含这些字面量的 dex（10 个里通常 1~2 个）。 */
    private static final String[] MARKERS = {
            "background_time", "show_splash_interval_time", "onProfileSignOff"};

    private static final String KEY_PREFIX = "heal.";

    /**
     * 缓存命名空间：**目标 App versionCode + 本模块版本**。
     * 目标 App 换版本 → 重算（这是自愈的本职）；模块自身换版本 → 也重算（新版可能有新指纹/新解析器，
     * 不能拿旧结果糊弄）。两者都稳定时直接读缓存，不重复扫 dex。
     */
    private static String ns(int code) {
        return KEY_PREFIX + BuildInfo.VERSION_NAME + "." + code + ".";
    }

    private static volatile int sDoneCode = -1;
    private static volatile boolean sRunning;
    private static volatile String sStatus = "待定（首轮扫描后决定）";

    private SelfHeal() {
    }

    /* ------------------------------------------------------------------ 查询口 */

    /** 自愈给出的类名（没有就是 null）。 */
    public static String classNameFor(String targetId, int appVersionCode) {
        if (appVersionCode <= 0 || targetId == null) {
            return null;
        }
        try {
            return emptyToNull(ModulePrefs.getString(ns(appVersionCode) + "class." + targetId, null));
        } catch (Throwable t) {
            return null;
        }
    }

    /** 自愈给出的 T1-A 参数类型（例如 hb.x）；没有就是 null。 */
    public static String paramFor(String targetId, int appVersionCode) {
        if (appVersionCode <= 0 || targetId == null) {
            return null;
        }
        try {
            return emptyToNull(ModulePrefs.getString(ns(appVersionCode) + "param." + targetId, null));
        } catch (Throwable t) {
            return null;
        }
    }

    /** 面板/日志里的一行：`自愈 ok(G=lb.j,L=lb.k) 812ms` / `自愈 跳过(已有映射)` / `自愈 失败: …` */
    public static String statusText() {
        return sStatus;
    }

    /** 首轮扫描全命中时由 Bootstrap 调用：记一句状态，别再跑扫描。 */
    public static void markSkipped(String why) {
        sStatus = "跳过(" + why + ")";
    }

    /* ------------------------------------------------------------------ 触发 */

    /**
     * 幂等触发：同一个 versionCode 只跑一次；已在跑就不重复起线程。
     *
     * @param code 目标 App 的 versionCode（<=0 时直接放弃）
     */
    public static void ensure(final Context ctx, final int code) {
        if (ctx == null || code <= 0) {
            sStatus = "跳过(无版本号)";
            return;
        }
        if (sDoneCode == code) {
            return;
        }
        if (sRunning) {
            return;
        }
        String cached = ModulePrefs.getString(ns(code) + "status", null);
        if (cached != null && cached.length() > 0) {
            sStatus = cached;
            sDoneCode = code;
            Log.i("heal: 本版本已有映射（" + cached + "），不再重扫");
            return;
        }
        sRunning = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    runResolve(ctx, code);
                } catch (Throwable x) {
                    sStatus = "失败: " + Log.brief(x);
                    Log.w("heal: " + sStatus);
                } finally {
                    sRunning = false;
                    sDoneCode = code;
                }
            }
        }, "hzpt-selfheal");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /* ------------------------------------------------------------------ 解析 */

    private static void runResolve(Context ctx, int code) {
        long started = System.currentTimeMillis();
        File apk;
        try {
            apk = new File(ctx.getPackageManager()
                    .getApplicationInfo(Targets.TARGET_PACKAGE, 0).sourceDir);
        } catch (Throwable t) {
            sStatus = "失败(拿不到 APK): " + Log.brief(t);
            Log.w("heal: " + sStatus);
            return;
        }
        File origin = DexIndex.resolveOriginApk(apk, ctx.getCacheDir());
        boolean temp = !origin.equals(apk);
        Map<String, DexIndex.ClassInfo> index;
        try {
            index = DexIndex.parse(origin, MARKERS);
        } catch (Throwable t) {
            sStatus = "失败(解析 dex): " + Log.brief(t);
            Log.w("heal: " + sStatus);
            return;
        } finally {
            // 抽出来的 origin.apk 有 100+ MB：解析完立刻删，别让它常驻目标 App 的 cache。
            if (temp) {
                try {
                    origin.delete();
                } catch (Throwable ignored) {
                }
            }
        }
        if (index.isEmpty()) {
            sStatus = "失败(索引为空)";
            Log.w("heal: " + sStatus);
            return;
        }

        List<String> found = new ArrayList<String>();

        // ---- T1-G：background_time + show_splash_interval_time 同现的类，且带零参 void 方法
        String g = null;
        for (DexIndex.ClassInfo ci : index.values()) {
            if (ci.literals.contains("background_time")
                    && ci.literals.contains("show_splash_interval_time")
                    && ci.hasZeroArgVoidWithCode()) {
                if (g == null || ci.desc.compareTo(g) < 0) {
                    g = ci.desc;                    // 多个候选时取字典序最小的（稳定、可复现）
                }
            }
        }
        if (g != null) {
            put(code, "class.G.bg.splash.restart", dotted(g));
            found.add("G=" + dotted(g));
        }

        // ---- 登录门：d()Z + 静态工厂返回自身 + 调用了 onProfileSignOff
        for (DexIndex.ClassInfo ci : index.values()) {
            if (ci.hasMethod("d", "Z", "") && ci.hasStaticSelfFactory()
                    && ci.invokedNames.contains("onProfileSignOff")) {
                put(code, "class.L", dotted(ci.desc));
                found.add("L=" + dotted(ci.desc));
                break;
            }
        }

        // ---- T1-A：稳定宿主类上的 onEventMainThread，挑「参数类型只有一个 boolean 字段」的那个
        String[][] hosts = {
                {"A.event.expiry", "CarYardsActivity"},
                {"A.event.expiry.paybus", "PayBusCodeActivity"},
                {"A.event.expiry.buscode", "BusCodeFragment"}};
        for (int i = 0; i < hosts.length; i++) {
            String id = hosts[i][0];
            String host = hosts[i][1];
            for (DexIndex.ClassInfo ci : index.values()) {
                if (!simple(ci.desc).equals(host)) {
                    continue;
                }
                String param = pickEventParam(index, ci);
                if (param != null) {
                    put(code, "param." + id, dotted(param));
                    found.add("A=" + dotted(param));
                }
            }
        }

        long ms = System.currentTimeMillis() - started;
        sStatus = found.isEmpty()
                ? "完成但未命中（退回表/别名） " + ms + "ms"
                : "ok(" + join(found) + ") " + ms + "ms";
        ModulePrefs.putString(KEY_PREFIX + code + ".status", sStatus);
        Log.i("heal: " + sStatus);
    }

    /** 在宿主类的 onEventMainThread 里挑一个「参数类型只有一个 boolean 实例字段」的（即过期事件载荷）。 */
    private static String pickEventParam(Map<String, DexIndex.ClassInfo> index,
                                         DexIndex.ClassInfo host) {
        for (int i = 0; i < host.methods.size(); i++) {
            String[] m = host.methods.get(i);
            if (!"onEventMainThread".equals(m[0]) || m[2].indexOf(',') >= 0) {
                continue;
            }
            DexIndex.ClassInfo pc = index.get(m[2]);
            if (pc == null) {
                // 参数类可能落在没被 marker 命中的 dex 里：仍然优先用它（名字本身就有信息量），
                // 但排在「已确认只有一个布尔字段」的候选之后 —— 这里先记下备选。
                continue;
            }
            if (pc.boolFields == 1) {
                return m[2];
            }
        }
        for (int i = 0; i < host.methods.size(); i++) {
            String[] m = host.methods.get(i);
            if (!"onEventMainThread".equals(m[0]) || m[2].indexOf(',') >= 0) {
                continue;
            }
            if (index.get(m[2]) == null) {
                return m[2];                        // 备选：类型索引里没有它，就直接用宿主声明里的名字
            }
        }
        return null;
    }

    /* ------------------------------------------------------------------ 工具 */

    private static void put(int code, String suffix, String value) {
        try {
            ModulePrefs.putString(ns(code) + suffix, value);
        } catch (Throwable ignored) {
        }
    }

    private static String dotted(String desc) {
        if (desc == null) {
            return null;
        }
        if (desc.startsWith("L") && desc.endsWith(";")) {
            String body = desc.substring(1, desc.length() - 1);
            return body.replace('/', '.');
        }
        return desc;
    }

    private static String simple(String desc) {
        String d = dotted(desc);
        if (d == null) {
            return "?";
        }
        int dot = d.lastIndexOf('.');
        return dot < 0 ? d : d.substring(dot + 1);
    }

    private static String emptyToNull(String s) {
        return s == null || s.length() == 0 ? null : s;
    }

    private static String join(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(parts.get(i));
        }
        return sb.toString();
    }
}
