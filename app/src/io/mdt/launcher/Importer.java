package io.mdt.launcher;

import android.content.Context;
import android.net.Uri;
import android.util.Log;
import dalvik.system.DexClassLoader;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * APK 导入（M1）。模块边界：依赖 Util/Config，被 UI 调用。
 *
 * 流程（每一步都是探针实测出的硬约束，见 归档/MDT-Android-Dev README §1.6 / §六.7/8）：
 *   1. ContentResolver 流式拷贝 —— 全程不碰文件路径、不碰 SELinux 标签
 *      （SAF 的 content:// 是唯一不受 Android 14 「动态代码须内部+只读」限制影响的输入通道）；
 *   2. zip 合法性 + version.properties 读取；
 *   3. ★ F18 兼容性探测 —— 按**能力**（入口类 / native 库名 / ABI / 页对齐）判定这个包
 *      能不能进加载管线，不通过就在这里拒绝（见 {@link Compat}）。判据是能力不是版本号：
 *      按版本号切会误伤 v105~v146 整段"真能跑"的版本，而魔改包又会漏。
 *   4. ★ 置只读 —— 可写的 dex 一律 SecurityException（Writable dex file is not allowed）；
 *   5. ★ 预热预检 —— 抛弃式 DexClassLoader 加载哨兵类，必须能解析才算导入成功
 *      （「首次加载陷阱」：冷状态第一次加载产出的 element 是死的，允许失败一次，第二次必须成）。
 *      导入时验过，用户才不会拿到一个装完打不开的版本；
 *   6. 落盘 + 登记 config.json。
 *
 * 失败时副本已清理，异常信息直接给 UI 展示；用户选中的原文件永不改动。
 */
public final class Importer {
    private static final String TAG = "MDTLauncher";
    private static final String SENTINEL = "mindustry.android.AndroidLauncher";

    private Importer() {}

    /**
     * 签名询问的**三态**回答（第 415 轮）。
     *
     * <p>为什么不是 boolean：用户面对一个没见过的签名有三条同样合理的路 ——
     * 取消（不导入）、只这一次放行、记住这个签名。做成 boolean 就只剩两条，
     * 而"记住"这件事恰恰是 {@link SigTrust} 存在的理由。
     */
    public interface Ask {
        int CANCEL = -1;
        int IMPORT = 0;
        int TRUST = 1;

        /**
         * 在**后台线程**里调用；实现负责把进度卡换成询问卡、等用户点完再返回。
         * 实现必须自己保证 Activity 死掉 / 超时 ⇒ 返回 {@link #CANCEL}。
         */
        int ask(Context ctx, String displayName, String fingerprint);
    }

    /** 用户在签名询问卡上选了「取消」—— 不是错误，UI 不该弹失败卡。 */
    public static final class Canceled extends IOException {
        Canceled() { super("import canceled"); }
    }

    public static File importDir(Context ctx) {
        File d = new File(Paths.privateDir(ctx), "import");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /**
     * ★ 第 429 轮：同名导入**不互相覆盖** —— 给被占用的名字找一个空位。
     *
     * <p>`foo.apk` 已存在且内容不同 ⇒ `foo (2).apk`、`foo (3).apk` …
     * 判"内容是否相同"由调用方用 md5 判（同一个文件重复导入仍然走原来的原子替换，
     * 否则每导一次就会多一行同名版本）。
     */
    public static String nextFreeName(Context ctx, File dir, String want) {
        if (!nameTaken(ctx, dir, want)) return want;
        String stem = want;
        String ext = "";
        int dot = want.lastIndexOf('.');
        if (dot > 0) {
            stem = want.substring(0, dot);
            ext = want.substring(dot);
        }
        for (int i = 2; i < 1000; i++) {
            String c = stem + " (" + i + ")" + ext;
            if (!nameTaken(ctx, dir, c)) return c;
        }
        return stem + "-" + System.currentTimeMillis() + ext;
    }

    /**
     * 这个名字还有没有主。**不能只看文件在不在**（第 441 轮真机）：
     * CAS 收走原包后 `import/<名>.apk` 已经不在了，可登记与清单还在 ——
     * 只看文件就会把同一个名字再发一次，撞上自己的 `.part`（改名到自身 ⇒ 先删自己再 rename ⇒ 必失败）。
     */
    private static boolean nameTaken(Context ctx, File dir, String name) {
        if (new File(dir, name).exists()) return true;
        if (Config.get().importEntry(name) != null) return true;
        return PkgManifest.read(PkgManifest.fileOf(ctx, "import:" + name)) != null;
    }

    /** 拷贝 + 校验 + 预热预检 + 登记。失败抛 IOException（.part 副本已清理）。 */
    public static JSONObject importApk(Context ctx, Uri uri, String displayName, Ask ask) throws IOException {
        // ★ 第 177 轮：78 MB 的拷贝 + 校验 + 预热都在这一段里，给它一个前台身份
        Work.begin(ctx, R.string.work_import_apk);
        try {
            return importApk0(ctx, uri, displayName, ask);
        } finally {
            Work.end(ctx);
        }
    }

    private static JSONObject importApk0(Context ctx, Uri uri, String displayName, Ask ask) throws IOException {
        File dir = importDir(ctx);
        String base = sanitizeName(displayName);
        if (base.isEmpty()) base = "import-" + System.currentTimeMillis() + ".apk";
        if (!base.toLowerCase(Locale.US).endsWith(".apk")) base = base + ".apk";
        // 2026-11-12（第 362 轮，plan §12.7 第 3 步）：**版本级资产门禁**。
        // 同名导入 = 原子替换 `app_hub/import/<名字>.apk`，而运行中的实例正从这个文件加载 dex
        // （Android 上 dex 已加载完的映射能撑住，但下一次启动/热重启读到的就是另一个版本）。
        // 判据按版本 key（= "import:" + 文件名）—— 与 `Versions.Entry.key()` 同一口径。
        if (WriteGate.blockedVersion(ctx, "import:" + base)) {
            throw new IOException(Trans.get(ctx, R.string.version_err_game_running));
        }
        File file = new File(dir, base);
        File tmp = new File(dir, base + ".part");
        // 旧副本的"临时让位"名（只在 rename 不能覆盖目标时用；见下面那段）
        File old = new File(dir, base + ".old");

        // ★ 第 177 轮（杀后台 P0）：**绝不再先删旧副本**。
        //   旧实现是 `file.delete()` 再拷 `.part`（Importer.java:58/64）；真机实测在
        //   414 ms 时 force-stop，旧 APK 已删、`.part` 完整但没就位、config 仍指着旧名
        //   ⇒ 这个版本直接变砖（`apk` 找不到，连启动入口都没有）。
        //   现在旧副本留到**新包校验/预热通过并完成 rename** 为止。
        //   Linux 的 rename 对已存在的目标是**原子替换** ⇒ 顺利时这一步就够了。
        if (old.exists()) { old.setWritable(true); old.delete(); }   // 上次中断的残留
        if (tmp.exists()) { tmp.setWritable(true); tmp.delete(); }

        InputStream in = ctx.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException(Trans.get(ctx, R.string.imp_err_open_failed));
        long bytes = 0;
        OutputStream out = new FileOutputStream(tmp);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); bytes += n; }
        } finally {
            out.close();
            in.close();
        }
        if (bytes < 1024) {
            cleanup(tmp);
            throw new IOException(Trans.get(ctx, R.string.imp_err_too_small_fmt, bytes));
        }

        String version;
        try {
            ZipFile zip = new ZipFile(tmp);
            try {
                // ★ 第 427 轮：补丁包也是 APK（v2 起整端容器，自带 classes.dex 与 native），
                //   走「添加游戏」必然一路走到兼容性探测才被拒，报的是"包里没有适配本机的库"——
                //   用户看着像游戏坏了。先认根上的 `patch.json`，直接说清楚该去哪导入。
                if (zip.getEntry("patch.json") != null)
                    throw new IOException(Trans.get(ctx, R.string.imp_err_is_patch));
                if (zip.getEntry("classes.dex") == null)
                    throw new IOException(Trans.get(ctx, R.string.imp_err_no_dex));
                version = readVersion(zip);

                // ★ F18 兼容性探测（复用同一个 ZipFile，成本 ~10 ms 级）——
                //   把"装进去也跑不起来"的版本**挡在导入这一步**，而不是让用户点了启动
                //   才在 :game 进程里失败（那种失败既看不懂、又可能被上一次的成功掩盖）。
                //   判据是**能力**而不是版本号，理由见 Compat 类注释。
                Compat.Probe probe = Compat.probe(zip);
                if (!probe.runnable()) {
                    throw new IOException(Compat.rejectReason(ctx, probe));
                }
                Log.i(TAG, "import compat ok: " + probe.brief());
            } finally {
                zip.close();
            }
        } catch (IOException e) {
            cleanup(tmp);
            throw e;
        } catch (Exception e) {
            cleanup(tmp);
            throw new IOException(Trans.get(ctx, R.string.imp_err_bad_zip));
        }

        // ★ 第 415 轮：**游戏本体签名校验**（用户：「或许默认原版和MDTX，也允许自己导入证书？」）。
        //   ⚠️ 位置在 Compat 通过之后、setReadOnly / 预热**之前**：
        //   到这里包已经确认"能跑"，但它的 dex 还一行都没执行过（预热会真的加载入口类）——
        //   用户没点头之前，不跑别人的代码。
        String fp = null;
        try {
            fp = PluginTrust.apkFingerprint(ctx, tmp);
        } catch (Throwable t) {
            // 读不出签名 ⇒ 当"不受信任"（PluginTrust 的既有纪律），而不是当故障
            Log.w(TAG, "import signature read failed: " + t);
        }
        int mode = SigMode.of(ctx);
        int source = SigTrust.sourceOf(ctx, fp);
        int decision = SigTrust.decide(mode, source);
        String action;
        if (decision == SigTrust.BLOCK) {
            SigTrust.record(ctx, mode, displayName, fp, source, "reject");
            cleanup(tmp);
            throw new IOException(Trans.get(ctx, R.string.imp_sig_reject_fmt, PluginTrust.shortFp(fp)));
        } else if (decision == SigTrust.NEED_ASK) {
            int answer = ask == null ? Ask.CANCEL : ask.ask(ctx, displayName, fp);
            if (answer == Ask.CANCEL) {
                SigTrust.record(ctx, mode, displayName, fp, source, "ask-cancel");
                cleanup(tmp);
                throw new Canceled();
            }
            if (answer == Ask.TRUST && fp != null && SigTrust.add(ctx, fp, stripExt(displayName))) {
                source = SigTrust.SOURCE_CUSTOM;
                action = "ask-trust";
            } else {
                action = "ask-import";
            }
        } else {
            action = source == SigTrust.SOURCE_NONE ? "log" : "import";
        }
        SigTrust.record(ctx, mode, displayName, fp, source, action);

        // ★ dex 载体必须只读
        tmp.setReadOnly();

        // ★ 预热预检（允许第一次失败 —— 首次加载陷阱）
        Class<?> c = tryLoadClass(ctx, tmp);
        if (c == null) c = tryLoadClass(ctx, tmp);
        if (c == null) {
            cleanup(tmp);
            throw new IOException(Trans.get(ctx, R.string.imp_err_no_entry_fmt, SENTINEL));
        }
        Log.i(TAG, "import prewarm ok: " + c.getName() + " from " + tmp.getName());

        // ★ 第 429 轮：**同名不同内容不许互相覆盖**。
        //   版本身份是 `import:<文件名>`，旧实现直接 rename 覆盖 ⇒ 旧版本被静默换成另一份游戏，
        //   而它的槽数据、存档、补丁绑定还全指着旧内容（用户看到的是"导了两个 Mindustry.apk，
        //   怎么只剩一个"）。判据用 md5：同一个文件重复导入仍然走替换（否则每导一次多一行同名版本），
        //   只有内容不同才另起名字。
        String md5Tmp = Util.md5(tmp);
        File clash = new File(dir, base);
        boolean taken = nameTaken(ctx, dir, base);
        boolean same = false;
        if (taken && clash.isFile()) {
            same = Util.md5(clash).equals(md5Tmp);
        } else if (taken) {
            // CAS 开了之后原包已经被删（内容在池里）⇒ 名字被占用的证据只剩清单。
            // 清单里的 apkSha256 可能是**重建包**的字节（PkgRestore 写回时与原件不同），
            // 所以先比导入时记下的 md5（那是原件），再比原件哈希（originSha256 / 老清单的 apkSha256）。
            PkgManifest prev = PkgManifest.read(PkgManifest.fileOf(ctx, "import:" + base));
            String prevMd5 = prev == null || prev.md5 == null ? "" : prev.md5.trim();
            if (!prevMd5.isEmpty() && prevMd5.equalsIgnoreCase(md5Tmp)) {
                same = true;
            } else {
                String sha = prev == null ? "" : PkgManifest.patchSha(prev);
                if (!sha.isEmpty()) {
                    try {
                        same = sha.equalsIgnoreCase(Pkgs.sha256Of(tmp));
                    } catch (IOException e) {
                        same = false;      // 读不出来就按"内容不同"处理：宁可多一行，也不要静默覆盖
                    }
                }
            }
        }
        if (taken && !same) {
            String free = nextFreeName(ctx, dir, base);
            File moved = new File(dir, free + ".part");
            if (moved.exists()) { moved.setWritable(true); moved.delete(); }
            if (!tmp.renameTo(moved)) {
                cleanup(tmp);
                throw new IOException(Trans.get(ctx, R.string.imp_err_rename_fmt, tmp.getName()));
            }
            Log.i(TAG, "import clash: " + base + " -> " + free);
            base = free;
            tmp = moved;
            file = new File(dir, base);
            old = new File(dir, base + ".old");
            if (WriteGate.blockedVersion(ctx, "import:" + base)) {
                cleanup(tmp);
                throw new IOException(Trans.get(ctx, R.string.version_err_game_running));
            }
        }
        // 显示名跟着最终文件名走：否则两行都叫「Mindustry」，用户分不出哪个是哪个
        String label = stripExt(base);

        // ★ 按条目 CAS（附录 E）：开关打开时先把这个包收进对象池并写清单。
        //   放在 rename **之前**、用 `.part` 做源：清单落盘失败 ⇒ 这次导入还没生效，
        //   直接抛出去（`.part` 会被 cleanup），不会留下「config 指着一个没有清单的版本」。
        //   这一步不删原包 —— 删包是迁移动作，等版本列表能完全从清单读出来之后再做。
        PkgManifest casManifest = null;
        if (Config.get().casGameEnabled()) {
            try {
                PkgIngest.Stats st = new PkgIngest.Stats();
                casManifest = PkgIngest.ingest(ctx, tmp, "import:" + base,
                        label, version, md5Tmp, st);
                Log.i(TAG, "import cas: " + st);
                if (casManifest == null || casManifest.arc == null || !casManifest.arc.eligible) {
                    Log.w(TAG, "import cas: arc not eligible — falling back to the APK at launch");
                }
            } catch (Throwable t) {
                cleanup(tmp);
                Log.w(TAG, "import cas failed: " + t);
                throw new IOException(Trans.get(ctx, R.string.imp_err_bad_zip), t);
            }
        }

        // rename 只需要目录写权限，只读文件本身不影响；
        // 顺带覆盖掉同名的旧副本（Linux 语义 = 原子替换）。
        if (!tmp.renameTo(file)) {
            // ★ 个别实现拒绝"覆盖式 rename"：这时才让旧副本临时改名让位。
            //   中途被杀 ⇒ 盘上是 `file.old` + `file.part`、`file` 不在 ——
            //   启动时的 {@link #recover} 会把 `.old` 改回去（旧版本仍然可用）。
            boolean had = file.exists();
            if (had && !file.renameTo(old)) {
                cleanup(tmp);
                throw new IOException(Trans.get(ctx, R.string.imp_err_rename_fmt, file.getName()));
            }
            tmp.setWritable(true);
            if (!tmp.renameTo(file)) {
                // 新包没就位 ⇒ 把旧包原样还回去，绝不让用户变砖
                if (had && old.exists()) {
                    old.setWritable(true);
                    if (!old.renameTo(file)) {
                        Log.w(TAG, "import rollback failed: " + old + " -> " + file);
                    }
                }
                cleanup(tmp);
                throw new IOException(Trans.get(ctx, R.string.imp_err_rename_fmt, tmp.getName()));
            }
            file.setReadOnly();
            if (old.exists()) { old.setWritable(true); old.delete(); }
        }

        // ★ 第 421 轮：清单里记的是源 `.part` 名（入库发生在 rename 之前，见上面的注释）。
        //   改名成功后把 file 改回正式名 —— 否则关掉去重时 PkgRestore 会拼出一个 `.part`
        //   名字的包，而 `.part` 在启动恢复里是被当"没拷完"清掉的。
        if (casManifest != null && !file.getName().equals(casManifest.file)) {
            casManifest.file = file.getName();
            try {
                casManifest.write(PkgManifest.fileOf(ctx, "import:" + base));
            } catch (IOException we) {
                Log.w(TAG, "import cas: cannot fix manifest file name: " + we);
            }
        }

        JSONObject e = new JSONObject();
        try {
            e.put("file", base);
            e.put("label", label);
            e.put("version", version);
            e.put("size", bytes);
            e.put("md5", md5Tmp);
            e.put("added", System.currentTimeMillis());
        } catch (Exception je) {
            Log.w(TAG, "import entry build failed: " + je);
        }
        Config.get().addImport(e);
        // 第 442 轮：去重已经开着时导进来的包也要收掉原包 —— 否则 `import/<名>.apk`
        // 与池里的对象各占一份，存储页会同时列出「导入的游戏包」和「共用文件」。
        // 判据与 `PkgAdmin.enable` 同一条：清单在、池里条目齐、arc 可用。
        if (casManifest != null && casManifest.arc != null && casManifest.arc.eligible
                && PkgRestore.complete(ctx, casManifest) && Config.get().casGameEnabled()) {
            long len = file.length();
            file.setWritable(true);
            if (file.delete()) {
                new File(dir, base + ".origin").delete();
                Log.i(TAG, "import cas: dropped " + base + " (" + Util.formatSize(len) + ")");
            } else {
                Log.w(TAG, "import cas: cannot delete " + file);
            }
        }
        Log.i(TAG, "import ok: " + e);
        return e;
    }

    // ── 删掉整个导入版本：本体进中转站（可放回）────────────────────────────

    /** 中转站里一个"版本"目录里的三件东西 */
    static final String V_APK = "base.apk";
    /** 原件哈希旁证（`import/<file>.origin` 的站内副本，放回来时归位）。 */
    static final String V_ORIGIN = "origin.txt";
    static final String V_ENTRY = "entry.json";
    static final String V_STATE = "state.json";

    /**
     * 删掉**整个导入版本**，但先把本体挪进中转站（2026-10-25 用户：「导入版删掉最后一行时，
     * 本体进中转站，这个删除时要给个提示」）。
     *
     * <p>落点是一个目录：`base.apk` + `entry.json`（config 里那条登记，放回来时重建用）
     * + `state.json`（显示名与槽绑定）。**存档不在里面** —— 存档住在槽里，删版本不动它。
     *
     * <p>⚠️ 几十 MB 的跨分区搬运（内部存储 → 外部 hub）⇒ 调用方**必须**放在后台线程里，
     *   并配 {@link Work} 的前台服务（否则切走就可能被杀在半路）。
     */
    public static Trash.Result trashVersion(Context ctx, Versions.Entry e) {
        if (ctx == null || e == null || !e.imported || e.importFile == null || e.importFile.isEmpty()) {
            return Trash.fail(Trash.Result.T_NO_KIND, "not an imported version", "");
        }
        // 2026-11-12（第 362 轮，plan §12.7 第 3 步）：**版本级资产门禁** —— 把这个实例正在用的
        // APK 挪走 = 它下次启动直接找不到本体（比"写坏"更彻底）。按版本 key 判。
        if (WriteGate.blockedVersion(ctx, e.key())) {
            return Trash.fail(Trash.Result.T_GAME_RUNNING, "game is running", e.importFile);
        }
        File src = new File(importDir(ctx), e.importFile);
        if (!src.isFile()) {
            // 第 438 轮：CAS 开过一次之后原包会被收进对象池（`PkgAdmin.enable` 的设计行为），
            // 盘上只剩清单 ⇒ 以前这里直接 `T_NOT_IN_TRASH`，等于**CAS 用过的版本删不掉**。
            // 现在先按清单从池里把本体拼回来（STORED、只读，与 PkgRestore 同一条路），再照常挪走。
            PkgManifest m = PkgManifest.read(PkgManifest.fileOf(ctx, e.key()));
            File back = PkgRestore.rebuild(ctx, m);
            if (back == null || !back.isFile()) {
                Log.w(TAG, "trash version: no apk and cannot rebuild from pool: " + e.importFile);
                return Trash.fail(Trash.Result.T_NOT_IN_TRASH, "missing: " + src, e.importFile);
            }
            src = back;
        }
        // ★ 标签只用**名字**（`displayLabel`），不要带"类型 + 版本号"的完整显示名：
        //   那串里有 `  ` 分隔、还会随版本号变化，进目录名既难看又容易在解析时踩到分隔符。
        File dir = new File(Trash.versionsDir(ctx), Trash.nameFor(e.displayLabel(), e.importFile));
        if (!dir.isDirectory() && !dir.mkdirs()) {
            return Trash.fail(Trash.Result.T_MKDIR, "mkdir: " + dir, dir.getName());
        }
        File apk = new File(dir, V_APK);
        if (!Trash.move(src, apk)) {
            Data.deleteTree(dir);
            return Trash.fail(Trash.Result.T_MOVE_FAILED, "move failed: " + src, e.importFile);
        }
        // 第 438 轮：原件哈希的旁证跟着版本进站。CAS 拼回来的包字节与原件不同（STORED、去 META-INF），
        // 只靠清单/旁证才知道「它原来是哪份 APK」；放回来时要一起回去，否则补丁又对不上。
        File origin = new File(importDir(ctx), e.importFile + ".origin");
        if (origin.isFile() && !Trash.move(origin, new File(dir, V_ORIGIN))) {
            // 留在 import 目录里会污染以后同名的包（`patchShaOf` 会把它当成那一份的原件哈希）
            Log.w(TAG, "version origin move failed, dropped: " + origin);
            origin.delete();
        }
        // 先写登记与状态，再清 config —— 顺序反了就会在两步之间被杀成"登记没了、东西还在站里"
        String key = e.key();
        writeJson(new File(dir, V_ENTRY), Config.get().importEntry(e.importFile));
        org.json.JSONObject state = new org.json.JSONObject();
        try {
            // ★ 名字按**项**存（2026-10-26：「让游戏命名跟随实例而不是跟随文件」）：
            //   主项用空键，附加项用它绑的槽名 —— 所以放回来时每一项的名字都回它自己那一项。
            org.json.JSONObject names = new org.json.JSONObject();
            String primaryName = Config.get().rowNameOf(key, null);
            if (!primaryName.isEmpty()) names.put("", primaryName);
            for (String s : Config.get().extraSlotsOf(key)) {
                String n = Config.get().rowNameOf(key, s);
                if (!n.isEmpty()) names.put(s, n);
            }
            state.put("names", names);
            // ⚠️ 同时留一份老格式（单个 name）：只认识一个名字的老版本读到它时不会"名字丢了"。
            state.put("name", primaryName);
            state.put("slot", Config.get().slotOf(key));
            org.json.JSONArray ex = new org.json.JSONArray();
            for (String s : Config.get().extraSlotsOf(key)) ex.put(s);
            state.put("extras", ex);
        } catch (Throwable t) {
            Log.w(TAG, "version state failed: " + t);
        }
        writeJson(new File(dir, V_STATE), state);
        Config.get().removeImport(e.importFile);
        // 第 438 轮：清单跟着版本一起删。只挪本体、清 config 会留下 `import_<名>.apk.json`
        // 幽灵记录（2026-11-28 真机连删两个测试版本各留一条），之后 `patchShaOf` /
        // `Pkg.open` 还会拿着一个不存在的版本名去猜。
        PkgManifest.drop(ctx, key);
        // ★ 2026-10-25 用户：「游戏本体保留个数按照整个槽算」⇒ `keepFor(VERSION)` 走整槽那一套（默认 3），
        //   而且**必须在这里真的执行**：别的种类都是在各自的删除动作里顺手 prune，这里以前漏了 ⇒
        //   站里的旧版本会无限堆积（每个几十 MB，比什么都伤）。
        int pruned = Trash.pruneIn(Trash.versionsDir(ctx));
        if (pruned > 0) Log.i(TAG, "versions-trash pruned: " + pruned);
        Log.i(TAG, "import version trashed: " + e.importFile + " -> " + dir);
        Trash.Result r = new Trash.Result();
        r.ok = true;
        r.dest = dir;
        r.bytes = apk.length();
        r.count = 1;
        return r;
    }

    /**
     * 把中转站里的一个"版本"放回去：APK 回 `app_hub/import`，登记重加，名字与槽绑定一起恢复。
     *
     * <p>槽已经不存在的那条绑定**跳过**（别让版本落进一个不存在的槽）；那几条由用户自己重绑。
     */
    public static Trash.Result restoreVersion(Context ctx, Trash.Item it) {
        if (ctx == null || it == null || it.path == null || it.kind != Trash.Kind.VERSION) {
            return Trash.fail(Trash.Result.T_NO_KIND, "not a version item", "");
        }
        File dir = it.path;
        File apk = new File(dir, V_APK);
        if (!apk.isFile()) return Trash.fail(Trash.Result.T_NOT_IN_TRASH, "no apk: " + apk, dir.getName());
        org.json.JSONObject entry = readJson(new File(dir, V_ENTRY));
        final String file = entry == null ? "" : entry.optString("file", "");
        if (file.isEmpty()) return Trash.fail(Trash.Result.T_BAD_NAME, "entry without file", dir.getName());
        // ★ 第 366 轮：**版本级写门禁** —— 这一版正有实例在跑，就不许把它的 APK 放回来。
        //   放回 = 写版本资产；与 trashVersion（删版本，第 362 轮）同一把门禁，方向对称。
        if (WriteGate.blockedVersion(ctx, "import:" + file)) {
            return Trash.fail(Trash.Result.T_GAME_RUNNING,
                    "version in use: import:" + file, file);
        }
        File dest = new File(importDir(ctx), file);
        if (dest.exists()) return Trash.fail(Trash.Result.T_NAME_TAKEN, "exists: " + dest, file);
        if (!Trash.move(apk, dest)) return Trash.fail(Trash.Result.T_MOVE_FAILED, "move back failed", file);
        // 第 438 轮：旁证一起放回来（删版本时它跟着进了站），否则这个版本的补丁会重新"不适用"。
        File originBack = new File(dir, V_ORIGIN);
        if (originBack.isFile() && !Trash.move(originBack, new File(importDir(ctx), file + ".origin"))) {
            Log.w(TAG, "version origin restore failed, dropped: " + originBack);
            originBack.delete();
        }
        Config.get().addImport(entry);
        String key = "import:" + file;
        org.json.JSONObject state = readJson(new File(dir, V_STATE));
        if (state != null) {
            // ★ 名字按项还原（2026-10-26）：`names` = { "" 主项, "<槽>" 附加项 }；
            //   站里还可能有**老格式**（只有单个 `name`）⇒ 那份算主项的名字，别假装没有。
            org.json.JSONObject names = state.optJSONObject("names");
            if (names != null) {
                String pn = names.optString("", "");
                if (!pn.isEmpty()) Config.get().setRowNameOf(key, null, pn);
                java.util.Iterator<String> nit = names.keys();
                while (nit.hasNext()) {
                    String s = nit.next();
                    if (s.isEmpty()) continue;
                    String n = names.optString(s, "");
                    // 槽已经没了 ⇒ 那一项也回不来，名字别落进一个不存在的项
                    if (!n.isEmpty() && slotExists(ctx, s)) Config.get().setRowNameOf(key, s, n);
                }
            } else {
                String name = state.optString("name", "");
                if (!name.isEmpty()) Config.get().setRowNameOf(key, null, name);
            }
            String slot = state.optString("slot", "");
            if (slotExists(ctx, slot)) Config.get().setSlotOf(key, slot);
            org.json.JSONArray ex = state.optJSONArray("extras");
            if (ex != null) {
                for (int i = 0; i < ex.length(); i++) {
                    String s = ex.optString(i, "");
                    if (slotExists(ctx, s)) Config.get().addExtraSlot(key, s);
                }
            }
        }
        Data.deleteTree(dir);
        Log.i(TAG, "import version restored: " + file + " <- " + dir);
        Trash.Result r = new Trash.Result();
        r.ok = true;
        r.dest = dest;
        r.bytes = dest.length();
        r.count = 1;
        return r;
    }

    private static boolean slotExists(Context ctx, String slot) {
        if (slot == null || slot.isEmpty()) return false;
        return Data.dirOf(ctx, slot).isDirectory();
    }

    private static void writeJson(File f, org.json.JSONObject o) {
        try {
            java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
            fo.write((o == null ? "{}" : o.toString()).getBytes("UTF-8"));
            fo.close();
        } catch (Throwable t) {
            Log.w(TAG, "write " + f + ": " + t);
        }
    }

    private static org.json.JSONObject readJson(File f) {
        try {
            return new org.json.JSONObject(Util.readText(f));
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 启动时的**导入目录自愈**（第 177 轮，杀后台 P0）。
     *
     * <p>处理的三种残留（都是真机造出来过的）：
     * <ul>
     *   <li>`<base>.part`：拷贝/校验中途被杀。**删掉** —— 配置里还没有它，
     *       而且同名的旧副本此刻要么还在 `<base>`、要么在 `<base>.old`；</li>
     *   <li>`<base>.old` 且 `<base>` 不存在：rename 让位窗口里被杀 ⇒ **改回去**，
     *       旧版本继续可用（这是"版本变砖"那条的兜底）；</li>
     *   <li>`<base>.old` 且 `<base>` 存在：新包已就位 ⇒ 删掉让位副本。</li>
     * </ul>
     *
     * @return 一行人读的处理摘要（没做事返回空串；只进日志/报告，不上界面）
     */
    public static String recover(Context ctx) {
        File dir = new File(Paths.privateDir(ctx), "import");
        File[] fs = dir.isDirectory() ? dir.listFiles() : null;
        if (fs == null || fs.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (File f : fs) {
            String n = f.getName();
            if (!f.isFile()) continue;
            if (n.endsWith(".old")) {
                String base = n.substring(0, n.length() - 4);
                File target = new File(dir, base);
                if (!target.exists()) {
                    long len = f.length();          // rename 之后 f 就没了，先取
                    f.setWritable(true);
                    if (f.renameTo(target)) {
                        sb.append("restored ").append(base).append(" (").append(len)
                          .append(" B)\n");
                        continue;
                    }
                    Log.w(TAG, "import recover: restore failed " + f);
                }
                if (deleteQuiet(f)) sb.append("dropped stale .old ").append(n).append('\n');
            } else if (n.endsWith(".part")) {
                long len = f.length();
                if (deleteQuiet(f)) sb.append("dropped .part ").append(n)
                        .append(" (").append(len).append(" B)\n");
            }
        }
        if (sb.length() > 0) Log.i(TAG, "import recover:\n" + sb);
        return sb.toString();
    }

    private static boolean deleteQuiet(File f) {
        if (f == null || !f.exists()) return false;
        f.setWritable(true);
        if (f.delete()) return true;
        Log.w(TAG, "delete failed: " + f);
        return false;
    }

    private static void cleanup(File tmp) {
        tmp.setWritable(true);
        tmp.delete();
    }

    private static Class<?> tryLoadClass(Context ctx, File apk) {
        try {
            DexClassLoader cl = new DexClassLoader(apk.getAbsolutePath(),
                    ctx.getCodeCacheDir().getAbsolutePath(), null,
                    Importer.class.getClassLoader().getParent());
            return cl.loadClass(SENTINEL);
        } catch (Throwable t) {
            Log.i(TAG, "prewarm attempt failed (expected on cold): " + t);
            return null;
        }
    }

    /**
     * 从 APK 的 assets/version.properties 拼版本串（官方格式
     * number/type/build/revision，如 "8-official-159.7"）。读不到返回 "?"，
     * 不让展示层失败。
     */
    private static String readVersion(ZipFile zip) {
        try {
            ZipEntry e = zip.getEntry("assets/version.properties");
            if (e == null) return "?";
            Properties p = new Properties();
            InputStream in = zip.getInputStream(e);
            try { p.load(in); } finally { in.close(); }
            String num = p.getProperty("number", "").trim();
            String type = p.getProperty("type", "").trim();
            String build = p.getProperty("build", "").trim();
            String rev = p.getProperty("revision", "").trim();
            if (build.isEmpty()) return "?";
            StringBuilder core = new StringBuilder(build);
            if (!rev.isEmpty() && !"0".equals(rev)) core.append('.').append(rev);
            StringBuilder v = new StringBuilder();
            if (!num.isEmpty()) v.append(num);
            if (!type.isEmpty()) v.append(v.length() > 0 ? "-" : "").append(type);
            v.append(v.length() > 0 ? "-" : "").append(core);
            return v.toString();
        } catch (Exception ex) {
            return "?";
        }
    }

    /** 文件名安全化：只留 ASCII 字母数字和 .-_（其余替换为 _），防路径注入。 */
    private static String sanitizeName(String name) {
        if (name == null) return "";
        String n = name.replace("\\", "/");
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        StringBuilder sb = new StringBuilder();
        for (char ch : n.toCharArray()) {
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '.' || ch == '-' || ch == '_';
            sb.append(ok ? ch : '_');
        }
        return sb.toString();
    }

    private static String stripExt(String name) {
        if (name == null) return "?";
        int dot = name.lastIndexOf('.');
        return (dot > 0) ? name.substring(0, dot) : name;
    }
}
