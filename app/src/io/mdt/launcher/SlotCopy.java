package io.mdt.launcher;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 跨槽复制：把某个槽某一类内容（模组 / 存档 / 地图 / 蓝图）的若干条目复制到另一个槽。
 *
 * <p>★ **唯一实现**：四个内容页的界面、插件接口 v54 都走这里 —— 各写一份判据迟早漂，
 * 这里只留一套（自检直接拿它当尺子）。
 *
 * <p>三条口径（都是有意的）：
 * <ol>
 *   <li>目标槽已有同名条目怎么处理，由 **mode** 决定（与整槽写入同一套三档，见 {@link SlotWrite}）：
 *       {@link SlotWrite#UPDATE} 源盖目标（旧件先挪中转站）、{@link SlotWrite#KEEP_OLD} 只补缺的、
 *       {@link SlotWrite#REPLACE} 目标这一类先整批挪中转站再写；界面上选一次，别在这里替他猜；</li>
 *   <li>先写 `<名字>.part` 再改名 ⇒ 中途被杀时目标槽里不会出现"半个但看着可用"的条目；</li>
 *   <li>只判**写入目标**那道写门禁（源槽只是读 —— 读放行）。目标槽的实例在跑 ⇒ 整批拒。</li>
 * </ol>
 *
 * <p>⚠️ 模组可以是**目录**形态（`mods/<名字>/mod.hjson`），且游戏的模组配置就住在
 * `mods/<模组名>/config.json` ⇒ 目录也要整棵搬（那是没法重造的用户数据）。
 */
final class SlotCopy {

    static final int MODS = 0, SAVES = 1, MAPS = 2, BLUEPRINTS = 3;

    /** 复制单位（界面上的名字）—— 只给报告 / 自检用，别当资源 id 拼 */
    static final String[] KIND_NAMES = {"mods", "saves", "maps", "blueprints"};

    /** 这一类内容住在槽里的哪个目录 */
    static String dirName(int kind) {
        switch (kind) {
            case MODS: return "mods";
            case SAVES: return "saves";
            case MAPS: return "maps";
            default: return "schematics";
        }
    }

    /** 这一类的后缀（模组没有统一后缀 ⇒ 空串，改按"直接子项"认） */
    static String suffix(int kind) {
        switch (kind) {
            case SAVES: case MAPS: return ".msav";
            case BLUEPRINTS: return ".msch";
            default: return "";
        }
    }

    static String kindName(int kind) {
        return kind >= MODS && kind <= BLUEPRINTS ? KIND_NAMES[kind] : "?";
    }

    /** 接口里的字符串 → 常量；不认识返回 -1 */
    static int kindOf(String name) {
        if (name == null) return -1;
        for (int i = 0; i < KIND_NAMES.length; i++) {
            if (KIND_NAMES[i].equals(name.trim())) return i;
        }
        return -1;
    }

    /** 某一类的目录。**不建目录**（扫描不该留下空壳） */
    static File dirOf(android.content.Context ctx, String slot, int kind) {
        return new File(Data.dirOf(ctx, slot), dirName(kind));
    }

    /** 这一类的中转站（被替换 / 被清走的目标条目进这里） */
    static File trashDirOf(android.content.Context ctx, int kind) {
        switch (kind) {
            case SAVES: return Trash.savesDir(ctx);
            case MAPS: return Trash.mapsDir(ctx);
            case BLUEPRINTS: return Trash.schemsDir(ctx);
            default: return Trash.modsDir(ctx);
        }
    }

    /** 一份可复制的条目：名字就是复制后的名字 */
    static final class Item {
        final String name;
        final File file;
        final long bytes;

        Item(File f) {
            this.file = f;
            this.name = f.getName();
            this.bytes = f.isDirectory() ? Data.sizeTree(f) : f.length();
        }

        Item(String name, File f) {
            this.file = f;
            this.name = name;
            this.bytes = f.isDirectory() ? Data.sizeTree(f) : f.length();
        }
    }

    /**
     * 这一槽这一类的**全部**可复制条目（顶层、跳过 `.part` / `.tmp` / 点开头）。
     *
     * <p>单文件类只认**这个目录的直接子项** —— 与批量删除同一条判据
     * （{@link BatchIo#deletable}）：子目录里的东西复制过来会撞名，而删除也删不动它们。
     */
    static List<Item> items(android.content.Context ctx, String slot, int kind) {
        List<Item> out = new ArrayList<>();
        for (File f : listKind(dirOf(ctx, slot, kind), kind)) out.add(new Item(f));
        return out;
    }

    /** 目录清单（已过滤 + 按名字排）；模组允许目录，其余只认文件 */
    static List<File> listKind(File dir, int kind) {
        List<File> out = new ArrayList<>();
        if (dir == null) return out;
        File[] kids = dir.listFiles();
        if (kids == null) return out;
        String ext = suffix(kind);
        for (File f : kids) {
            if (Data.contentSkipped(f)) continue;
            if (kind == MODS) {
                if (!f.isDirectory() && !f.isFile()) continue;
            } else {
                if (!f.isFile()) continue;
                if (!ext.isEmpty() && !f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(ext)) {
                    continue;
                }
            }
            out.add(f);
        }
        Collections.sort(out, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        return out;
    }

    /** 一次复制的计划（界面拿去摊开"多少份 / 多少字节 / 多少会被替换或清走"） */
    static final class Plan {
        final int kind;
        final String from, to;
        /** {@link SlotWrite#UPDATE} / {@link SlotWrite#KEEP_OLD} / {@link SlotWrite#REPLACE} */
        final int mode;
        final List<Item> copy = new ArrayList<>();
        final List<String> skip = new ArrayList<>();
        final List<String> reject = new ArrayList<>();
        /** REPLACE：目标这一类里要被先挪去中转站的条目 */
        final List<File> evict = new ArrayList<>();
        /** UPDATE：copy 里有几份会替换目标已有的同名条目 */
        int replaced;
        long bytes;
        /** null = 可以干；否则是原因码（见 {@link #blockedText}） */
        String blocked;

        Plan(int kind, String from, String to, int mode) {
            this.kind = kind;
            this.from = from;
            this.to = to;
            this.mode = SlotWrite.sane(mode);
        }

        int count() { return copy.size(); }
    }

    /**
     * 算一份计划：**只读**，不动任何文件（界面在确认页之前调它）。
     *
     * @param picked 勾选的条目；null = 这一类全部
     * @param mode   {@link SlotWrite} 三档（界面上"更新 / 补齐 / 覆盖"）
     */
    static Plan plan(android.content.Context ctx, String from, String to, int kind,
                     List<Item> picked, int mode) {
        Plan p = new Plan(kind, from, to, mode);
        if (kind < MODS || kind > BLUEPRINTS || from == null || from.trim().isEmpty()
                || to == null || to.trim().isEmpty()) {
            p.blocked = "invalid";
            return p;
        }
        if (from.equals(to)) {
            p.blocked = "same";
            return p;
        }
        File srcDir = dirOf(ctx, from, kind);
        if (!srcDir.isDirectory()) {
            p.blocked = "no-src";
            return p;
        }
        File dstDir = dirOf(ctx, to, kind);
        if (WriteGate.blockedForDir(ctx, dstDir)) {
            p.blocked = "running";
            return p;
        }
        List<Item> want = picked == null ? items(ctx, from, kind) : picked;
        for (Item it : want) {
            if (it == null || it.file == null || it.name == null || it.name.isEmpty()) {
                continue;
            }
            if (!direct(it.file, srcDir)) {
                p.reject.add(it.name);
                continue;
            }
            boolean exists = new File(dstDir, it.name).exists();
            if (exists && p.mode == SlotWrite.KEEP_OLD) {
                p.skip.add(it.name);
                continue;
            }
            if (exists && p.mode == SlotWrite.UPDATE) p.replaced++;
            p.copy.add(it);
            p.bytes += it.bytes;
        }
        if (p.mode == SlotWrite.REPLACE) {
            // 覆盖 = 目标槽这一类**整批**换掉（不只是勾选里撞名的那几份）
            p.evict.addAll(listKind(dstDir, kind));
        }
        if (p.copy.isEmpty()) p.blocked = "nothing";
        return p;
    }

    /** 条目是不是**这个目录的直接子项**（跨槽复制只认这个，与删除同一条） */
    private static boolean direct(File f, File dir) {
        if (!f.isFile() && !f.isDirectory()) return false;
        File par = f.getParentFile();
        if (par == null) return false;
        try {
            return par.getCanonicalFile().equals(dir.getCanonicalFile());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 执行计划（会写盘）。结果类型与导入/复制共用 {@link Mods.PackResult}
     * （`copied` / `skipped` / `replaced` / `removed` / `failedList` / `copiedBytes` 各带计数）。
     */
    static Mods.PackResult apply(android.content.Context ctx, Plan p) {
        if (p.blocked != null) {
            Mods.PackResult r = new Mods.PackResult();
            return blockedResult(r, p.blocked);
        }
        File dstDir = dirOf(ctx, p.to, p.kind);
        File trash = trashDirOf(ctx, p.kind);
        // REPLACE：目标这一类先整批挪去中转站（挪不删；挪不动的留着，下面复写会按同名报失败）
        int removed = 0;
        if (p.mode == SlotWrite.REPLACE) {
            for (File f : p.evict) {
                if (f == null || !f.exists()) continue;
                if (stow(ctx, f, trash) != null) removed++;
            }
        }
        List<File> srcs = new ArrayList<>();
        for (Item it : p.copy) srcs.add(it.file);
        Mods.PackResult r = copyFiles(ctx, srcs, dstDir, p.mode != SlotWrite.KEEP_OLD, trash);
        r.removed = removed;
        // 计划里已经跳过的那几份也要进结果（结果页 / 接口的 skipped 都读它）
        r.skipped.addAll(p.skip);
        return r;
    }

    /**
     * 把槽里的一份条目**挪进中转站**（挪不删）。
     *
     * <p>与 {@link Mods#deleteToTrash} / `MapFiles` / `BlueprintFiles` 同一条纪律：
     * 中转站名带来源槽（{@link Trash#nameFor}，恢复时默认放回原槽），
     * 跨卷 rename 由 {@link Trash#move} 兜底成"复制 + 校验 + 删源"。
     *
     * @return 中转站里那份；失败返回 null（调用方**不许**当成功继续覆盖）
     */
    static File stow(android.content.Context ctx, File f, File trashDir) {
        if (f == null || trashDir == null) return null;
        if (!f.isFile() && !f.isDirectory()) return null;
        if (!trashDir.isDirectory() && !trashDir.mkdirs() && !trashDir.isDirectory()) return null;
        File to = new File(trashDir, Trash.nameFor(Trash.slotLabel(f.getParentFile()), f.getName()));
        if (to.exists()) Data.deleteTree(to);          // 理论上带时间戳不会撞，撞了就换新的那份
        if (!Trash.move(f, to)) return null;
        Trash.pruneIn(trashDir);
        return to;
    }

    /** 原因码 → 用户能读的一句（界面 / 接口文案共用一份，别在两边各写一套） */
    static String blockedText(android.content.Context ctx, String code) {
        if (code == null) return "";
        if ("same".equals(code)) return Trans.get(ctx, R.string.settings_copy_same_slot);
        if ("running".equals(code)) return Trans.get(ctx, R.string.copy_blocked_running);
        if ("no-src".equals(code)) return Trans.get(ctx, R.string.copy_blocked_no_src);
        if ("nothing".equals(code)) return Trans.get(ctx, R.string.copy_blocked_nothing);
        return Trans.get(ctx, R.string.copy_blocked_invalid);
    }

    private static Mods.PackResult blockedResult(Mods.PackResult r, String code) {
        if ("same".equals(code)) return r.fail(Mods.PackResult.P_COPY_SAME, "same-slot", null);
        if ("running".equals(code)) return r.fail(Mods.PackResult.P_GAME_RUNNING, "game-running", null);
        if ("no-src".equals(code)) return r.fail(Mods.PackResult.P_COPY_NO_SRC, "no source dir", null);
        if ("nothing".equals(code)) return r.fail(Mods.PackResult.P_COPY_NOTHING, "nothing to copy", null);
        return r.fail(Mods.PackResult.P_COPY_UNREADABLE, "invalid", null);
    }

    /**
     * **一份复制循环**（文件 / 目录都走它）。
     *
     * @param overwrite false = 同名跳过（"补齐"档）；true = 旧件先挪中转站再替换（"更新"档）
     * @param trashDir  被替换的旧件进哪个中转站；null ⇒ 不允许替换（宁可不做也不硬删）
     */
    static Mods.PackResult copyFiles(android.content.Context ctx, List<File> srcs, File dstDir,
                                     boolean overwrite, File trashDir) {
        Mods.PackResult r = new Mods.PackResult();
        if (dstDir == null) return r.fail(Mods.PackResult.P_COPY_NO_DST, "no target dir", null);
        // 复核门禁：plan 与 apply 之间可能过了一小会儿（游戏也许刚起来）
        if (WriteGate.blockedForDir(ctx, dstDir)) {
            return r.fail(Mods.PackResult.P_GAME_RUNNING, "game-running", null);
        }
        if (!dstDir.isDirectory() && !dstDir.mkdirs() && !dstDir.isDirectory()) {
            return r.fail(Mods.PackResult.P_MKDIR, dstDir.getAbsolutePath(), dstDir.getAbsolutePath());
        }
        boolean replace = overwrite && trashDir != null;   // 旧件有地方去，才谈得上"替换"
        if (srcs == null) srcs = new ArrayList<>();
        for (File f : srcs) {
            if (f == null || !f.exists()) continue;
            File dst = new File(dstDir, f.getName());
            if (dst.exists() && !replace) {
                r.skipped.add(f.getName());
                continue;
            }
            File part = new File(dstDir, f.getName() + ".part");
            try {
                Data.deleteTree(part);              // 上一轮中断留下的
                if (dst.exists()) {
                    // ★ 先挪去中转站、成功之后才写新的 —— "绝不静默丢数据"（与 Mods.place 同一条）
                    if (stow(ctx, dst, trashDir) == null) {
                        throw new java.io.IOException(Trans.get(ctx, R.string.mods_err_stash_failed_fmt,
                                dst.getName()));
                    }
                    r.replaced++;
                }
                if (f.isDirectory()) {
                    if (!part.mkdirs()) {
                        throw new java.io.IOException(Trans.get(ctx, R.string.mods_err_tmp_mkdir));
                    }
                    copyTree(ctx, f, part);
                } else {
                    Util.copyFile(f, part);
                    if (part.length() != f.length()) {
                        throw new java.io.IOException(Trans.get(ctx, R.string.mods_err_copy_bytes_fmt,
                                f.getName() + ": " + part.length() + " ≠ " + f.length()));
                    }
                }
                if (!part.renameTo(dst)) {
                    throw new java.io.IOException("rename failed: " + part.getName());
                }
                r.copied.add(f.getName());
                // ⚠️ 别对**文件**用 `Data.sizeTree`（它对文件返回 0）—— 目录才递归求和
                r.copiedBytes += f.isDirectory() ? Data.sizeTree(dst) : dst.length();
            } catch (Throwable t) {
                Data.deleteTree(part);
                r.failedList.add(f.getName() + ": " + t.getMessage());
            }
        }
        r.ok = r.failedList.isEmpty();
        if (!r.ok && r.copied.isEmpty() && r.skipped.isEmpty()) {
            r.fail(Mods.PackResult.P_COPY_NOTHING, "nothing copied", null);
        }
        return r;
    }

    /** 递归复制一棵树（`.part` 命名归外层管） */
    static void copyTree(android.content.Context ctx, File src, File dst) throws java.io.IOException {
        File[] kids = src.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            File to = new File(dst, f.getName());
            if (f.isDirectory()) {
                if (!to.isDirectory() && !to.mkdirs()) {
                    throw new java.io.IOException(Trans.get(ctx, R.string.pack_err_mkdir_fmt,
                            to.getAbsolutePath()));
                }
                copyTree(ctx, f, to);
            } else {
                Util.copyFile(f, to);
                if (to.length() != f.length()) {
                    throw new java.io.IOException(Trans.get(ctx, R.string.mods_err_copy_bytes_fmt,
                            f.getName()));
                }
            }
        }
    }
}
