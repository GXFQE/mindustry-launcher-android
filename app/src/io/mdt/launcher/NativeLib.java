package io.mdt.launcher;

import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 插件自带的 native 库：从插件 APK 的 {@code lib/<abi>/} 解到**内部存储**再 {@code System.load}。
 *
 * <p>落点 {@code app_hub/natives/plugins/<id>/<ver>/<abi>/lib<name>.so}：按插件版本分目录，
 * 两个版本不会互相覆盖。解出来的文件**只读**（与 dex 同一条纪律：可写的动态库不加载）。
 *
 * <p>插件 APK 里的 {@code .so} 须按 16 KB 页编（ELF {@code p_align=0x4000}）；本机 4 KB 内核
 * 也能加载，16 KB 页设备靠的就是这个值。宿主不重排、只原样解包。
 *
 * <p>★ 本文件的字符串字面量一律 ASCII（门禁 SRC-02）。
 */
final class NativeLib {
    private static final String TAG = "MDTPluginWorker";

    private NativeLib() {}

    /**
     * 解出并加载插件的一个 native 库。
     *
     * @param name 不带 {@code lib} 前缀与 {@code .so} 后缀的库名（例如 {@code easytier_android_jni}）
     * @return 成功 true；APK 里没有这一 ABI 的库 / 解包失败 / 加载失败 ⇒ false（不抛）
     */
    static boolean load(Context ctx, File apk, String id, String ver, String name) {
        if (ctx == null || apk == null || name == null || name.trim().isEmpty()) return false;
        String abi = Build.SUPPORTED_ABIS == null || Build.SUPPORTED_ABIS.length == 0
                ? "arm64-v8a" : Build.SUPPORTED_ABIS[0];
        File out = fileOf(ctx, id, ver, abi, name);
        try {
            extract(apk, "lib/" + abi + "/lib" + name + ".so", out);
            System.load(out.getAbsolutePath());
            Log.i(TAG, "loadNative ok " + out);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "loadNative failed " + name + " (" + abi + "): " + t);
            return false;
        }
    }

    /** 解出来的库的落点（路径段已清洗，不会逃出 natives/plugins）。 */
    static File fileOf(Context ctx, String id, String ver, String abi, String name) {
        File base = new File(Paths.privateDir(ctx), "natives/plugins");
        return new File(new File(new File(new File(base, safe(id)), safe(ver)), safe(abi)),
                "lib" + safe(name) + ".so");
    }

    /**
     * 同版本同 ABI 的文件已存在就复用：17 MB 的库不该每次启动都重写一遍。
     * 版本目录名来自登记表，同一目录里的内容不会变（换内容 = 换版本键）。
     */
    private static void extract(File apk, String entryName, File out) throws IOException {
        if (out.isFile() && out.length() > 0) return;
        File dir = out.getParentFile();
        if (dir == null) throw new IOException("no parent " + out);
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("mkdir " + dir);
        }
        if (out.exists()) {
            out.setWritable(true);
            out.delete();
        }
        File tmp = new File(dir, out.getName() + ".part-" + Process.myPid()
                + "-" + System.nanoTime());
        ZipFile z = null;
        try {
            z = new ZipFile(apk);
            ZipEntry e = z.getEntry(entryName);
            if (e == null) throw new IOException("missing " + entryName);
            InputStream in = z.getInputStream(e);
            FileOutputStream os = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                os.flush();
            } finally {
                try { in.close(); } catch (Throwable ignored) { }
                os.close();
            }
        } finally {
            try { if (z != null) z.close(); } catch (Throwable ignored) { }
        }
        if (!tmp.renameTo(out)) {
            // 同目录 rename 正常不会失败；失败时别把已经解好的库丢了
            copy(tmp, out);
            tmp.delete();
        }
        out.setReadOnly();
    }

    private static void copy(File src, File dst) throws IOException {
        InputStream in = new java.io.FileInputStream(src);
        FileOutputStream os = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            os.flush();
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
            os.close();
        }
    }

    /** 只留 {@code [A-Za-z0-9._-]}；空 / {@code .} / {@code ..} ⇒ {@code unknown}。 */
    static String safe(String s) {
        if (s == null) return "unknown";
        StringBuilder sb = new StringBuilder();
        String t = s.trim();
        for (int i = 0; i < t.length() && sb.length() < 48; i++) {
            char c = t.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            sb.append(ok ? c : '_');
        }
        String r = sb.toString();
        return (r.isEmpty() || ".".equals(r) || "..".equals(r)) ? "unknown" : r;
    }
}
