/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : MODERN 入口。类名写在 META-INF/xposed/java_init.list 里，libxposed API 102 加载。
 * input   : ModuleLoadedParam / PackageLoadedParam（框架回调）
 * output  : HookApi 的 modern 后端 + Injector.install 的转调
 *
 * LSPosed 2.2.x 判定「modern」的依据就是 java_init.list 是否存在；一旦是 modern，
 * 它**不再**提供 de.robv 桥，所以本类只能走 libxposed API，且必须在
 * onModuleLoaded 里尽早把 this 交给 HookApi（否则后面所有 log/hook 都没有后端）。
 *
 * 与 legacy 入口的关系：同一个 APK 两个入口都带。LSPosed 走这里，npatch 走 legacy_init。
 * 万一两边都被调用，Injector 的 AtomicBoolean 会挡掉第二次。
 */
package io.github.winmerdx.ridecode;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;

public final class ModernEntry extends XposedModule {

    /** onModuleLoaded 才知道进程名，onPackageLoaded 里要用。 */
    private String mProcessName = "?";

    public ModernEntry() {
        super();
    }

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        super.onModuleLoaded(param);
        try {
            if (param != null) {
                mProcessName = param.getProcessName();
            }
        } catch (Throwable ignored) {
        }
        // 必须是第一件事：HookApi 是唯一的框架门面，先发布再打日志。
        HookApi.installModern(this, null, mProcessName);
        Log.i("modern: 入口已加载 api=" + getApiVersion()
                + " framework=" + getFrameworkName() + " " + getFrameworkVersion()
                + " proc=" + mProcessName);
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        super.onPackageLoaded(param);
        try {
            if (param == null) {
                return;
            }
            String pkg = param.getPackageName();
            // 重新发布一次：某些实现 onModuleLoaded 与 onPackageLoaded 不在同一上下文里。
            HookApi.installModern(this, pkg, mProcessName);
            Log.i("modern: pkg=" + pkg
                    + " proc=" + mProcessName
                    + " pid=" + android.os.Process.myPid());
            Injector.install(param.getDefaultClassLoader(), pkg, mProcessName);
        } catch (Throwable t) {
            Log.e("modern: 注入失败（已放行）", t);
        }
    }
}
