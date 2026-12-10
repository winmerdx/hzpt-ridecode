/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : v1.4.0「栈顶 Activity 追踪」—— T1-G 层唯一的外部输入。
 *           只回答两个问题：现在栈顶是谁？它是不是乘车码页？
 * input   : 框架 Activity 的生命周期（Activity#onStart / onResume / onDestroy）
 * output  : name()（栈顶的**全限定类名**，未知返回 null）/ isRideCodePage()（是不是码页）
 *
 * 为什么需要它
 * ------------
 * T1-G 要抑制的那次「重启」发生在一个**看不出调用者语义**的地方：`mb.j#c()`（零参 void，
 * 方法体只有一句 `if (now - background_time > 阈值) mb.h.D1(true)`）。它没有任何入参，
 * 唯一能用来判断「这次重启该不该拦」的上下文，就是**此刻前台是谁**。
 * 所以先做一个最小的「栈顶是谁」记录器，再让 G 层用它做决策。
 *
 * 为什么 onStart 也要挂（而不是只挂 onResume）
 * --------------------------------------------
 * 静态复核（cache/apktool-full/smali_classes5/com/dtchuxing/dtcommon/base/BaseMvpActivity.smali）：
 * `mb.j#c()` 的唯一调用点在 **BaseMvpActivity#onStart()** 里，而且排在 `invoke-super onStart()`
 * **之后**。Android 的时序是 onStart() → onResume()，也就是说：c() 执行的那一刻，
 * 本页的 onResume **还没发生**。
 *   → 只挂 onResume：c() 读到的会是**上一页的记录或 null**（冷启动时就是 null），G 层永远不生效；
 *   → 同时挂 onStart：super.onStart() 先跑到 Activity#onStart()，我们的记录已经指向本页，
 *     c() 紧接着读取就是正确的。
 * onResume 也保留（同一个记录函数），它让「只 pause/ resume（不重建）」「从别的页面回来」这类
 * 场景同样能刷新记录；两者是**同一个 setter**，不存在互相覆盖的问题。
 *
 * 纪律
 * ----
 * 1 绝不持有强引用（构建指南 §9 #4/#5）：只存 `WeakReference<Activity>`，Activity 被回收后
 *   name() 自然返回 null，G 层据此放行（宁可少拦一次，也不制造泄漏）。
 * 2 只记 `com.dtchuxing.` 开头的类：系统对话框（权限弹窗等）的 onStart/onResume 不覆盖记录，
 *   否则栈顶会在「App 页面 ↔ 系统 UI」之间来回跳，记录就失去意义。
 * 3 全程 try/catch：任何一步失败只记一行日志，name() 返回 null，G 层放行原逻辑。
 * 4 只观察、不改行为：本类没有 beforeSkip、不动任何返回值（和 Trace 同一条纪律）。
 */
package io.github.winmerdx.ridecode;

import android.app.Activity;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

public final class TopActivity {

    /** 只记这个前缀的类（系统 / 框架 Activity 一律不覆盖记录）。 */
    private static final String APP_PREFIX = "com.dtchuxing.";

    /** 乘车码页所在包（判据一，覆盖 3.5.14 及以后新增的 dt_car_yard 页面）。 */
    private static final String RIDE_CODE_PACKAGE = "com.dtchuxing.dt_car_yard.";

    /**
     * 码页类简名白名单（判据二）。
     *
     * 为什么还要白名单：`PayBusCodeActivity`（老版公交码页）在 `com.dtchuxing.buscode.ui` 包下，
     * 不在 dt_car_yard 前缀里；而它同样是「用户正在出示乘车码」的页面，
     * 后台超时重启在它上面也是一样的错误行为。
     */
    private static final String[] RIDE_CODE_SIMPLE_NAMES = {
            "CarYardsActivity",
            "PayBusCodeActivity",
            "DoubleBusCodeActivity",
    };

    /** 栈顶 Activity 的弱引用（绝不强引用，见纪律 1）。 */
    private static volatile WeakReference<Activity> sTop = new WeakReference<Activity>(null);

    /** 是否已经装过钩子（幂等：Bootstrap 只跑一次，补扫也不会重装）。 */
    private static volatile boolean sInstalled;

    /** 安装结果摘要（日志用，比如 `onStart=1 onResume=1 onDestroy=1`）。 */
    private static volatile String sState = "未安装";

    private TopActivity() {
    }

    /* ============================================================ 安装 */

    /**
     * 挂 Activity#onStart / onResume（记录）与 Activity#onDestroy（清空）。
     *
     * 三个方法都**声明在 `android.app.Activity` 上**，所以用 `getDeclaredMethod` 就够
     * （不需要沿父类链找；业务 Activity 覆写后会 invoke-super 回到这里）。
     * 每一步单独 try/catch：某一个挂不上不影响其它两个。
     *
     * @return true = 至少有一个记录钩子装上了
     */
    static boolean install() {
        if (sInstalled) {
            return true;
        }
        int start = hookOne("onStart", new RecordHook());
        int resume = hookOne("onResume", new RecordHook());
        int destroy = hookOne("onDestroy", new ClearHook());
        boolean any = start > 0 || resume > 0;
        sInstalled = any;
        sState = "onStart=" + start + " onResume=" + resume + " onDestroy=" + destroy;
        if (any) {
            Log.i("top: 栈顶追踪已安装 " + sState
                    + "（只记 " + APP_PREFIX + "*，WeakReference，不拦任何回调）");
        } else {
            Log.w("top: 栈顶追踪没装上（" + sState + "）—— T1-G 会因为读不到栈顶而全部放行原逻辑");
        }
        return any;
    }

    /** 挂一个声明在 Activity 上的生命周期方法。返回挂钩成功数（0 / 1）。 */
    private static int hookOne(String name, HookApi.Callback cb) {
        try {
            Method m = Activity.class.getDeclaredMethod(name);
            return HookApi.hookMethod(m, cb);
        } catch (Throwable t) {
            Log.w("top: 挂钩 Activity#" + name + " 失败（该项跳过）: " + Log.brief(t));
            return 0;
        }
    }

    /* ============================================================ 对外查询 */

    /**
     * @return 栈顶 Activity 的**全限定类名**；未知（没装钩子 / 还没记录到 / 已被回收）返回 null。
     */
    public static String name() {
        try {
            WeakReference<Activity> r = sTop;
            if (r == null) {
                return null;
            }
            Activity a = r.get();
            return a == null ? null : a.getClass().getName();
        } catch (Throwable t) {
            return null;
        }
    }

    /** @return 栈顶类名末段（日志用）；未知返回 null。 */
    public static String shortName() {
        String n = name();
        if (n == null) {
            return null;
        }
        int dot = n.lastIndexOf('.');
        return dot < 0 ? n : n.substring(dot + 1);
    }

    /**
     * 栈顶是不是「乘车码页」。
     *
     * 判据（任一命中即为真）：
     *   ① 全限定名以 `com.dtchuxing.dt_car_yard.` 开头；
     *   ② 简名命中白名单（`CarYardsActivity` / `PayBusCodeActivity` / `DoubleBusCodeActivity`）。
     *
     * 失败一律 false —— 也就是「不算码页 → G 层放行原逻辑」，这是保守方向。
     */
    public static boolean isRideCodePage() {
        try {
            String n = name();
            if (n == null || n.length() == 0) {
                return false;
            }
            if (n.startsWith(RIDE_CODE_PACKAGE)) {
                return true;
            }
            String simple = shortName();
            if (simple == null) {
                return false;
            }
            for (int i = 0; i < RIDE_CODE_SIMPLE_NAMES.length; i++) {
                if (RIDE_CODE_SIMPLE_NAMES[i].equals(simple)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 安装状态一行（日志 / 排查用）。 */
    public static String state() {
        return sState;
    }

    /* ============================================================ 钩子体 */

    /** 记录：本页变成前台（onStart / onResume 共用）。 */
    private static void record(Object self) {
        if (!(self instanceof Activity)) {
            return;
        }
        String n = self.getClass().getName();
        if (n == null || !n.startsWith(APP_PREFIX)) {
            return;                                // 纪律 2：系统页面不覆盖记录
        }
        sTop = new WeakReference<Activity>((Activity) self);
    }

    /** 清空：同一个实例销毁了才清（别的实例的 onDestroy 不影响当前记录）。 */
    private static void clear(Object self) {
        WeakReference<Activity> r = sTop;
        Activity cur = r == null ? null : r.get();
        if (cur != null && cur == self) {
            sTop = new WeakReference<Activity>(null);
        }
    }

    /** onStart / onResume 的钩子体（只记录）。 */
    static final class RecordHook extends HookApi.Callback {

        @Override
        public void before(Object thisObject, Object[] args) {
            try {
                record(thisObject);
            } catch (Throwable t) {
                // 记录失败绝不影响 App（纪律 3）
                Log.w("top: 记录栈顶失败（已忽略）: " + Log.brief(t));
            }
        }
    }

    /** onDestroy 的钩子体（清空同一实例的弱引用）。 */
    static final class ClearHook extends HookApi.Callback {

        @Override
        public void before(Object thisObject, Object[] args) {
            try {
                clear(thisObject);
            } catch (Throwable t) {
                Log.w("top: 清理栈顶失败（已忽略）: " + Log.brief(t));
            }
        }
    }
}
