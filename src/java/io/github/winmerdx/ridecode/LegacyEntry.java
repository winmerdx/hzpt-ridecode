/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : LEGACY 入口。类名写在 assets/xposed_init 里，npatch / 旧框架按这条线加载。
 * input   : XC_LoadPackage.LoadPackageParam（classLoader / packageName / processName）
 * output  : HookApi 的 legacy 后端 + Injector.install 的转调
 *
 * 这个类必须保持极薄：它 implements 的是 de.robv 接口，只有 legacy 环境才加载得起来。
 * 一旦它开始依赖 modern 侧的东西，modern 那条路又会被它拖死（参考实现里踩过）。
 * 所有逻辑都在 Injector / Bootstrap / Hooker 里，它们不碰任何框架类型。
 */
package io.github.winmerdx.ridecode;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public class LegacyEntry implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        try {
            if (lpparam == null) {
                return;
            }
            // 先装后端：Injector 的第一行日志就要能进框架日志。
            HookApi.installLegacy(lpparam.classLoader, lpparam.packageName, lpparam.processName);
            Injector.install(lpparam.classLoader, lpparam.packageName, lpparam.processName);
        } catch (Throwable t) {
            // 入口都抛出去就等于「模块把目标进程搞崩了」，一律吞掉并留痕。
            Log.e("legacy: 入口失败（已放行）", t);
        }
    }
}
