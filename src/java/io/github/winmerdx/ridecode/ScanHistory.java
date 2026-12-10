/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 「上一次扫描」的跨进程快照（v1.6.0）。设置页入口行右侧那 4 个字（`11/11 通过` /
 *           `1 项异常` / `未扫描`）以及设置面板的「最近扫描」一行都读它。
 * input   : ScanReport（Bootstrap 启动那轮）、ScanRunner.Summary（弹窗那轮，可选）
 * output  : ModulePrefs 里的 5 个键 + 三个给人看的文本（statusText / timeText / meta）
 *
 * 为什么需要它（进程内已经有 ScanReport，为什么还要落盘）
 * ------------------------------------------------------
 * 设置页的入口行是在**用户随时点开设置**时画的，而那时进程可能刚刚冷启动：
 *   * 主进程启动必然跑过一轮扫描（Bootstrap.run）→ ScanReport.get() 有值，直接读它最准；
 *   * 但若用户进设置页时报告还没建好（Bootstrap 还没跑到 / 子进程 / 报告被清），
 *     行上就必须显示**上一次**的结论，而不是一片空白 —— 否则「模块到底生效了没」这个问题
 *     又回到了只能看日志的状态。
 * 所以：**先读进程内的活报告，读不到再读这里落盘的快照**。两份数据的字段语义完全一致
 * （都来自 ScanReport 的同一套计数），不会出现「弹窗说 11/11、设置页说 1 项异常」这种打脸。
 *
 * 三条纪律
 * --------
 *   * 写失败一律吞掉（prefs 坏掉不能让设置页崩，更不能影响扫描本身）。
 *   * total==0 的轮次**不写**：把一份「0/0 通过」盖到好数据上比没有更糟。
 *   * 只写计数与文本，不写任何 token / 用户数据（诊断信息里也只有版本号与检查项）。
 */
package io.github.winmerdx.ridecode;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class ScanHistory {

    /** 通过项数（= total - failed）。 */
    private static final String K_PASSED = "lastScanPassed";

    /** 本轮目标表项数。 */
    private static final String K_TOTAL = "lastScanTotal";

    /** 真正的失败项数（可选未命中 / 常量关闭都不算）。 */
    private static final String K_FAILED = "lastScanFailed";

    /** 落盘时刻（毫秒）。 */
    private static final String K_AT = "lastScanAt";

    /** 一行元信息：`modern · API 102 · 目标 3.5.14(111)`。 */
    private static final String K_META = "lastScanMeta";

    private static final String TIME_PATTERN = "MM-dd HH:mm";
    private static final String FULL_PATTERN = "yyyy-MM-dd HH:mm:ss";

    private ScanHistory() {
    }

    /* ------------------------------------------------------------ 写入 */

    /** Bootstrap 启动那轮扫描之后调用（只主进程写，见 Bootstrap.recordScanHealth）。 */
    public static void record(ScanReport r) {
        if (r == null) {
            return;
        }
        try {
            int total = r.entries().size();
            if (total <= 0) {
                return;                        // 空的轮次不覆盖已有结论
            }
            int failed = r.failures().size();
            int passed = total - failed;
            if (passed < 0) {
                passed = 0;
            }
            String meta = r.backend + " · API " + r.apiVersion
                    + " · 目标 " + r.appVersionName + "(" + r.appVersionCode + ")";
            store(passed, total, failed, meta);
            Log.i("history: 最近扫描已落盘 " + passed + "/" + total + " 通过，失败 " + failed);
        } catch (Throwable t) {
            Log.w("history: 写扫描快照失败（已忽略）: " + Log.brief(t));
        }
    }

    /** 弹窗那轮扫描之后调用（ScanRunner.Summary 直接给计数，不必再从 report 数一遍）。 */
    public static void record(ScanRunner.Summary s) {
        if (s == null || s.total <= 0) {
            return;
        }
        try {
            store(s.passed, s.total, s.failed, s.metaText());
        } catch (Throwable t) {
            Log.w("history: 写扫描快照失败（已忽略）: " + Log.brief(t));
        }
    }

    private static void store(int passed, int total, int failed, String meta) {
        ModulePrefs.putInt(K_PASSED, passed);
        ModulePrefs.putInt(K_TOTAL, total);
        ModulePrefs.putInt(K_FAILED, failed);
        ModulePrefs.putLong(K_AT, System.currentTimeMillis());
        ModulePrefs.putString(K_META, meta == null ? "" : meta);
    }

    /* ------------------------------------------------------------ 读取 */

    public static boolean hasRecord() {
        return ModulePrefs.getInt(K_TOTAL, 0) > 0;
    }

    public static int passed() {
        return ModulePrefs.getInt(K_PASSED, 0);
    }

    public static int total() {
        return ModulePrefs.getInt(K_TOTAL, 0);
    }

    public static int failed() {
        return ModulePrefs.getInt(K_FAILED, 0);
    }

    public static long atMs() {
        return ModulePrefs.getLong(K_AT, 0L);
    }

    public static String meta() {
        return ModulePrefs.getString(K_META, "");
    }

    /* ------------------------------------------------------------ 给人看的三段文本 */

    /**
     * 入口行右侧那 4~6 个字。
     *
     * **优先读进程内的活报告**（那一定是最新一次，包括用户刚在设置面板里点的「重新扫描」）；
     * 活报告没有才回落到落盘快照；两者都没有 → `未扫描`。
     */
    public static String statusText() {
        try {
            ScanReport r = ScanReport.get();
            if (r != null) {
                int total = r.entries().size();
                if (total > 0) {
                    int failed = r.failures().size();
                    if (failed > 0) {
                        return failed + " 项异常";
                    }
                    int passed = total - failed;
                    return passed + "/" + total + " 通过";
                }
            }
        } catch (Throwable t) {
            Log.w("history: 读活报告失败（回落落盘快照）: " + Log.brief(t));
        }
        if (!hasRecord()) {
            return "未扫描";
        }
        if (failed() > 0) {
            return failed() + " 项异常";
        }
        return passed() + "/" + total() + " 通过";
    }

    /** `12-07 12:31`；没记录过 → `—`。 */
    public static String timeText() {
        long at = atMs();
        if (at <= 0L) {
            return "—";
        }
        return format(at, TIME_PATTERN);
    }

    /** `2026-12-07 12:31:05`（复制诊断信息里用全格式）。 */
    public static String timeFullText() {
        long at = atMs();
        if (at <= 0L) {
            return "—";
        }
        return format(at, FULL_PATTERN);
    }

    /** `modern · API 102 · 目标 3.5.14(111)`；没记录过 → `—`。 */
    public static String metaOrDash() {
        String m = meta();
        return m == null || m.length() == 0 ? "—" : m;
    }

    private static String format(long ms, String pattern) {
        try {
            return new SimpleDateFormat(pattern, Locale.US).format(new Date(ms));
        } catch (Throwable t) {
            return "—";
        }
    }
}
