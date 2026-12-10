/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 全模块唯一日志出口。两个 sink：android.util.Log（永远存在）+ 框架日志（可能不存在）。
 * input   : 无
 * output  : logcat（TAG=HZPT）+ LSPosed/npatch 的模块日志
 *
 * 纪律（构建指南 ⑤-b / 避坑 #22）：
 *   catch 块里只允许出现「一定存在」的东西。android.util.Log 是 boot 类，永远在；
 *   框架日志走 HookApi（已 try/catch + 空实现降级），所以这里的兜底路径不可能再抛一次。
 *   本类不 import de.robv.*，也不 import io.github.libxposed.*。
 */
package io.github.winmerdx.ridecode;

public final class Log {

    /** adb logcat -s HZPT */
    public static final String TAG = "HZPT";

    /* android.util.Log 的优先级常量，避免在这里 import Android（离线可编译/可测）。 */
    private static final int INFO = 4;
    private static final int WARN = 5;
    private static final int ERROR = 6;

    private Log() {
    }

    public static void i(String msg) {
        emit(INFO, "HZPT: " + msg, null);
    }

    public static void w(String msg) {
        emit(WARN, "HZPT WARN: " + msg, null);
    }

    public static void e(String msg) {
        emit(ERROR, "HZPT ERROR: " + msg, null);
    }

    public static void e(String msg, Throwable t) {
        emit(ERROR, "HZPT ERROR: " + msg, t);
    }

    /* ---------------------------------------------------------------- internals */

    private static void emit(int level, String line, Throwable t) {
        String text = line == null ? "null" : line;
        // sink 1：logcat。用反射拿 android.util.Log，使本类在纯 JVM 上也能加载（离线自检用）。
        try {
            java.lang.reflect.Method m = logcat(level);
            if (m != null) {
                if (t == null) {
                    m.invoke(null, TAG, text);
                } else {
                    m.invoke(null, TAG, text + " -> " + t);
                }
            }
        } catch (Throwable ignored) {
            // 日志失败绝不向上传播
        }
        // sink 2：框架日志（LSPosed 模块日志 / npatch 日志）。未注入时是空操作。
        try {
            HookApi.log(level, text, t);
        } catch (Throwable ignored) {
            // 同上
        }
    }

    private static java.lang.reflect.Method logcat(int level) {
        String name = level >= ERROR ? "e" : (level >= WARN ? "w" : "i");
        try {
            return Class.forName("android.util.Log").getMethod(name, String.class, String.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 供 ScanReport 等拼文本用：把异常压成一行，避免多行污染弹窗。 */
    public static String brief(Throwable t) {
        if (t == null) {
            return "null";
        }
        String m = t.getMessage();
        String s = t.getClass().getSimpleName() + (m == null ? "" : ": " + m);
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    /** 供日志/弹窗用：把任意返回值压成一行。 */
    public static String brief(Object o) {
        if (o == null) {
            return "null";
        }
        if (o instanceof String) {
            String s = (String) o;
            return s.length() > 80 ? "\"" + s.substring(0, 80) + "…\"" : "\"" + s + "\"";
        }
        if (o instanceof Throwable) {
            return brief((Throwable) o);
        }
        String s = String.valueOf(o);
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }
}
