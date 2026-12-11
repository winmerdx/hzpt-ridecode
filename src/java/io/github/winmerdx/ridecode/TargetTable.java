/*
 * project : hzpt-ridecode (LSPosed / npatch module for com.dtdream.publictransit)
 * purpose : 版本表 —— 「目标 App versionCode → 混淆类名」。把随版本漂移的名字从 Targets 里拆出来，
 *           让「适配新版本」变成改一张表 / 跑一次生成脚本，而不是改逻辑。
 * input   : 目标 App 的 versionCode（Bootstrap.fillAppVersion → ScanReport.appVersionCode）
 * output  : className(code, targetId) / loginClass(code) / known(code) / label(code)
 * note    : 数据来源见 docs/16-version-drift.md（3.5.13 ↔ 3.5.14 逐行对照）。
 *           scripts/drift-fingerprint.py 可以按任意 APK 重新生成同样形状的内容。
 *           表里没有的版本 = 未适配：调用方会退回 Targets 里登记的别名（别名兜底），
 *           并在弹窗/日志里显式标「未适配」，不再假装自己适配了。
 */
package io.github.winmerdx.ridecode;

public final class TargetTable {

    /** 3.5.13（versionCode 110）：splash 计时器 = lb.j#c()，登录门 = lb.k#d()。 */
    public static final int CODE_313 = 110;

    /** 3.5.14（versionCode 111）：splash 计时器 = mb.j#c()，登录门 = mb.k#d()。 */
    public static final int CODE_314 = 111;

    /** 已经逐一核对过的目标 App 版本。加版本 = 往这个数组里加一个 code + 下面的分支。 */
    public static final int[] KNOWN_CODES = {CODE_313, CODE_314};

    private TargetTable() {
    }

    /**
     * 某个挂钩点在指定版本里的类名；表里没有这一版就返回 null（调用方走别名/默认名）。
     *
     * <p>只有**混淆名**才需要进表：A/B/PROBE 用的 com.dtchuxing.* / cn.yimatong.* 不在混淆范围内，
     * 版本之间不变，永远返回 null。
     */
    public static String className(int code, String targetId) {
        if (targetId == null) {
            return null;
        }
        if ("G.bg.splash.restart".equals(targetId)) {
            if (code == CODE_313) {
                return "lb.j";
            }
            if (code == CODE_314) {
                return "mb.j";
            }
        }
        return null;
    }

    /** 登录门（LoginState ①级）的类名；未适配版本返回 null。 */
    public static String loginClass(int code) {
        if (code == CODE_313) {
            return "lb.k";
        }
        if (code == CODE_314) {
            return "mb.k";
        }
        return null;
    }

    /**
     * T1-A 的**事件参数类型**（也会随混淆重排：3.5.13 是 `hb.x`，3.5.14 是 `ib.z`）。
     *
     * <p>为什么单列一张：T1-A 的宿主类名（CarYardsActivity 等）不在混淆范围，只有这个参数类型会变；
     * 不补这张表的话，`BusCodeFragment` 那种「两个同名重载」的页面就只能等运行期自愈来救。
     */
    public static String eventParam(int code) {
        if (code == CODE_313) {
            return "hb.x";
        }
        if (code == CODE_314) {
            return "ib.z";
        }
        return null;
    }

    /** 这一版有没有被逐一核对过。 */
    public static boolean known(int code) {
        for (int i = 0; i < KNOWN_CODES.length; i++) {
            if (KNOWN_CODES[i] == code) {
                return true;
            }
        }
        return false;
    }

    /** 弹窗/日志里那一小段适配状态：`表110` / `未适配112（别名兜底）` / `未知版本`。 */
    public static String label(int code) {
        if (code <= 0) {
            return "未知版本";
        }
        if (known(code)) {
            return "表" + code;
        }
        return "未适配" + code + "（别名兜底）";
    }
}
