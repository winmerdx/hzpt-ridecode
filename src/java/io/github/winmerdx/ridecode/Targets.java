/*
 * project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
 * purpose : 目标表 —— 唯一需要「填空」的地方。这里登记 docs/02-analysis.md §4 的真实挂钩点，
 *           以及每个挂钩点的**默认开关**（构建期策略 = 代码常量；运行期开关 = ModulePrefs）。
 * input   : docs/02-analysis.md（证据 + 行号）、cache/apktool-full（smali 复核）、真机日志
 * output  : Hooker 逐项反射查找 + 挂钩的依据；HookImpl 按 kind 决定钩子体的语义；
 *           ScanReport 的展示项（层号 + 一句话说明）来源
 *
 * v1.7.0 收尾（docs/12-cleanup.md）：T2-C / T2-D / T2-F / T3-E 四条**已彻底删除**
 * v1.8.0 收尾（docs/13-drop-t1c.md）：T1-C 会话自愈**整层删除**
 * ---------------------------------------------------------------------------
 * 那四条实验层从来没有在真机日志里命中过一次（1.6.0 及之前一直是 `ENABLE_*=false` 的死开关），
 * 属于早期「1006 是根因」这个错误假设的残留。真机证明有效的三层是：
 *   T1-A（出口拦截） / T1-B（生产点拦截，只拦不修） / T1-G（阻断后台重启）。
 * T1-C 同理：真机从未触发，且它的成因假设（"杀进程重开就好"）是错的 —— 实测是
 * 「冷启动直达码页会失败，先正常启动过一次再进就有码」。整层已删除，代码留在
 * `archive/dropped-t1c-20261207/`。
 * 现在 TARGETS 里共 **6 项**：A 主项 + 2 个 A 兄弟页 + B + G + PROBE 探针。
 * 想重新打开某条实验性开关？照 docs/12-cleanup.md §5 的「重建配方」加一条 Target 即可
 * （`Target.force(...)` + `MODE_FORCE_*` 那套填表 API **刻意保留**，见该文档 §4）。
 *
 * ============================ 怎么填（下次 App 更新后看这里） ============================
 * 1. 只改下面的 TARGETS 数组，一个挂钩点 = 一个 Target（用 observe/force/skip 三个工厂方法）。
 *    （v1.7.0 起实际在用的只有 skip/observe；force 是留着给「恢复实验开关」的填表 API。）
 * 2. className 用**真实**类名（smali 路径或 `.class` 行核对过的），不要用字符串池猜的名字。
 *    `c.a` / `mb.k` 这类是混淆名，它们在 3.5.14 里可用；下个版本换字母时会在弹窗里报 MISSING。
 *    **v1.0.1 起混淆名可以登记多个**：`.withAliases("lb.j")`（3.5.13 的名字），
 *    再加 `TargetTable` 里按 versionCode 的精确映射；查找顺序 = 版本表 → className → 别名。
 *    新版本不知道叫啥？跑 `scripts\drift-fingerprint.py`（docs/17）。
 * 3. paramTypes：
 *      null          → 按名字挂**所有重载**（methodName 通配；kind=A 家族时钩子体还会校验
 *                      事件对象的类名，避免误伤别的 EventBus 事件）
 *      new String[0] → 精确零参
 *      {"ib.z"}      → 精确签名；基本类型写 int/long/boolean/...
 * 4. kind 决定钩子体的语义（写在 HookImpl 里）：
 *      KIND_MODE           交给框架的 mode 处理（观察 / 强制返回值），不做业务判断
 *      KIND_A_EXPIRY_EVENT 事件标志位 = true 且已登录 → 跳过原方法（不 toast、不 finish）
 *      KIND_B_SDK1006      错误码命中 1006 → 跳过原方法（不再投递过期事件，页面留在码页）
 *      KIND_G_BG_RESTART   栈顶是码页且已登录 → 跳过「后台超时重启」（v1.4.0，docs/07）
 *    所有 kind 都只对 void 方法生效；钩子体失败即放行（铁律 1/2）。
 * 5. mode 只在 KIND_MODE 下有意义：
 *      MODE_OBSERVE 只观察 / MODE_FORCE_TRUE / MODE_FORCE_FALSE / MODE_FORCE_INT / MODE_FORCE_STRING
 *    改写前会校验返回类型，类型不符只记一次 ERROR 并降级为观察 —— 绝不伪造对象（铁律 2）。
 * 6. enabled=false 的项**不挂钩**，弹窗显示 ⚪DISABLED。改完重建即生效；
 *    运行期开关（3 个）在 ModulePrefs，与这里的构建期常量互不覆盖。
 * 7. optional=true 的项找不到不算失败（显示 ⚠OPTIONAL-MISSING），**不计入**「模块未生效」判定。
 *    A/B/G 三层是 primary（optional=false）：它们都没挂上时才判定模块未生效。
 * 8. process：PROC_MAIN 只在主进程挂（默认，本业务全在主进程）；PROC_ALL 所有进程。
 * 9. 每次改动后必须重新构建 + 看弹窗/日志里的 ✅/❌ —— 编译成功 ≠ 改动进包（指南 ⑧-2）。
 * 10. v1.3.0 的观测层在**另一张表** `TRACE_POINTS`（结构是 TracePoint，不是 Target）：
 *     它只有 TR_* 行为位、没有 kind/mode —— 也就是说它**只能记录，不能改行为**。
 *     刻意不进 TARGETS：追踪点缺失不代表模块没生效，不能污染 primaryMissing()/nothingWorked()。
 *     每一行的 note 里都写了「它想回答什么问题」，改之前先读 docs/06-trace-build.md。
 * ================================================================================
 */
package io.github.winmerdx.ridecode;

public final class Targets {

    /* ------------------------------------------------------------ 目标 App 事实 */

    /** 目标包名。Injector 用它做进程过滤，唯一的注入白名单。 */
    public static final String TARGET_PACKAGE = "com.dtdream.publictransit";

    /*
     * 分析基线：com.dtdream.publictransit **3.5.14（versionCode 111）**。
     * 本表的每个类名/方法名都是在这一版上核对过的（smali + `.class` 行号见各条 note）。
     * App 更新后若某项 MISSING，弹窗会重新出现并带上目标 App 的实际版本号 —— 那时按上面第 1~3 条复核。
     */

    /* ------------------------------------------------------------ 层号（弹窗里显示） */

    /** 出口拦截层：把「信息已过期 → finish()」这条出口掐掉。 */
    public static final String LAYER_A = "T1-A";

    /** 生产点拦截层：1006 时不再投递 ib.z。 */
    public static final String LAYER_B = "T1-B";

    /**
     * 后台超时重启抑制层（v1.4.0）：栈顶是乘车码页且已登录时，`mb.j#c()` 不再拉起 Splash。
     *
     * 与 A/B 的关系：A/B 修的是「信息已过期 → finish 码页」，本层修的是**另一条独立成因**
     * ——「后台待太久 → 任何页面 onStart 都判定超时 → 重开 Splash 顶掉码页 → 落回首页」。
     * 完整时序与静态证据见 docs/07-root-cause-background-restart.md。
     */
    public static final String LAYER_G = "T1-G";

    /** 链路探针（只观察，用于证明「类解析→挂钩→弹窗」这条路是通的）。 */
    public static final String LAYER_PROBE = "PROBE";

    /**
     * 观测层（v1.3.0）：流程追踪点。
     *
     * 与上面三个层号的区别：T1-A/B/G 是「修」，TRACE 只负责「取证」——
     * 它挂在**入口/出口/关键判定点**上打日志，绝不改任何返回值，也绝不拦截 finish()。
     * 施工图与用法见 docs/06-trace-build.md。
     */
    public static final String LAYER_TRACE = "TRACE";

    /* ------------------------------------------------------------ 钩子语义常量 */

    /** 交给框架的 mode 处理，不做业务判断。 */
    public static final int KIND_MODE = 0;

    /** A 层：ib.z 事件标志位为 true 且已登录 → 跳过原方法。 */
    public static final int KIND_A_EXPIRY_EVENT = 1;

    /** B 层：Req 错误码命中 1006 → 跳过原方法（只拦不修，页面留在码页）。 */
    public static final int KIND_B_SDK1006 = 2;

    /**
     * G 层（v1.4.0）：栈顶不是码页 → 放行；未登录 → 放行；两者都满足 → 跳过整个 `mb.j#c()`。
     *
     * 为什么「跳过整个 c()」是安全的：静态复核（smali_classes5/mb/j.smali:57-101）里
     * c() 的方法体只有 `if (bg!=0 && 阈值!=0 && now-bg>阈值) mb.h.D1(true)` 这一件事，
     * **没有任何其它副作用**（不写 prefs、不发事件、不改状态）。跳过它 == 「这次不重启」。
     */
    public static final int KIND_G_BG_RESTART = 3;

    /* ------------------------------------------------------------ 构建期策略（改这里 = 改构建；运行期开关在 ModulePrefs） */

    /** T1-A 出口拦截。默认**开**：修主故障的最小手段。 */
    public static final boolean ENABLE_A = true;

    /** T1-B 生产点拦截。默认**开**：与 A 并联，A 失效时还有它。 */
    public static final boolean ENABLE_B = true;

    /**
     * T1-G 后台超时重启抑制（v1.4.0）。默认**开**。
     *
     * 针对的成因（真机追踪 + 静态复核，见 docs/07）：`mb.j#c()` 在 `BaseMvpActivity#onStart()`
     * 里判定「本次后台时长 > 服务端下发阈值（`show_splash_interval_time` 秒）」，命中就
     * `mb.h.D1(true)` → ARouter `/app/splash` + `isfrombackground=true` → 重新拉起 Splash，
     * Splash 到达后自 finish → 露出首页。于是「闲置一段时间后点快捷方式」必然闪一下回首页。
     *
     * 关掉它 = 退回 1.3.0 的行为（只剩 A/B 两条路，后台超时重启照旧发生）。
     * 前提依赖：`TopActivity` 能拿到栈顶（它取不到时本层一律放行，不会误拦）。
     */
    public static final boolean ENABLE_G = true;

    /*
     * G 层的两个证据锚点（目标 App 自己的 prefs 键，本模块**只登记、不读不写**）：
     *   `background_time`           上次进入后台的时间戳（ms，`mb.j#c()` 读它算时长）
     *   `show_splash_interval_time` 服务端下发的重启阈值（秒，`mb.j#a()` 返回该值*1000 毫秒；
     *                               为 0 时目标 App 自己也认为「不重启」）
     * v1.7.0：这两个键原来各有一个 public 常量，全模块零引用；已随收尾清理删除（docs/12-cleanup.md）。
     */

    /**
     * A 层的兄弟页（PayBusCodeActivity / BusCodeFragment）。
     * 默认**开**：它们各自也有一份 onEventMainThread(ib.z)V，从别的入口进码同样会被踹回首页。
     *
     * v1.8.1：原来还登记过 `DoubleBusCodeActivity`（双码页）作为「结构哨兵」—— 3.5.14 的
     * smali 里那个类**根本没有** onEventMainThread、也不引用 `ib.z`，它唯一退出路径是用户按返回，
     * 所以这项永远不会命中，只会让弹窗多一行「另有 1 项可选未命中」。已删除。
     */
    public static final boolean ENABLE_A_SIBLINGS = true;

    /** 链路探针（SplashActivity#onCreate，仅观察，最坏情况多一行日志）。默认开。 */
    public static final boolean ENABLE_PROBE = true;

    /**
     * 观测层（v1.3.0）总开关。默认**开**。
     *
     * 这一版存在的唯一目的：在真机上把「退回首页」的**真实出口**抓出来。
     * 关掉它 = 回到 v1.2.0 的盲区（A/B 钩子一次都没命中，日志里什么都没有）。
     */
    public static final boolean ENABLE_TRACE = true;

    /* ------------------------------------------------------------ 追踪点行为位（v1.3.0） */

    /** 打印入参（String 一律脱敏，只留尾 4 位）。 */
    public static final int TR_ARGS = 1;

    /** 打印返回值。 */
    public static final int TR_RET = 2;

    /** 打印调用栈（过滤后的业务帧，最多 12 帧）。 */
    public static final int TR_STACK = 4;

    /** 打印宿主 getIntent() 摘要（action/component/data/flags/extras 的 key+类型）。 */
    public static final int TR_INTENT = 8;

    /** 打印脱敏 token（String 入参，或入参对象里的 token 字段）。 */
    public static final int TR_TOKEN = 16;

    /** 只记录「调用者实例类名 == className」的调用（沿父类链挂钩时必须靠它兜住）。 */
    public static final int TR_ONLY_INSTANCE = 32;

    /** 只记录「调用者实例类名以 filterPrefix 开头」的调用（框架类 Activity#finish 用）。 */
    public static final int TR_PKG_PREFIX = 64;

    /**
     * 每个进程只打**首次命中**（v1.4.0 降噪）。
     *
     * 用在「一次性事实」上：页面生命周期进入/离开算一次就够了（`T.act.onCreate/onResume/
     * onStart/onStop`）。1.3.0 的日志里这几行占了绝大部分体积，而它们回答的问题
     * （「码页到底是什么时候起来的、活了多久」）第一次就答完了。
     */
    public static final int TR_FIRST_ONLY = 128;

    /**
     * 不受任何节流：**每次命中都打**（v1.4.0）。
     *
     * 只给「真凶级」的三个点：`T.sys.finish`（谁结束了页面）、`T.home.C0`（谁跳了首页）、
     * `T.sdk.checkToken`（1006 判定点）。它们本身是低频事件，一次都不能漏 ——
     * 漏掉任何一次，复现时的那条证据链就断了。（`THROW` 本来就每次都打，不受这两个位影响。）
     */
    public static final int TR_ALWAYS = 256;

    /* ------------------------------------------------------------ 处理模式常量（填表 API，见 docs/12-cleanup.md §4） */

    /*
     * v1.7.0：当前**没有**条目使用 MODE_FORCE_*（T2-C/T2-D/T2-F 三条强制返回值的实验层已删除），
     * 但整套机器刻意保留：它是 `Target.force(...)` 填表契约的语义基础，也是「恢复某条实验性
     * 开关」的最短路径（加一条 Target 即可，不必重构 Hooker.decide / HookImpl）。
     * 删除它会让恢复从「加 8 行表项」变成「改 3 个类的框架」——不值得。
     */

    /** 只观察：命中时打日志，返回原值。 */
    public static final int MODE_OBSERVE = 0;

    /** 期望值 = true（boolean 返回）。 */
    public static final int MODE_FORCE_TRUE = 1;

    /** 期望值 = false（boolean 返回）。 */
    public static final int MODE_FORCE_FALSE = 2;

    /** 期望值 = intValue（int/long 返回）。 */
    public static final int MODE_FORCE_INT = 3;

    /** 期望值 = strValue（String 返回）。 */
    public static final int MODE_FORCE_STRING = 4;

    /* ------------------------------------------------------------ 进程范围常量 */

    public static final int PROC_MAIN = 0;

    public static final int PROC_ALL = 1;

    /* ------------------------------------------------------------ 目标项 */

    /** 一个业务挂钩点。字段全部 final，数组本身是 static final，运行时不可变。 */
    public static final class Target {

        /** 稳定 id：日志/弹窗/去重都用它，改名会打断历史对比。 */
        public final String id;

        /** 层号：T1-A / T1-B / T1-G / PROBE（弹窗一行的开头）。 */
        public final String layer;

        /** 弹窗里给人看的一句话说明（说「干什么」，不说「怎么实现」）。 */
        public final String title;

        /** 全限定类名。 */
        public final String className;

        /**
         * 候选类名（v1.0.1 版本自愈）。混淆名每次发版都会整体重排（mb→lb 这种），
         * 这里按「新→旧」列出同一实现的其他名字；查找顺序是：版本表命中 → className → 本数组。
         * null / 空数组 = 没有别名（A/B/PROBE 的类名不在混淆范围内，本来就不用）。
         */
        public final String[] classAliases;

        /** 方法名。 */
        public final String methodName;

        /** null = 挂所有同名重载；空数组 = 精确零参；否则精确签名。 */
        public final String[] paramTypes;

        /** true = 找不到不算失败。 */
        public final boolean optional;

        /** false = 本次构建不挂钩（弹窗显示 ⚪DISABLED）。 */
        public final boolean enabled;

        /** KIND_* 之一：钩子体的语义。 */
        public final int kind;

        /** MODE_* 之一：仅 KIND_MODE 有意义。 */
        public final int mode;

        /** PROC_MAIN / PROC_ALL。 */
        public final int process;

        /** MODE_FORCE_INT 时的值。 */
        public final int intValue;

        /** MODE_FORCE_STRING 时的值。 */
        public final String strValue;

        /** 分析备注：为什么挂这里、证据等级、副作用、已证伪的替代路径。 */
        public final String note;

        public Target(String id, String layer, String title, String className, String methodName,
                      String[] paramTypes, boolean optional, boolean enabled, int kind, int mode,
                      int process, int intValue, String strValue, String note) {
            this.id = id;
            this.layer = layer;
            this.title = title;
            this.className = className;
            this.classAliases = null;
            this.methodName = methodName;
            this.paramTypes = paramTypes;
            this.optional = optional;
            this.enabled = enabled;
            this.kind = kind;
            this.mode = mode;
            this.process = process;
            this.intValue = intValue;
            this.strValue = strValue;
            this.note = note;
        }

        /* ------------------------------------------------ 三个工厂方法（填表用） */

        /** 只观察。 */
        public static Target observe(String id, String layer, String title, String className,
                                     String methodName, String[] paramTypes,
                                     boolean optional, boolean enabled, String note) {
            return new Target(id, layer, title, className, methodName, paramTypes, optional, enabled,
                    KIND_MODE, MODE_OBSERVE, PROC_MAIN, 0, null, note);
        }

        /** 强制返回值（KIND_MODE + MODE_FORCE_*）。 */
        public static Target force(String id, String layer, String title, String className,
                                   String methodName, String[] paramTypes,
                                   boolean optional, boolean enabled, int mode, String note) {
            return new Target(id, layer, title, className, methodName, paramTypes, optional, enabled,
                    KIND_MODE, mode, PROC_MAIN, 0, null, note);
        }

        /** before 短路（A/B/G 三个业务钩子）。 */
        public static Target skip(String id, String layer, String title, String className,
                                  String methodName, String[] paramTypes,
                                  boolean optional, boolean enabled, int kind, String note) {
            return new Target(id, layer, title, className, methodName, paramTypes, optional, enabled,
                    kind, MODE_OBSERVE, PROC_MAIN, 0, null, note);
        }

        /**
         * 追加候选类名（v1.0.1 版本自愈）：混淆名变了但实现没变时，靠它继续挂上。
         * 返回**新实例**（字段仍然全 final，表本身不可变）。
         */
        public Target withAliases(String... aliases) {
            Target copy = new Target(id, layer, title, className, methodName, paramTypes, optional,
                    enabled, kind, mode, process, intValue, strValue, note);
            return new Target(copy, aliases);
        }

        /** 带别名的私有拷贝构造。 */
        private Target(Target src, String[] aliases) {
            this.id = src.id;
            this.layer = src.layer;
            this.title = src.title;
            this.className = src.className;
            this.classAliases = aliases == null ? null : aliases.clone();
            this.methodName = src.methodName;
            this.paramTypes = src.paramTypes;
            this.optional = src.optional;
            this.enabled = src.enabled;
            this.kind = src.kind;
            this.mode = src.mode;
            this.process = src.process;
            this.intValue = src.intValue;
            this.strValue = src.strValue;
            this.note = src.note;
        }

        /* ------------------------------------------------ 文本 */

        /** 给人看的完整签名：com.x.Y#a(ib.z) / com.x.Y#a(*) */
        public String signature() {
            StringBuilder sb = new StringBuilder();
            sb.append(className).append('#').append(methodName).append(paramText());
            return sb.toString();
        }

        /** 参数表文本：(ib.z) / () / (*) */
        public String paramText() {
            if (paramTypes == null) {
                return "(*)";
            }
            StringBuilder sb = new StringBuilder();
            sb.append('(');
            for (int i = 0; i < paramTypes.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(paramTypes[i]);
            }
            sb.append(')');
            return sb.toString();
        }

        /** 只留类名末段（弹窗一行里够用）：CarYardsActivity#onEventMainThread(ib.z) */
        public String shortSignature() {
            int dot = className.lastIndexOf('.');
            String simple = dot < 0 ? className : className.substring(dot + 1);
            return simple + '#' + methodName + paramText();
        }

        /** 期望行为的说明文本。 */
        public String expectation() {
            switch (kind) {
                case KIND_A_EXPIRY_EVENT:
                    return "→ 已登录时跳过 toast+finish";
                case KIND_B_SDK1006:
                    return "→ 1006 不投递过期事件";
                case KIND_G_BG_RESTART:
                    return "→ 码页 + 已登录时不重启 Splash";
                case KIND_MODE:
                default:
                    break;
            }
            switch (mode) {
                case MODE_FORCE_TRUE:
                    return "→ 强制 true";
                case MODE_FORCE_FALSE:
                    return "→ 强制 false";
                case MODE_FORCE_INT:
                    return "→ 强制 " + intValue;
                case MODE_FORCE_STRING:
                    return "→ 强制 \"" + strValue + "\"";
                case MODE_OBSERVE:
                default:
                    return "→ 仅观察";
            }
        }
    }

    /* ------------------------------------------------------------ 追踪点（v1.3.0 观测层） */

    /**
     * 一个追踪点。字段全部 final，数组 static final，运行时不可变。
     *
     * 与 {@link Target} 的区别：
     *   Target   = 业务钩子，有 kind/mode，可能短路（改行为）
     *   TracePoint = 观测钩子，只有 flags，**只能记录**（不改行为）
     * 所以两者刻意分开存：追踪点不进 TARGETS，就不会污染「模块是否生效」的判定，
     * 也不会让补扫盯着它们。
     */
    public static final class TracePoint {

        /** 稳定 id（日志里的 `TRACE: #N <id>` 就是它）。 */
        public final String id;

        /** 弹窗里一行说明（说「记录什么」）。 */
        public final String title;

        /** 目标类全名（也是 TR_ONLY_INSTANCE 的比对值）。 */
        public final String className;

        /** 方法名。 */
        public final String methodName;

        /** null = 按名挂第一个同名方法；空数组 = 精确零参；否则精确签名。 */
        public final String[] paramTypes;

        /** true = 找不到只报 MISSING，不算失败（预期缺失的项）。 */
        public final boolean optional;

        /** TR_* 位掩码。 */
        public final int flags;

        /** TR_PKG_PREFIX 的前缀（null = "com.dtchuxing."）。 */
        public final String filterPrefix;

        /** 分析备注：为什么盯这里、它能回答什么问题。 */
        public final String note;

        public TracePoint(String id, String title, String className, String methodName,
                          String[] paramTypes, boolean optional, int flags, String filterPrefix,
                          String note) {
            this.id = id;
            this.title = title;
            this.className = className;
            this.methodName = methodName;
            this.paramTypes = paramTypes;
            this.optional = optional;
            this.flags = flags;
            this.filterPrefix = filterPrefix;
            this.note = note;
        }

        public String signature() {
            StringBuilder sb = new StringBuilder();
            sb.append(className).append('#').append(methodName);
            if (paramTypes == null) {
                sb.append("(*)");
            } else {
                sb.append('(');
                for (int i = 0; i < paramTypes.length; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(paramTypes[i]);
                }
                sb.append(')');
            }
            return sb.toString();
        }
    }

    /* ------------------------------------------------------------ 目标表本体 */

    /**
     * 目标表。顺序 = 弹窗里的显示顺序（主项在前，可选兄弟项在后）。
     *
     * v1.8.1 共 **6 项**：A 主项 / A.paybus / A.buscode / B / G / PROBE。
     * 已删除的 4 条实验层（T2-C / T2-D / T2-F / T3-E）见 docs/12-cleanup.md。
     *
     * 每一项都对应 docs/02-analysis.md §4 的一行证据；行号见各自 note。
     */
    public static final Target[] TARGETS = {

            /* ======================================================== T1-A 出口拦截（主要修复） */
            Target.skip(
                    "A.event.expiry",
                    LAYER_A,
                    "跳过「信息已过期」事件退出",
                    "com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity",
                    "onEventMainThread",
                    new String[]{"ib.z"},
                    false,                    // primary：它和 B 决定「模块是否生效」
                    ENABLE_A,
                    KIND_A_EXPIRY_EVENT,
                    "报告 §4-A（高置信）：CarYardsActivity.smali:861-885 的 onEventMainThread(Lib/z;)V ，"
                            + ":882 调 finish() → 露出下层 MainActivity（用户看到的「跳回首页」）。"
                            + "ib.z 结构：public a:Z + a()Z（cache/apktool-full/.../ib/z.smali）。"
                            + "钩子只在 event.a==true 且 LoginState 判定已登录时跳过；false 事件照原逻辑放行。"),

            /* ======================================================== T1-B 生产点拦截 */
            Target.skip(
                    "B.sdk.1006",
                    LAYER_B,
                    "1006 错误不再投递「过期」事件",
                    "com.dtchuxing.dt_car_yard.ui.yard.widget.hzbuscode.AYardPassFragment$d",
                    "onError",
                    new String[]{"cn.yimatong.bean.Req"},
                    false,                    // primary
                    ENABLE_B,
                    KIND_B_SDK1006,
                    "报告 §4-B（高置信）：AYardPassFragment$d.smali:108 比较 SDKErr1006、:129 new ib.z(true)。"
                            + "Req 字段：code/msg/data（cn/yimatong/bean/Req.smali）；优先 getCode()，"
                            + "降级读字段 code，再降级 toString()，任一命中 1006 即跳过（不 post、不 toast）。"),

            /* ======================================================== T1-G 后台超时重启抑制（v1.4.0） */
            Target.skip(
                    "G.bg.splash.restart",
                    LAYER_G,
                    "阻断后台超时重启",
                    "mb.j",
                    "c",
                    new String[0],            // public c()V，零参
                    false,                    // primary：它是这一版的主修复
                    ENABLE_G,
                    KIND_G_BG_RESTART,
                    "真机追踪 + 静态复核（docs/07）：mb/j.smali:57-101 的 c()V 方法体只有 "
                            + "`if (background_time!=0 && 阈值!=0 && now-bg>阈值) mb.h.D1(true)`，"
                            + "零参、无其它副作用；唯一调用方是 BaseMvpActivity#onStart()"
                            + "（smali_classes5/com/dtchuxing/dtcommon/base/BaseMvpActivity.smali，"
                            + "排在 invoke-super onStart() 之后）。D1(true) → ARouter /app/splash + "
                            + "isfrombackground=true → Splash 自 finish → MainActivity。"
                            + "阈值来源：a()J = show_splash_interval_time(秒)*1000；"
                            + "时间戳来源：background_time(ms)。钩子只在「栈顶是乘车码页(TopActivity) "
                            + "且已登录(LoginState)」时跳过整个 c()；**不改 mb.h#D1 本身**（单一着力点，"
                            + "便于用 ENABLE_G 一键回退）。")
                    // v1.0.1 版本自愈：3.5.13(110) 里同一个 c()V 叫 lb.j（逐行相同，见 docs/16）。
                    // 版本表 TargetTable 会先给出这一版核对过的名字，别名是「表里没有的版本」的兜底。
                    .withAliases("lb.j", "mb.j"),

            /* ======================================================== T1-A 兄弟页（同一出口的复制品） */
            Target.skip(
                    "A.event.expiry.paybus",
                    LAYER_A,
                    "兄弟页：老版公交码页同样跳过",
                    "com.dtchuxing.buscode.ui.PayBusCodeActivity",
                    "onEventMainThread",
                    new String[]{"ib.z"},
                    true,                     // optional：缺失只报 OPTIONAL-MISSING
                    ENABLE_A_SIBLINGS,
                    KIND_A_EXPIRY_EVENT,
                    "与 A 逐字同构（smali_classes3/.../PayBusCodeActivity.smali:3642）：sput eb.a.b=false → finish()。"
                            + "从老版公交码入口进码时同样会被踹回首页，条件与 A 完全相同。"),

            Target.skip(
                    "A.event.expiry.buscode",
                    LAYER_A,
                    "兄弟页：乘车码子页同样跳过",
                    "com.dtchuxing.dt_car_yard.ui.yard.widget.buscode.BusCodeFragment",
                    "onEventMainThread",
                    new String[]{"ib.z"},
                    true,
                    ENABLE_A_SIBLINGS,
                    KIND_A_EXPIRY_EVENT,
                    "同构（smali_classes5/.../buscode/BusCodeFragment.smali:2747）：getActivity().finish()。"
                            + "它是 CarYardsActivity 内「公交卡码」子页，同样会整页退出。"),

            /* ======================================================== 链路探针 */
            Target.observe(
                    "probe.splash.onCreate",
                    LAYER_PROBE,
                    "链路探针：启动页 onCreate（仅观察）",
                    "com.dtchuxing.app.ui.SplashActivity",
                    "onCreate",
                    new String[]{"android.os.Bundle"},
                    true,
                    ENABLE_PROBE,
                    "launcher Activity，只要 App 能启动就一定存在且 onCreate 必然被调用一次 —— "
                            + "用来证明「类解析→反射找方法→挂钩→弹窗」整条链路是通的。未知返回类型只观察。"),
    };

    /* ------------------------------------------------ 版本自愈（v1.0.1）：候选名解析 */

    /**
     * 某个目标在指定版本下**依次尝试**的类名：版本表命中的名字 → 表里登记的名字 → 别名数组。
     *
     * <p>顺序是有意的：先信「这一版核对过的名字」，再退回「写表时的名字」，最后才是别名。
     * 三者都失败 = 真的没这个人（或者 App 换了实现），弹窗照旧报 MISSING 并把候选列出来。
     */
    public static String[] candidateClassNames(Target t, int appVersionCode) {
        if (t == null) {
            return new String[0];
        }
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<String>();
        String healed = SelfHeal.classNameFor(t.id, appVersionCode);
        if (healed != null && healed.length() > 0) {
            set.add(healed);                        // ① 运行期自愈（结构指纹）——版本漂移时最先信它
        }
        String fromTable = TargetTable.className(appVersionCode, t.id);
        if (fromTable != null && fromTable.length() > 0) {
            set.add(fromTable);
        }
        if (t.className != null && t.className.length() > 0) {
            set.add(t.className);
        }
        if (t.classAliases != null) {
            for (int i = 0; i < t.classAliases.length; i++) {
                String a = t.classAliases[i];
                if (a != null && a.length() > 0) {
                    set.add(a);
                }
            }
        }
        return set.toArray(new String[0]);
    }

    /**
     * 登录门（LoginState ①级）的候选类名：自愈 → 版本表 → 3.5.14 名 → 3.5.13 名。
     * 拿不到就返回空数组（LoginState 会照常降级到 ②prefs）。
     */
    public static String[] loginClassCandidates(int appVersionCode) {
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<String>();
        String healed = SelfHeal.classNameFor("L", appVersionCode);
        if (healed != null && healed.length() > 0) {
            set.add(healed);
        }
        String fromTable = TargetTable.loginClass(appVersionCode);
        if (fromTable != null && fromTable.length() > 0) {
            set.add(fromTable);
        }
        set.add("mb.k");
        set.add("lb.k");
        return set.toArray(new String[0]);
    }

    /**
     * 某个目标在指定版本下实际要匹配的参数类型：自愈命中的优先（如 3.5.13 的 hb.x），
     * 否则用表里写的（ib.z），再不行还有 Hooker 的「唯一同名重载」兜底。
     */
    public static String[] effectiveParamTypes(Target t, int appVersionCode) {
        if (t == null) {
            return null;
        }
        String healed = SelfHeal.paramFor(t.id, appVersionCode);
        if (healed != null && healed.length() > 0) {
            return new String[]{healed};
        }
        // 版本表里的 A 层参数类型（3.5.13 是 hb.x）：只在 kind 是 A 家族时生效，
        // 免得把别的目标的参数也改了。
        if (t.kind == KIND_A_EXPIRY_EVENT && t.paramTypes != null && t.paramTypes.length == 1) {
            String fromTable = TargetTable.eventParam(appVersionCode);
            if (fromTable != null && fromTable.length() > 0) {
                return new String[]{fromTable};
            }
        }
        return t.paramTypes;
    }

    /* ------------------------------------------------------------ 追踪点表本体（v1.3.0） */
    /**
     * 观测层追踪点清单。顺序 = 安装顺序 = 日志里首次出现的顺序参考。
     *
     * 全部**只观察**：不短路、不改返回值、不拦 finish（Track 类里没有 beforeSkip 实现，
     * after 永远返回 KEEP）。签名照抄 docs/02-analysis.md §5 与 docs/05-session-refresh.md，
     * 找不到只记 MISSING 并继续 —— 绝不中断安装。
     */
    public static final TracePoint[] TRACE_POINTS = {

            /* ==================================================== 码页宿主：生命周期（进入/离开时刻 + Intent） */

            new TracePoint(
                    "T.act.onCreate",
                    "码页宿主 onCreate（进入时刻 + 启动 Intent + 谁拉起它）",
                    "com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity",
                    "onCreate",
                    new String[]{"android.os.Bundle"},
                    false,
                    TR_INTENT | TR_STACK | TR_ONLY_INSTANCE | TR_FIRST_ONLY,
                    null,
                    "报告 §5.1（CarYardsActivity.smali:803-843）。栈能直接回答「快捷方式直拉码页」"
                            + "还是「Splash 接走再跳」——这是两种完全不同的成因。"
                            + "v1.4.0 起本点只在**首次命中**打印（一次性事实，重复打印只是噪音）。"),

            new TracePoint(
                    "T.act.onResume",
                    "码页宿主 onResume（可见时刻）",
                    "com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity",
                    "onResume",
                    new String[0],
                    false,
                    TR_ONLY_INSTANCE | TR_FIRST_ONLY,
                    null,
                    "CarYardsActivity.smali:907。配合 onStop/onDestroy 判断「页面到底活了多久」。"
                            + "v1.4.0 起只在首次命中打印。"),

            new TracePoint(
                    "T.act.onStart",
                    "码页宿主 onStart",
                    "com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity",
                    "onStart",
                    new String[0],
                    false,
                    TR_ONLY_INSTANCE | TR_FIRST_ONLY,
                    null,
                    "CarYardsActivity.smali:915。v1.4.0 起只在首次命中打印"
                            + "（注意：T1-G 盯的 mb.j#c() 就是在 BaseMvpActivity#onStart() 里被调用的）。"),

            new TracePoint(
                    "T.act.onStop",
                    "码页宿主 onStop（离开时刻）",
                    "com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity",
                    "onStop",
                    new String[0],
                    true,                     // 本类没声明 → 沿父类链找到 BaseMvpActivity#onStop
                    TR_ONLY_INSTANCE | TR_FIRST_ONLY,
                    null,
                    "CarYardsActivity **没有** onStop（实测只在 BaseMvpActivity.smali:500 声明），"
                            + "所以按父类链挂钩 + instance 过滤；MISSING 属预期。v1.4.0 起只在首次命中打印。"),

            new TracePoint(
                    "T.act.onDestroy",
                    "码页宿主 onDestroy（销毁时刻）",
                    "com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity",
                    "onDestroy",
                    new String[0],
                    false,
                    TR_ONLY_INSTANCE,
                    null,
                    "CarYardsActivity.smali:845。与 T.sys.finish 配对即可区分"
                            + "「被 finish」与「被系统回收」。"),

            /* ==================================================== 码页宿主：三个关键方法 */

            new TracePoint(
                    "T.act.d5",
                    "码页宿主 d5()（会话/登录前置校验链）",
                    "com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity",
                    "d5",
                    new String[0],
                    false,
                    0,
                    null,
                    "CarYardsActivity.smali:532。d5() = just(X4()) → flatMap(b5) → filter(c5) → subscribe(a)，"
                            + "其中 C0() 分支静态不可达（见 docs/06-trace-build.md §3）——"
                            + "这里留痕是为了在真机上**证伪**它。"),

            new TracePoint(
                    "T.act.X4",
                    "码页宿主 X4()（是否需要登录，返回 user_id==0）",
                    "com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity",
                    "X4",
                    new String[0],
                    false,
                    TR_RET,
                    null,
                    "CarYardsActivity.smali:506 = mb.k.b().d()。返回值决定 d5() 走哪个分支。"),

            new TracePoint(
                    "T.act.e5",
                    "码页宿主 e5(int)（切换卡片/码类型）",
                    "com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity",
                    "e5",
                    new String[]{"int"},
                    false,
                    TR_ARGS,
                    null,
                    "CarYardsActivity.smali:572。initView() 会先调 e5(0)（:714）。"),

            new TracePoint(
                    "T.act.onNewIntent",
                    "码页宿主 onNewIntent(Intent)（是否被复用 intent）",
                    "com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity",
                    "onNewIntent",
                    new String[]{"android.content.Intent"},
                    true,                     // 3.5.14 实测没有这个方法 → MISSING 属预期
                    TR_INTENT | TR_ONLY_INSTANCE,
                    null,
                    "报告 §6.1-E 说该类**没有** onNewIntent（清单也没声明 launchMode）。"
                            + "登记它是为了「哪天出现了」能立刻发现 —— 那意味着 App 改了启动方式。"),

            /* ==================================================== 首页 / 启动页：时序与入口 */

            new TracePoint(
                    "T.main.onCreate",
                    "首页 MainActivity onCreate（跳首页的时刻 + 谁跳的）",
                    "com.dtchuxing.main.MainActivity",
                    "onCreate",
                    new String[]{"android.os.Bundle"},
                    false,
                    TR_INTENT | TR_STACK | TR_ONLY_INSTANCE,
                    null,
                    "报告 §5.1。它出现的那一刻就是「已经回首页」的证据；栈里的 ARouter/调用方"
                            + "直接指出是谁发起的跳转（mb.h#C0 会被点名）。"),

            new TracePoint(
                    "T.splash.onResume",
                    "启动页 SplashActivity onResume（快捷方式是否被 Splash 接走）",
                    "com.dtchuxing.app.ui.SplashActivity",
                    "onResume",
                    new String[0],
                    false,
                    TR_INTENT | TR_ONLY_INSTANCE,
                    null,
                    "SplashActivity.smali:756。与 T.act.onCreate 的 Intent 一对比就能判定"
                            + "「快捷方式直拉码页」vs「被 Splash 接走再跳首页」。"),

            /* ==================================================== 回首页门面 / finish：真凶在此 */

            new TracePoint(
                    "T.home.C0",
                    "回首页门面 mb.h#C0()（★ 谁调它一目了然）",
                    "mb.h",
                    "C0",
                    new String[0],
                    false,
                    TR_STACK | TR_ALWAYS,
                    null,
                    "报告 §4-E（高）：public static（smali_classes5/mb/h.smali:519），方法体只有 "
                            + "ARouter.build(\"/main/main\").navigation()。静态方法 → thisObject=null，"
                            + "不需要 instance 过滤。栈就是本版的核心证据。v1.4.0 起本点**不受节流**"
                            + "（每次命中都打：跳首页是低频事件，漏一次就断证据链）。"),

            new TracePoint(
                    "T.sys.finish",
                    "任何 dtchuxing Activity 的 finish()（★ 谁结束了页面）",
                    "android.app.Activity",
                    "finish",
                    new String[0],
                    false,
                    TR_STACK | TR_PKG_PREFIX | TR_ALWAYS,
                    "com.dtchuxing.",
                    "v1.3.0 按 lead 要求放宽：**凡是 com.dtchuxing.* 的 Activity 被 finish 都记**"
                            + "（不只 CarYardsActivity）——实测里码页可能是被别的类结束掉的。"
                            + "只观察，不拦（这一版不允许拦截 finish）。v1.4.0 起**不受节流**："
                            + "每次 finish 都要留痕，否则「闪一下就关掉」的那一次可能正好被节流吞掉。"),

            new TracePoint(
                    "T.sys.onDestroy",
                    "任何 dtchuxing Activity 的 onDestroy()（finish 还是被系统回收）",
                    "android.app.Activity",
                    "onDestroy",
                    new String[0],
                    false,
                    TR_PKG_PREFIX,
                    "com.dtchuxing.",
                    "与 T.sys.finish 配对读：先 finish 后 onDestroy = 被代码结束；"
                            + "只有 onDestroy 没有 finish = 被系统/父页面回收。"),

            /* ==================================================== 一码通 SDK：1006 的两个判定点 */

            new TracePoint(
                    "T.sdk.init",
                    "OneCard.init(InitParams, OnInitListener)（次数 + token 尾4 + 耗时）",
                    "cn.yimatong.OneCard",
                    "init",
                    new String[]{"cn.yimatong.bean.apprequest.InitParams",
                            "cn.yimatong.listener.applistener.OnInitListener"},
                    false,
                    TR_TOKEN,
                    null,
                    "全 APK 唯一一处 OneCard.init 调用点是 AYardPassFragment#t3()（docs/05 §1）。"
                            + "调用次数 + token 尾 4 位 + 耗时，直接看出「有没有重建会话」。"),

            new TracePoint(
                    "T.sdk.checkToken",
                    "c.a#a(String)Z（1006 判定点：KeyBean 缺失 or token 错配）",
                    "c.a",
                    "a",
                    new String[]{"java.lang.String"},
                    false,
                    TR_TOKEN | TR_RET | TR_ALWAYS,
                    null,
                    "c/a.smali:3262。返回 false 的两个分支：KeyManager.isExists(serverPubkey) 为假"
                            + "（KeyBean 缺失）或 appToken != 传入 token（token 错配）。"
                            + "日志里 `T.sdk.checkToken RETURN false` 就是 1006 的直接证据。"
                            + "v1.4.0 起**不受节流**（判定点，每次都要看到结论）。"),

            /* ==================================================== 码页子页：init 阶梯的三个点 */

            new TracePoint(
                    "T.yard.t3",
                    "AYardPassFragment#t3()（重走 init 阶梯）",
                    "com.dtchuxing.dt_car_yard.ui.yard.widget.hzbuscode.AYardPassFragment",
                    "t3",
                    new String[0],
                    false,
                    0,
                    null,
                    "AYardPassFragment.smali:1530。docs/05 §3.2 的步 5 就是调它。"),

            new TracePoint(
                    "T.yard.b4",
                    "AYardPassFragment#b4()（取二维码状态）",
                    "com.dtchuxing.dt_car_yard.ui.yard.widget.hzbuscode.AYardPassFragment",
                    "b4",
                    new String[0],
                    false,
                    0,
                    null,
                    "AYardPassFragment.smali:1023 → OneCard.getQrCodeStatus(token, b)。"),

            new TracePoint(
                    "T.yard.N4",
                    "AYardPassFragment#N4()（取二维码数据）",
                    "com.dtchuxing.dt_car_yard.ui.yard.widget.hzbuscode.AYardPassFragment",
                    "N4",
                    new String[0],
                    false,
                    0,
                    null,
                    "AYardPassFragment.smali:834 → OneCard.getQrCode(token, d)。"
                            + "t3 → b4 → N4 的调用序就是「取码阶梯」的时序证据。"),
    };

    /* ------------------------------------------------------------ 环境存在性探针 */

    /**
     * 环境探针：只做 Class.forName 存在性检查（**不挂钩**），用于判断 App 结构是否整体变化。
     *
     * 挑法（报告 §5）：CarYardsFragment（码页容器）、BusCodeFragment（公交卡码子页）、
     * MainActivity（首页 / 被露出的那一层）、SplashActivity（初始化链入口）、mb.k（登录态门面）。
     * 这五个只要有一个不见了，就说明 App 结构动过，TARGETS 里的类名/方法名都要重新核对。
     */
    public static final String[] ENV_PROBES = {
            "com.dtchuxing.dt_car_yard.ui.yard.fragment.CarYardsFragment",
            "com.dtchuxing.dt_car_yard.ui.yard.widget.buscode.BusCodeFragment",
            "com.dtchuxing.main.MainActivity",
            "com.dtchuxing.app.ui.SplashActivity",
            "mb.k",
    };

    /* ------------------------------------------------------------ T1-C 已删除（v1.8.0） */

    /* 原来这里有一张 5 项的「自愈链路自检」表（配合已删除的会话自愈层使用），
     * 随 T1-C 整层一起删除。原因与证据见 docs/13-drop-t1c.md；代码留在
     * archive/dropped-t1c-20261207/。 */

    private Targets() {
    }

    /** @return 指定进程下应当处理的目标（PROC_MAIN 只在主进程算数）。 */
    public static Target[] forProcess(boolean mainProcess) {
        if (mainProcess) {
            return TARGETS;
        }
        java.util.ArrayList<Target> out = new java.util.ArrayList<Target>();
        for (int i = 0; i < TARGETS.length; i++) {
            if (TARGETS[i].process == PROC_ALL) {
                out.add(TARGETS[i]);
            }
        }
        return out.toArray(new Target[0]);
    }
}
