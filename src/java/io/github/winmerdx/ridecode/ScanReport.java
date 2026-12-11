/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 扫描结果模型 + 进程内单例 + 人类可读文本（弹窗与日志共用同一份事实）
 * input   : Hooker 每挂完一项调用 put(Entry)；Bootstrap 补环境探针与登录态
 * output  : ScanDialog / ScanRunner 的正文；Log 的一行摘要
 *
 * v1.5.0 增补：每一项除了 status，还带两个**给人看**的字段
 * ------------------------------------------------------
 *   reason  —— 机器可判的原因码（类不存在 / 方法不存在 / 挂钩失败 / 常量关闭 / 可选未命中 …）
 *   advice  —— 一句「可能原因 + 建议」（App 可能已更新？这一页还没加载？）
 * 老构造函数全部保留（reason/advice 由 status+optional 推导），所以 Hooker 之外的
 * 调用点（Trace 追踪点）一个字都不用改。
 *
 * 为什么要有这个类
 * ----------------
 * 「模块到底生效了没有」不能靠感觉。弹窗和日志必须读**同一份**结构化事实，
 * 否则用户看到的和日志里写的会不一致，排查时互相打脸。
 *
 * 状态用 int 常量而不是 enum（避坑 #6：部分 d8 对 enum 跨进程状态处理不稳，
 * 这里虽然只在单进程用，但保持全模块一致，不留第二种写法）。
 */
package io.github.winmerdx.ridecode;

import java.util.ArrayList;
import java.util.List;

public final class ScanReport {

    /* ------------------------------------------------------------ 单项状态 */

    /** 找到并成功挂钩。弹窗显示 ✅FOUND。 */
    public static final int STATUS_HOOKED = 1;

    /** 找到方法但没能挂钩（框架拒绝/异常）。弹窗显示 ⚠ERROR。 */
    public static final int STATUS_FOUND = 2;

    /** 类或方法没找到（App 可能更新了）。弹窗显示 ❌MISSING / ⚠OPTIONAL-MISSING。 */
    public static final int STATUS_MISSING = 3;

    /** 挂钩过程抛异常。弹窗显示 ⚠ERROR。 */
    public static final int STATUS_ERROR = 4;

    /** 可选项目未命中，或非主进程跳过。不算失败。 */
    public static final int STATUS_SKIPPED = 5;

    /** 目标表里 enabled=false：本次构建刻意不挂（不算失败）。 */
    public static final int STATUS_DISABLED = 6;

    /* ------------------------------------------------------------ 原因码（v1.5.0） */

    /** 没出问题（已挂钩 / 已找到）。 */
    public static final int REASON_OK = 0;

    /** `Class.forName` 失败：类不存在（App 升级后改名/移除）。 */
    public static final int REASON_CLASS_MISSING = 1;

    /** 类在，但签名不匹配（附我们期望的签名）。 */
    public static final int REASON_METHOD_MISSING = 2;

    /** 方法找到了，框架拒绝挂钩或挂钩时抛异常（附异常简写）。 */
    public static final int REASON_HOOK_FAILED = 3;

    /** 常量关闭（`Targets.ENABLE_* = false`）：本次构建刻意不挂。 */
    public static final int REASON_DISABLED = 4;

    /** optional=true 的项未命中：**不算失败**，折叠成一行。 */
    public static final int REASON_OPTIONAL_MISS = 5;

    /** 非主进程 / 按策略跳过。 */
    public static final int REASON_SKIPPED = 6;

    /** 反射或框架内部异常（不是「没找到」，是「找的过程出错了」）。 */
    public static final int REASON_INTERNAL = 7;

    /** 一项的结果。 */
    public static final class Entry {

        public final String id;

        /** 层号：T1-A / T1-B / T1-G / PROBE / TRACE。 */
        public final String layer;

        /** 一句话说明（弹窗里紧跟层号）。 */
        public final String title;

        public final String signature;
        public final String expectation;
        public final boolean optional;

        /** true = 决定「模块是否生效」的项（A/B 两层）。 */
        public final boolean primary;

        public final int status;
        public final String detail;
        public final long atMs;

        /** 原因码（REASON_*，v1.5.0）。 */
        public final int reason;

        /** 一句「可能原因 + 建议」（v1.5.0）。只在失败项上有意义，其余为空串。 */
        public final String advice;

        public Entry(String id, String layer, String title, String signature, String expectation,
                     boolean optional, boolean primary, int status, String detail,
                     int reason, String advice) {
            this.id = id;
            this.layer = layer == null ? "—" : layer;
            this.title = title == null ? id : title;
            this.signature = signature == null ? "?" : signature;
            this.expectation = expectation == null ? "" : expectation;
            this.optional = optional;
            this.primary = primary;
            this.status = status;
            this.detail = detail == null ? "" : detail;
            this.reason = reason;
            this.advice = advice == null ? "" : advice;
            this.atMs = System.currentTimeMillis();
        }

        public Entry(String id, String layer, String title, String signature, String expectation,
                     boolean optional, boolean primary, int status, String detail) {
            this(id, layer, title, signature, expectation, optional, primary, status, detail,
                    reasonOf(status, optional), adviceOf(status, optional));
        }

        /** status + optional → 原因码（老调用点的兜底推导）。 */
        private static int reasonOf(int status, boolean optional) {
            switch (status) {
                case STATUS_HOOKED:
                case STATUS_FOUND:
                    return REASON_OK;
                case STATUS_MISSING:
                    return optional ? REASON_OPTIONAL_MISS : REASON_METHOD_MISSING;
                case STATUS_DISABLED:
                    return REASON_DISABLED;
                case STATUS_ERROR:
                    return REASON_HOOK_FAILED;
                case STATUS_SKIPPED:
                default:
                    return REASON_SKIPPED;
            }
        }

        private static String adviceOf(int status, boolean optional) {
            switch (status) {
                case STATUS_MISSING:
                    return optional ? "" : "App 可能已更新，请反馈版本号";
                case STATUS_ERROR:
                    return "框架侧异常，重启 App 再试；仍失败请附日志反馈";
                case STATUS_DISABLED:
                    return "本次构建刻意关闭（Targets.ENABLE_* = false），不是故障";
                case STATUS_SKIPPED:
                    return "非主进程 / 按策略跳过，不影响使用";
                default:
                    return "";
            }
        }

        /** 人类可读的一句话原因（弹窗失败项第一行缩进文案）。 */
        public String reasonText() {
            switch (reason) {
                case REASON_CLASS_MISSING:
                    return "类不存在：" + (detail.length() > 0 ? detail : signature);
                case REASON_METHOD_MISSING:
                    return "方法不存在：" + (detail.length() > 0 ? detail : "期望 " + signature);
                case REASON_HOOK_FAILED:
                    return "挂钩失败：" + (detail.length() > 0 ? detail : "框架拒绝");
                case REASON_DISABLED:
                    return "常量关闭（ENABLE_* = false）";
                case REASON_OPTIONAL_MISS:
                    return "可选未命中：" + (detail.length() > 0 ? detail : "按设计可缺");
                case REASON_SKIPPED:
                    return "已跳过" + (detail.length() > 0 ? "：" + detail : "");
                case REASON_INTERNAL:
                    return "内部异常：" + detail;
                case REASON_OK:
                default:
                    return detail.length() > 0 ? detail : "已挂钩";
            }
        }

        /** 是不是「真的失败」（可选未命中 / 常量关闭 / 跳过 都不算）。 */
        public boolean isFailure() {
            if (optional) {
                return false;
            }
            return status == STATUS_MISSING || status == STATUS_ERROR;
        }

        public String glyph() {
            switch (status) {
                case STATUS_HOOKED:
                    return "✅";
                case STATUS_FOUND:
                    return "⚠️";
                case STATUS_MISSING:
                    return optional ? "⚠️" : "❌";
                case STATUS_ERROR:
                    return "❌";
                case STATUS_DISABLED:
                    return "⚪";
                case STATUS_SKIPPED:
                default:
                    return "➖";
            }
        }

        /** 状态词：弹窗里一行就能判断（✅FOUND / ❌MISSING / ⚠OPTIONAL-MISSING / ⚠ERROR / ⚪DISABLED）。 */
        public String statusWord() {
            switch (status) {
                case STATUS_HOOKED:
                    return "FOUND";
                case STATUS_FOUND:
                    return "ERROR";
                case STATUS_MISSING:
                    return optional ? "OPTIONAL-MISSING" : "MISSING";
                case STATUS_ERROR:
                    return "ERROR";
                case STATUS_DISABLED:
                    return "DISABLED";
                case STATUS_SKIPPED:
                default:
                    return "SKIPPED";
            }
        }

        public String label() {
            switch (status) {
                case STATUS_HOOKED:
                    return "已挂钩";
                case STATUS_FOUND:
                    return "找到未挂上";
                case STATUS_MISSING:
                    return optional ? "可选未命中" : "未找到";
                case STATUS_ERROR:
                    return "出错";
                case STATUS_DISABLED:
                    return "常量关闭（改 Targets.ENABLE_* 后重建）";
                case STATUS_SKIPPED:
                default:
                    return "已跳过";
            }
        }
    }

    /* ------------------------------------------------------------ 单例 */

    private static volatile ScanReport sInstance;

    public static void set(ScanReport report) {
        sInstance = report;
    }

    public static ScanReport get() {
        return sInstance;
    }

    /* ------------------------------------------------------------ 实例字段 */

    public String moduleVersion = "?";
    public String moduleVersionCode = "?";
    public String buildStamp = "?";
    public String packageName = "?";
    public String processName = "?";
    public boolean mainProcess = true;
    public String backend = "none";
    public int apiVersion;
    public String frameworkName = "未连接";
    public String frameworkVersion = "—";
    public int appVersionCode = -1;
    public String appVersionName = "?";

    /** 登录态一行（"已登录（①mb.k#d()）"），Bootstrap 里填。 */
    public String loginNote = "";

    /** 最近一次扫描耗时（毫秒）。 */
    public long scanMs;

    /** 已经跑过几轮扫描（补扫会 +1）。 */
    public int scanRounds;

    /** 本轮实际处理的目标数。 */
    public int processed;

    private final List<Entry> mEntries = new ArrayList<Entry>();

    /**
     * 观测层追踪点（v1.3.0）的安装结果。
     *
     * 同样**刻意与 mEntries 分开**：追踪点不是业务钩子，它们没挂上不代表模块没生效
     * （`onNewIntent` 在 3.5.14 里本来就该 MISSING）。它们只回答一个问题：
     * 「这一版到底能不能记录到流程」。
     */
    private final List<Entry> mTraceChecks = new ArrayList<Entry>();

    /** 环境探针结果：{类名, "OK"/"缺失"}。只做 Class.forName，不挂钩。 */
    private final List<String[]> mEnv = new ArrayList<String[]>();

    /* ------------------------------------------------------------ 写入 */

    /** 同一 id 覆盖（补扫时更新状态而不是堆两行）。 */
    public void put(Entry e) {
        if (e == null) {
            return;
        }
        for (int i = 0; i < mEntries.size(); i++) {
            if (mEntries.get(i).id.equals(e.id)) {
                mEntries.set(i, e);
                return;
            }
        }
        mEntries.add(e);
    }

    public List<Entry> entries() {
        return mEntries;
    }

    /* ------------------------------------------------------------ 观测层追踪点（v1.3.0） */

    /** 同一 id 覆盖（补扫后重跑只更新不堆行）。 */
    public void putTraceCheck(Entry e) {
        if (e == null) {
            return;
        }
        for (int i = 0; i < mTraceChecks.size(); i++) {
            if (mTraceChecks.get(i).id.equals(e.id)) {
                mTraceChecks.set(i, e);
                return;
            }
        }
        mTraceChecks.add(e);
    }

    /** `19/19`：多少个追踪点已经就位（进弹窗一行与 Toast 摘要）。 */
    public String traceCheckRatio() {
        int ok = 0;
        for (int i = 0; i < mTraceChecks.size(); i++) {
            if (mTraceChecks.get(i).status == STATUS_HOOKED) {
                ok++;
            }
        }
        return ok + "/" + mTraceChecks.size();
    }

    /** 记一条环境探针（同一类名覆盖）。 */
    public void addEnvProbe(String className, boolean present) {
        for (int i = 0; i < mEnv.size(); i++) {
            if (mEnv.get(i)[0].equals(className)) {
                mEnv.set(i, new String[]{className, present ? "OK" : "缺失"});
                return;
            }
        }
        mEnv.add(new String[]{className, present ? "OK" : "缺失"});
    }

    public int statusOf(String id) {
        for (int i = 0; i < mEntries.size(); i++) {
            if (mEntries.get(i).id.equals(id)) {
                return mEntries.get(i).status;
            }
        }
        return 0;
    }

    /** 记录一次扫描结束。 */
    public void finishScan(long startedAtMs, int processedCount) {
        scanMs = System.currentTimeMillis() - startedAtMs;
        scanRounds++;
        processed = processedCount;
    }

    /* ------------------------------------------------------------ 判定 */

    public int count(int status) {
        int n = 0;
        for (int i = 0; i < mEntries.size(); i++) {
            if (mEntries.get(i).status == status) {
                n++;
            }
        }
        return n;
    }

    public int hookedCount() {
        return count(STATUS_HOOKED);
    }

    /** 必需的缺失项数（optional 的不算）。 */
    public int missingRequiredCount() {
        int n = 0;
        for (int i = 0; i < mEntries.size(); i++) {
            Entry e = mEntries.get(i);
            if (!e.optional && (e.status == STATUS_MISSING || e.status == STATUS_ERROR)) {
                n++;
            }
        }
        return n;
    }

    /** 还没挂上的项数（**含可选**）：补扫的判据 —— 可选类也可能是懒加载的。 */
    public int pendingCount() {
        int n = 0;
        for (int i = 0; i < mEntries.size(); i++) {
            int s = mEntries.get(i).status;
            if (s == STATUS_MISSING || s == STATUS_ERROR) {
                n++;
            }
        }
        return n;
    }

    /* ------------------------------------------------------------ 面向 UI 的聚合（v1.5.0） */

    /** 真正的失败项（排除 optional / disabled / skipped）。弹窗逐行列的就是它们。 */
    public List<Entry> failures() {
        List<Entry> out = new ArrayList<Entry>();
        for (int i = 0; i < mEntries.size(); i++) {
            Entry e = mEntries.get(i);
            if (e.isFailure()) {
                out.add(e);
            }
        }
        return out;
    }

    /** 可选未命中（不算失败，弹窗折叠成一行）。 */
    public List<Entry> optionalMisses() {
        List<Entry> out = new ArrayList<Entry>();
        for (int i = 0; i < mEntries.size(); i++) {
            Entry e = mEntries.get(i);
            if (e.optional && (e.status == STATUS_MISSING || e.status == STATUS_ERROR)) {
                out.add(e);
            }
        }
        return out;
    }

    /** 全通过 = 没有失败项（可选未命中、常量关闭都不影响）。 */
    public boolean allPassed() {
        return failures().isEmpty();
    }

    /**
     * primary 项（A/B 两层）**一个都没挂上** → 模块事实上没生效。
     *
     * 刻意只看 primary：兄弟页/实验项/探针缺失不能反过来否定主修复，
     * 否则 App 小改一次就让弹窗喊「模块未生效」，用户会误以为整个模块坏了。
     */
    public boolean primaryMissing() {
        boolean anyPrimary = false;
        for (int i = 0; i < mEntries.size(); i++) {
            Entry e = mEntries.get(i);
            if (!e.primary) {
                continue;
            }
            anyPrimary = true;
            if (e.status == STATUS_HOOKED || e.status == STATUS_FOUND) {
                return false;
            }
        }
        return anyPrimary;
    }

    /** 全部 MISSING/ERROR：模块事实上没生效（兼容旧语义）。 */
    public boolean nothingWorked() {
        if (mEntries.isEmpty()) {
            return true;
        }
        for (int i = 0; i < mEntries.size(); i++) {
            int s = mEntries.get(i).status;
            if (s == STATUS_HOOKED || s == STATUS_FOUND) {
                return false;
            }
        }
        return true;
    }

    /* ------------------------------------------------------------ 文本 */

    /**
     * 运行期自愈的一小段状态（v1.0.2）：ok / 缓存 / 未命中 / 失败 / 进行中。
     * 详细结果在 `HZPT: heal: …` 日志里，这里只给面板与摘要行用。
     */
    public String shortHeal() {
        String s = SelfHeal.statusText();
        if (s == null || s.length() == 0 || s.startsWith("待定")) {
            return "待定";
        }
        if (s.startsWith("ok(")) {
            return "ok";
        }
        if (s.startsWith("跳过")) {
            return "跳过";
        }
        if (s.indexOf("已有映射") >= 0) {
            return "缓存";
        }
        if (s.startsWith("失败")) {
            return "失败";
        }
        if (s.indexOf("未命中") >= 0) {
            return "未命中";
        }
        return "进行中";
    }

    /** 一行摘要，进日志用。 */
    public String summaryLine() {        return "scan: rounds=" + scanRounds
                + " processed=" + processed
                + " hooked=" + hookedCount()
                + " missingRequired=" + missingRequiredCount()
                + " disabled=" + count(STATUS_DISABLED)
                + " adapt=" + TargetTable.label(appVersionCode)
                + " heal=" + shortHeal()
                + " ms=" + scanMs;
    }

    /** 弹窗正文 / 日志多行体。刻意纯文本：不依赖任何宿主资源（模块 res 不参与注入侧）。 */
    public String toText() {
        StringBuilder sb = new StringBuilder(1536);

        if (mainProcess && primaryMissing()) {            sb.append("⚠️ 模块未生效：目标方法未找到，可能 App 已更新（当前 ")
                    .append(appVersionName).append(" / ").append(appVersionCode)
                    .append("）。\n")
                    .append("   A/B 两层（T1-A 出口拦截、T1-B 生产点拦截）全部落空，")
                    .append("这条快捷方式的故障不会被修好。\n")
                    .append("   建议重新跑一次分析（docs/02-analysis.md §4）并更新 Targets.java。\n\n");
        }

        sb.append("框架：").append(backend).append(" · ")
                .append(frameworkName).append(' ').append(frameworkVersion)
                .append(" · API ").append(apiVersion).append('\n');
        sb.append("目标：").append(packageName).append(' ')
                .append(appVersionName).append(" (").append(appVersionCode).append(")")
                .append(" · 适配 ").append(TargetTable.label(appVersionCode))
                .append(" · 自愈 ").append(shortHeal()).append('\n');
        sb.append("进程：").append(processName)
                .append(mainProcess ? "（主进程）" : "（子进程，业务钩子不挂）").append('\n');
        sb.append("模块：").append(moduleVersion).append(" (code ")
                .append(moduleVersionCode).append(") · ").append(buildStamp).append('\n');
        sb.append("扫描：").append(mEntries.size()).append(" 项 · 已挂钩 ")
                .append(hookedCount()).append(" · 必需缺失 ")
                .append(missingRequiredCount()).append(" · 耗时 ")
                .append(scanMs).append(" ms").append('\n');

        if (mEnv.size() > 0) {
            sb.append("环境：");
            for (int i = 0; i < mEnv.size(); i++) {
                if (i > 0) {
                    sb.append(" · ");
                }
                String[] e = mEnv.get(i);
                sb.append(shortName(e[0])).append(' ').append("OK".equals(e[1]) ? "✅" : "❌");
            }
            sb.append('\n');
        }
        if (loginNote != null && loginNote.length() > 0) {
            sb.append("登录态：").append(loginNote).append('\n');
        }

        if (!mEntries.isEmpty()) {
            sb.append('\n');
            for (int i = 0; i < mEntries.size(); i++) {
                Entry e = mEntries.get(i);
                // 每个挂钩点一行：层号 + 状态词 + 一句话说明 + 签名 + 详情
                sb.append(e.glyph()).append('[').append(e.layer).append("] ")
                        .append(e.statusWord()).append(' ').append(e.title).append('\n')
                        .append("      ").append(e.signature);
                if (e.detail.length() > 0) {
                    sb.append(" · ").append(e.label()).append('：').append(e.detail);
                }
                sb.append('\n');
            }
        }

        if (!mTraceChecks.isEmpty()) {
            sb.append("\n追踪点（1.3.0 观测版 · 只记录不改返回值）：")
                    .append(traceCheckRatio()).append(" 就位\n");
            StringBuilder miss = new StringBuilder();
            for (int i = 0; i < mTraceChecks.size(); i++) {
                Entry e = mTraceChecks.get(i);
                if (e.status == STATUS_HOOKED) {
                    continue;
                }
                if (miss.length() > 0) {
                    miss.append(", ");
                }
                miss.append(e.id).append('/').append(e.statusWord());
            }
            if (miss.length() > 0) {
                sb.append("      未就位：").append(miss).append('\n');
            }
        }

        if (mainProcess && backend.equals("none")) {
            sb.append("\n❌ 框架后端未连接：请确认已在 LSPosed/npatch 里**启用**本模块。")
                    .append("作用域自 v1.1.1 起由模块静态声明（META-INF/xposed/scope.list），")
                    .append("不需要手动勾选；启用后强停本 App 再打开即可。\n");
        }
        return sb.toString();
    }

    private static String shortName(String className) {
        int dot = className.lastIndexOf('.');
        return dot < 0 ? className : className.substring(dot + 1);
    }
}
