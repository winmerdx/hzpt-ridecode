/*
 * 临时验证脚手架（不打包进模块）：在桌面 JVM 上直接跑 DexIndex，确认运行期解析器
 * 对真实 dex 的行为与 scripts/drift-fingerprint.py 一致。
 * 用法：java -cp out Harness <apk>
 */
import io.github.winmerdx.ridecode.DexIndex;

import java.io.File;
import java.util.Map;

public final class Harness {

    public static void main(String[] a) throws Exception {
        File apk = new File(a[0]);
        long t0 = System.currentTimeMillis();
        Map<String, DexIndex.ClassInfo> idx =
                DexIndex.parse(apk, new String[]{"background_time", "show_splash_interval_time", "onProfileSignOff"});
        long t1 = System.currentTimeMillis();
        System.out.println("classes=" + idx.size() + "  parse=" + (t1 - t0) + "ms");

        // ---- G
        String g = null;
        for (DexIndex.ClassInfo ci : idx.values()) {
            if (ci.literals.contains("background_time")
                    && ci.literals.contains("show_splash_interval_time")
                    && ci.hasZeroArgVoidWithCode()) {
                System.out.println("G cand: " + ci.desc);
                if (g == null) {
                    g = ci.desc;
                }
            }
        }
        System.out.println("G = " + dotted(g));

        // ---- L
        for (DexIndex.ClassInfo ci : idx.values()) {
            if (ci.hasMethod("d", "Z", "") && ci.hasStaticSelfFactory()
                    && ci.invokedNames.contains("onProfileSignOff")) {
                System.out.println("L = " + dotted(ci.desc));
            }
        }

        // ---- A
        String[] hosts = {"CarYardsActivity", "PayBusCodeActivity", "BusCodeFragment"};
        for (DexIndex.ClassInfo ci : idx.values()) {
            String s = simple(ci.desc);
            boolean isHost = false;
            for (String h : hosts) {
                if (h.equals(s)) {
                    isHost = true;
                }
            }
            if (!isHost) {
                continue;
            }
            for (int i = 0; i < ci.methods.size(); i++) {
                String[] m = ci.methods.get(i);
                if ("onEventMainThread".equals(m[0]) && m[2].indexOf(',') < 0) {
                    DexIndex.ClassInfo pc = idx.get(m[2]);
                    System.out.println("A host=" + s + " param=" + m[2]
                            + (pc == null ? " (未索引)" : " boolFields=" + pc.boolFields));
                }
            }
        }
    }

    private static String dotted(String d) {
        if (d == null) {
            return "null";
        }
        return d.startsWith("L") && d.endsWith(";")
                ? d.substring(1, d.length() - 1).replace('/', '.') : d;
    }

    private static String simple(String d) {
        String x = dotted(d);
        int i = x.lastIndexOf('.');
        return i < 0 ? x : x.substring(i + 1);
    }
}
