/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 状态存储。写在**目标 App 自己的** SharedPreferences 里（注入进程零延迟读写）。
 * input   : 目标进程的 Context（Application.onCreate 时拿到）
 * output  : lastShownStamp / installId / forceShowNextLaunch / lastScanEmpty
 *
 * v1.7.0：弹窗总开关那一段（`popupEnabled()` / `setPopupEnabled()` / `KEY_POPUP_ENABLED`）
 * 已删除 —— 它从 v1.5.0 起就只是 `ModulePrefs` 的别名，且**全模块零调用**。
 * 「弹窗开关」的唯一定义现在在 ModulePrefs.KEY_SCAN_POPUP（SettingsPanel 读写它）。
 *
 * 为什么不用模块自己的 prefs（构建指南 ⑦-b 的结论）
 * ------------------------------------------------
 * 注入进程的 uid 是目标 App 的，它读不到模块 App 的私有目录，跨 uid 同步要广播 + 时间戳，
 * 还得处理「广播唤不醒对方进程」的 ROM 限制。而弹窗只发生在注入进程里，
 * 所以真相文件就该放在注入进程能零延迟读写的地方：目标 App 自己的 prefs。
 * 模块没有界面，也就不需要镜像，这一整类问题直接不存在。
 */
package io.github.winmerdx.ridecode;

import android.content.Context;
import android.content.SharedPreferences;

public final class State {

    /** prefs 文件名。固定值：换名字等于把所有用户当成首次安装。 */
    public static final String PREFS_NAME = "hzpt_ridecode";

    /** 已经弹过的「模块版本/App 版本」戳。 */
    public static final String KEY_LAST_SHOWN_STAMP = "lastShownStamp";

    /** 首次生成的随机标识，用来区分「新装」与「更新」。 */
    public static final String KEY_INSTALL_ID = "installId";

    /** 代码级兜底：置 true 后下次启动必弹一次，弹完自动清除。 */
    public static final String KEY_FORCE_SHOW = "forceShowNextLaunch";

    /**
     * 上一轮扫描是否「全部未命中 / 从未成功扫描过」（v1.1.1）。
     *
     * 默认 **true**：装了模块但一次有效扫描都还没发生过时，语义上等价于「从未成功扫描过」，
     * 于是每次启动都弹 —— 直到某一轮真的挂上至少一个钩子，才回落成「版本戳变化时弹一次」。
     * 这条专门防「只弹一次，但那一次是坏的」。
     */
    public static final String KEY_LAST_SCAN_EMPTY = "lastScanEmpty";

    private static volatile State sInstance;

    private final SharedPreferences mSp;

    private State(SharedPreferences sp) {
        mSp = sp;
    }

    public static State get(Context ctx) {
        State s = sInstance;
        if (s != null) {
            return s;
        }
        synchronized (State.class) {
            if (sInstance == null) {
                Context app = ctx;
                try {
                    Context c = ctx.getApplicationContext();
                    if (c != null) {
                        app = c;
                    }
                } catch (Throwable ignored) {
                }
                sInstance = new State(app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE));
            }
            return sInstance;
        }
    }

    /* ------------------------------------------------------------ installId */

    /** true = 本 prefs 里还没有 installId，说明这是首次安装后的第一次启动。 */
    public boolean isFirstInstall() {
        try {
            return !mSp.contains(KEY_INSTALL_ID);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 取 installId；没有就生成一个并落盘。 */
    public String installId() {
        try {
            String id = mSp.getString(KEY_INSTALL_ID, null);
            if (id == null || id.length() == 0) {
                id = Long.toHexString(System.currentTimeMillis())
                        + "-" + Integer.toHexString(new java.util.Random().nextInt());
                mSp.edit().putString(KEY_INSTALL_ID, id).commit();
            }
            return id;
        } catch (Throwable t) {
            return "?";
        }
    }

    /* ------------------------------------------------------------ 弹窗戳 */

    public String lastShownStamp() {
        try {
            return mSp.getString(KEY_LAST_SHOWN_STAMP, "");
        } catch (Throwable t) {
            return "";
        }
    }

    /** 同步写（commit）：弹窗显示前必须已经落盘，否则进程被杀会重复弹。 */
    public boolean setLastShownStamp(String stamp) {
        try {
            return mSp.edit().putString(KEY_LAST_SHOWN_STAMP, stamp == null ? "" : stamp).commit();
        } catch (Throwable t) {
            return false;
        }
    }

    /* ------------------------------------------------------------ 开关 */

    /*
     * 弹窗总开关**不在这里**：v1.5.0 起它归 ModulePrefs（键 `scanPopupEnabled`），
     * 设置面板直接读写。v1.7.0 删掉了这里那两个纯转发的空壳方法（docs/12-cleanup.md）。
     */

    /** 调试用：代码里 setValue(true) 后下一次启动必弹一次。 */
    public boolean forceShowNextLaunch() {
        try {
            return mSp.getBoolean(KEY_FORCE_SHOW, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public void setForceShowNextLaunch(boolean force) {
        try {
            mSp.edit().putBoolean(KEY_FORCE_SHOW, force).apply();
        } catch (Throwable ignored) {
        }
    }

    /* ------------------------------------------------------------ 扫描健康度（v1.1.1） */

    /** true = 上一轮全部未命中，或从没成功扫描过（默认 true）→ 弹窗每次都弹。 */
    public boolean lastScanEmpty() {
        try {
            return mSp.getBoolean(KEY_LAST_SCAN_EMPTY, true);
        } catch (Throwable t) {
            // 读不到就当「坏」：宁可多弹一次，也不要让用户失去唯一可见的反馈
            return true;
        }
    }

    /**
     * 由 Bootstrap 在每轮扫描后写（只在主进程写）。
     * 用 apply()：这条只是「下次要不要弹」的提示，丢一次不影响正确性。
     */
    public void setLastScanEmpty(boolean empty) {
        try {
            mSp.edit().putBoolean(KEY_LAST_SCAN_EMPTY, empty).apply();
        } catch (Throwable ignored) {
        }
    }
}
