/*
 * project : hzpt-ridecode (LSPosed / npatch module for com.dtdream.publictransit)
 * purpose : 运行期 dex 索引器 —— 目标 App 一升级、混淆名一换，就在目标进程里直接把「类 → 引用的字符串 /
 *           方法签名 / 布尔字段数 / 调用目标」建出来，供 SelfHeal 用结构指纹重新定位挂钩点。
 *           纯手写解析（无依赖），只解析**命中了标记字符串**的 dex（10 个 dex 里通常只有 1~2 个要读）。
 * input   : 目标 App 的 APK 文件（npatch 本地模式下是 patched 包内嵌的 assets/npatch/origin.apk）
 * output  : Map<类描述符, ClassInfo>；ClassInfo = 方法表 + 字面量集合 + 布尔字段数 + 调用目标
 * note    : 三个 dex 细节容易踩，这里都按规范处理了（踩过才知道）：
 *           1) class_data 的 static_fields / instance_fields 是**两个独立列表**，field_idx_diff 各自从 0 起；
 *           2) direct_methods / virtual_methods 同理，method_idx_diff 也是各自从 0 起；
 *           3) field_ids 的下标是**dex 内局部**的，所以「static final String 常量 → 字面量」的映射
 *              必须每个 dex 单独建，不能跨 dex 共用。
 *           指令宽度表与 scripts/drift-fingerprint.py 同源；不认识的指令整方法放弃（宁缺勿错）。
 *           全程 try/catch：任何异常都只让「自愈失效」，绝不抛到注入流程。
 */
package io.github.winmerdx.ridecode;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class DexIndex {

    /** 一个类的索引结果。 */
    public static final class ClassInfo {
        public final String desc;
        public final List<String[]> methods = new ArrayList<String[]>();   // {name, ret, paramsCsv, hasCode}
        public final Set<String> literals = new HashSet<String>();
        public final Set<Integer> sgetFields = new HashSet<Integer>();
        public final List<String> invokedNames = new ArrayList<String>();
        public int boolFields;
        public int instanceFields;

        ClassInfo(String desc) {
            this.desc = desc;
        }

        void mergeFrom(ClassInfo o) {
            methods.addAll(o.methods);
            literals.addAll(o.literals);
            sgetFields.addAll(o.sgetFields);
            invokedNames.addAll(o.invokedNames);
            boolFields += o.boolFields;
            instanceFields += o.instanceFields;
        }

        public boolean hasMethod(String name, String ret, String paramsCsv) {
            for (int i = 0; i < methods.size(); i++) {
                String[] m = methods.get(i);
                if (m[0].equals(name) && m[1].equals(ret) && m[2].equals(paramsCsv)) {
                    return true;
                }
            }
            return false;
        }

        public boolean hasZeroArgVoidWithCode() {
            for (int i = 0; i < methods.size(); i++) {
                String[] m = methods.get(i);
                if (m[1].equals("V") && m[2].length() == 0 && m[3].equals("1")) {
                    return true;
                }
            }
            return false;
        }

        public boolean hasStaticSelfFactory() {
            for (int i = 0; i < methods.size(); i++) {
                String[] m = methods.get(i);
                if (m[1].equals(desc) && m[2].length() == 0) {
                    return true;
                }
            }
            return false;
        }
    }

    private DexIndex() {
    }

    /* ------------------------------------------------------------------ 入口 */

    public static Map<String, ClassInfo> parse(File apk, String[] markers) throws IOException {
        Map<String, ClassInfo> out = new HashMap<String, ClassInfo>();
        ZipFile zip = new ZipFile(apk);
        try {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (!isDex(e.getName())) {
                    continue;
                }
                byte[] data = readAll(zip.getInputStream(e));
                if (data.length < 112 || !startsWithDexMagic(data)) {
                    continue;
                }
                if (markers != null && markers.length > 0 && !containsAny(data, markers)) {
                    continue;
                }
                try {
                    Map<String, ClassInfo> local = new HashMap<String, ClassInfo>();
                    parseDex(data, local);
                    merge(out, local);
                } catch (Throwable ignored) {
                    // 单个 dex 解析失败不影响其它 dex
                }
            }
        } finally {
            closeQuietly(zip);
        }
        return out;
    }

    private static void merge(Map<String, ClassInfo> out, Map<String, ClassInfo> local) {
        for (Map.Entry<String, ClassInfo> e : local.entrySet()) {
            ClassInfo have = out.get(e.getKey());
            if (have == null) {
                out.put(e.getKey(), e.getValue());
            } else {
                have.mergeFrom(e.getValue());
            }
        }
    }

    /** 目标 APK 里如果内嵌了 npatch 的 origin.apk，抽到 cache 目录并返回它（没有就返回原文件）。 */
    public static File resolveOriginApk(File apk, File cacheDir) {
        ZipFile zip = null;
        try {
            zip = new ZipFile(apk);
            ZipEntry e = zip.getEntry("assets/npatch/origin.apk");
            if (e == null) {
                return apk;
            }
            File out = new File(cacheDir, "hzpt-origin.apk");
            if (out.exists() && out.length() == e.getSize()) {
                return out;
            }
            InputStream is = zip.getInputStream(e);
            try {
                FileOutputStream os = new FileOutputStream(out);
                try {
                    byte[] buf = new byte[64 * 1024];
                    int r;
                    while ((r = is.read(buf)) > 0) {
                        os.write(buf, 0, r);
                    }
                } finally {
                    closeQuietly(os);
                }
            } finally {
                closeQuietly(is);
            }
            return out;
        } catch (Throwable t) {
            return apk;
        } finally {
            closeQuietly(zip);
        }
    }

    /* ------------------------------------------------------------------ dex 解析 */

    private static void parseDex(byte[] d, Map<String, ClassInfo> out) {
        int stringIdsSize = u4(d, 56);
        int stringIdsOff = u4(d, 60);
        int typeIdsSize = u4(d, 64);
        int typeIdsOff = u4(d, 68);
        int protoIdsSize = u4(d, 72);
        int protoIdsOff = u4(d, 76);
        int fieldIdsSize = u4(d, 80);
        int fieldIdsOff = u4(d, 84);
        int methodIdsSize = u4(d, 88);
        int methodIdsOff = u4(d, 92);
        int classDefsSize = u4(d, 96);
        int classDefsOff = u4(d, 100);

        String[] strings = new String[stringIdsSize];
        for (int i = 0; i < stringIdsSize; i++) {
            strings[i] = readString(d, u4(d, stringIdsOff + i * 4));
        }
        String[] types = new String[typeIdsSize];
        for (int i = 0; i < typeIdsSize; i++) {
            types[i] = strings[u4(d, typeIdsOff + i * 4)];
        }
        String[] protoRet = new String[protoIdsSize];
        String[] protoParams = new String[protoIdsSize];
        for (int i = 0; i < protoIdsSize; i++) {
            int base = protoIdsOff + i * 12;
            protoRet[i] = types[u4(d, base + 4)];
            protoParams[i] = readParams(d, types, u4(d, base + 8));
        }
        String[] mName = new String[methodIdsSize];
        int[] mProto = new int[methodIdsSize];
        for (int i = 0; i < methodIdsSize; i++) {
            int base = methodIdsOff + i * 8;
            mProto[i] = u2(d, base + 2);
            mName[i] = strings[u4(d, base + 4)];
        }

        // 本 dex 内：static final String 字段 → 字面量（sput-object 配对）
        Map<Integer, String> staticLiteral = new HashMap<Integer, String>();

        for (int ci = 0; ci < classDefsSize; ci++) {
            int base = classDefsOff + ci * 32;
            String desc = types[u4(d, base)];
            int classDataOff = u4(d, base + 24);
            ClassInfo info = out.get(desc);
            if (info == null) {
                info = new ClassInfo(desc);
                out.put(desc, info);
            }
            if (classDataOff == 0) {
                continue;
            }
            int[] cur = new int[]{classDataOff};
            int staticFields = uleb(d, cur);
            int instanceFields = uleb(d, cur);
            int directMethods = uleb(d, cur);
            int virtualMethods = uleb(d, cur);

            // ① static fields（自己的 idx 基准）
            int fidx = 0;
            for (int i = 0; i < staticFields; i++) {
                fidx += uleb(d, cur);
                uleb(d, cur);
                if (fidx < fieldIdsSize && "Z".equals(fieldType(d, types, fieldIdsOff, fidx))) {
                    info.boolFields++;
                }
            }
            // ② instance fields（idx 基准重置！）
            fidx = 0;
            for (int i = 0; i < instanceFields; i++) {
                fidx += uleb(d, cur);
                uleb(d, cur);
                info.instanceFields++;
                if (fidx < fieldIdsSize && "Z".equals(fieldType(d, types, fieldIdsOff, fidx))) {
                    info.boolFields++;
                }
            }
            // ③ direct methods（idx 基准自己一套）
            int midx = 0;
            for (int i = 0; i < directMethods; i++) {
                midx += uleb(d, cur);
                uleb(d, cur);
                int codeOff = uleb(d, cur);
                readMethod(d, strings, mName, mProto, protoRet, protoParams, midx, codeOff,
                        info, staticLiteral);
            }
            // ④ virtual methods（idx 基准重置！）
            midx = 0;
            for (int i = 0; i < virtualMethods; i++) {
                midx += uleb(d, cur);
                uleb(d, cur);
                int codeOff = uleb(d, cur);
                readMethod(d, strings, mName, mProto, protoRet, protoParams, midx, codeOff,
                        info, staticLiteral);
            }
        }

        // 本 dex 内：把「引用到的 static final String 常量」的字面量并进类
        for (ClassInfo ci : out.values()) {
            for (Integer fid : ci.sgetFields) {
                String lit = staticLiteral.get(fid);
                if (lit != null) {
                    ci.literals.add(lit);
                }
            }
        }
    }

    private static void readMethod(byte[] d, String[] strings, String[] mName, int[] mProto,
                                   String[] protoRet, String[] protoParams, int midx, int codeOff,
                                   ClassInfo info, Map<Integer, String> staticLiteral) {
        if (midx < 0 || midx >= mName.length) {
            return;
        }
        int proto = mProto[midx];
        String ret = proto < protoRet.length ? protoRet[proto] : "V";
        String params = proto < protoParams.length ? protoParams[proto] : "";
        info.methods.add(new String[]{mName[midx], ret, params, codeOff != 0 ? "1" : "0"});
        if (codeOff == 0) {
            return;
        }
        try {
            scanCode(d, strings, mName, codeOff, info, staticLiteral, "<clinit>".equals(mName[midx]));
        } catch (Throwable ignored) {
            // 该方法放弃
        }
    }

    private static String fieldType(byte[] d, String[] types, int fieldIdsOff, int fidx) {
        int base = fieldIdsOff + fidx * 8;
        int typeIdx = u2(d, base + 2);
        return typeIdx < types.length ? types[typeIdx] : "?";
    }

    /** 扫描一个方法的 code_item：字面量 / sget 字段 / sput 配对 / 调用目标。 */
    private static void scanCode(byte[] d, String[] strings, String[] mName, int codeOff,
                                 ClassInfo info, Map<Integer, String> staticLiteral,
                                 boolean isClinit) {
        int insnsSize = u4(d, codeOff + 12);
        int p = codeOff + 16;
        int end = p + insnsSize * 2;
        Map<Integer, String> lastStr = new HashMap<Integer, String>();
        while (p < end) {
            int unit = u2(d, p);
            if (unit == 0x0100) {
                int size = u2(d, p + 2);
                p += (size * 2 + 4) * 2;
                continue;
            }
            if (unit == 0x0200) {
                int size = u2(d, p + 2);
                p += (size * 4 + 2) * 2;
                continue;
            }
            if (unit == 0x0300) {
                int width = u2(d, p + 2);
                int size = u4(d, p + 4);
                p += 8 + width * size;
                continue;
            }
            int op = unit & 0xFF;
            int w = widthOf(op);
            if (w == 0) {
                return;
            }
            if (op == 0x1A) {
                int idx = u2(d, p + 2);
                if (idx < strings.length) {
                    info.literals.add(strings[idx]);
                    lastStr.put((unit >> 8) & 0xFF, strings[idx]);
                }
            } else if (op == 0x1B) {
                int idx = u4(d, p + 2);
                if (idx < strings.length) {
                    info.literals.add(strings[idx]);
                    lastStr.put((unit >> 8) & 0xFF, strings[idx]);
                }
            } else if (op >= 0x60 && op <= 0x66) {
                info.sgetFields.add(u2(d, p + 2));
            } else if (op == 0x67) {
                int fid = u2(d, p + 2);
                String lit = lastStr.get((unit >> 8) & 0xFF);
                if (isClinit && lit != null) {
                    staticLiteral.put(fid, lit);
                }
            } else if ((op >= 0x6E && op <= 0x72) || (op >= 0x74 && op <= 0x78)) {
                int mid = u2(d, p + 2);
                if (mid < mName.length) {
                    info.invokedNames.add(mName[mid]);
                }
            }
            p += w * 2;
        }
    }

    /* ------------------------------------------------------------------ 工具 */

    private static boolean isDex(String n) {
        if (!n.startsWith("classes") || !n.endsWith(".dex")) {
            return false;
        }
        String mid = n.substring(7, n.length() - 4);
        for (int i = 0; i < mid.length(); i++) {
            if (!Character.isDigit(mid.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWithDexMagic(byte[] d) {
        return d[0] == 'd' && d[1] == 'e' && d[2] == 'x' && d[3] == '\n';
    }

    private static boolean containsAny(byte[] hay, String[] needles) {
        for (int i = 0; i < needles.length; i++) {
            if (indexOf(hay, needles[i])) {
                return true;
            }
        }
        return false;
    }

    private static boolean indexOf(byte[] hay, String needle) {
        if (needle == null || needle.length() == 0) {
            return false;
        }
        byte[] n = needle.getBytes();
        outer:
        for (int i = 0; i + n.length <= hay.length; i++) {
            if (hay[i] != n[0]) {
                continue;
            }
            for (int j = 1; j < n.length; j++) {
                if (hay[i + j] != n[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static String readParams(byte[] d, String[] types, int off) {
        if (off == 0) {
            return "";
        }
        int n = u4(d, off);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            int t = u2(d, off + 4 + i * 2);
            if (i > 0) {
                sb.append(',');
            }
            sb.append(t < types.length ? types[t] : "?");
        }
        return sb.toString();
    }

    private static String readString(byte[] d, int off) {
        int[] cur = new int[]{off};
        uleb(d, cur);
        int start = cur[0];
        int end = start;
        while (end < d.length && d[end] != 0) {
            end++;
        }
        return new String(d, start, end - start, java.nio.charset.Charset.forName("UTF-8"));
    }

    private static int uleb(byte[] d, int[] cur) {
        int result = 0;
        int shift = 0;
        int p = cur[0];
        while (p < d.length) {
            int b = d[p++] & 0xFF;
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                break;
            }
            shift += 7;
        }
        cur[0] = p;
        return result;
    }

    private static int u4(byte[] d, int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8)
                | ((d[off + 2] & 0xFF) << 16) | ((d[off + 3] & 0xFF) << 24);
    }

    private static int u2(byte[] d, int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8);
    }

    private static byte[] readAll(InputStream is) throws IOException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 20);
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = is.read(buf)) > 0) {
                bos.write(buf, 0, r);
            }
            return bos.toByteArray();
        } finally {
            closeQuietly(is);
        }
    }

    private static void closeQuietly(Closeable c) {
        if (c == null) {
            return;
        }
        try {
            c.close();
        } catch (Throwable ignored) {
        }
    }

    /* ------------------------------------------------------------------ 指令宽度 */

    private static int widthOf(int op) {
        switch (op) {
            case 0x13: case 0x15: case 0x16: case 0x19: case 0x1A: case 0x1C: case 0x1D:
            case 0x1E: case 0x1F: case 0x20: case 0x21: case 0x22: case 0x23: case 0x29:
            case 0x27: case 0x28: case 0xFE: case 0xFF:
                return op == 0x27 || op == 0x28 || op == 0x1D || op == 0x1E ? 1 : 2;
            case 0x14: case 0x17: case 0x1B: case 0x24: case 0x25: case 0x26:
            case 0x2A: case 0x2B: case 0x2C: case 0xFC: case 0xFD:
                return 3;
            case 0x18: case 0xFA: case 0xFB:
                return 5;
            default:
                break;
        }
        if (op <= 0x12) {
            return 1;
        }
        if (op >= 0x2D && op <= 0x31) {
            return 2;
        }
        if (op >= 0x32 && op <= 0x3D) {
            return 2;
        }
        if (op >= 0x44 && op <= 0x6D) {
            return 2;
        }
        if ((op >= 0x6E && op <= 0x72) || (op >= 0x74 && op <= 0x78)) {
            return 3;
        }
        if (op >= 0x7B && op <= 0x8F) {
            return 1;
        }
        if (op >= 0x90 && op <= 0xAF) {
            return 2;
        }
        if (op >= 0xB0 && op <= 0xCF) {
            return 1;
        }
        if (op >= 0xD0 && op <= 0xE2) {
            return 2;
        }
        return 0;
    }
}
