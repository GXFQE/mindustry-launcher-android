package io.mdt.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;

import java.io.File;
import java.io.FileFilter;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 槽的**导入 / 导出**（走 SAF）—— 从 {@link SlotsActivity} 搬出来的第二块
 * （第一块是对话框类的 {@link SlotOps}）。
 *
 * 🔴 为什么搬（2026-10-03 用户：「也搬过去」）：这些操作原来只实现在存档页，
 *   槽二级页面靠"带 extra 派发 + `REORDER_FRONT`"复用 ⇒ 用户在槽页面点「导出存档」
 *   会**先跳到存档页**，选完文件还停在那一页。搬到这里之后，槽页面**自己发起、自己收结果**，
 *   全程不跳页（实现仍然只有一份）。
 *
 * ★ 用法（调用方页面）：
 * ```java
 * SlotIo.importSave(this, slot);                       // 发起
 * // 自己的 onActivityResult 里：
 * if (SlotIo.onActivityResult(this, req, res, data, host)) return;
 * ```
 * ⚠️ SAF 的回调**必然回到发起它的那个 Activity**，所以必须由调用方转发 —— 这也是
 *    `onActivityResult` 做成静态方法而不是自带 Activity 的原因。
 *
 * ★ 跨 `onActivityResult` 的"待办目标"（选完文件才知道要落到哪）存在**静态字段**里：
 *   与原来 SlotsActivity 的实例字段是同一套语义（都只在内存里、进程被杀就丢），
 *   ⚠️ 但**每次发起前必须重设**、**回调进来先清空**（`REQ_*` 三条分支都这么做）——
 *   否则用户取消后残留的目标会被下一次选择"接上"，文件落进上一个槽。
 */
final class SlotIo {

    static final int REQ_MSAV = 51;
    /** 导出：单文件与整槽共用一个请求码，靠 {@link #sExportKind} 分派 */
    static final int REQ_EXPORT = 52;
    static final int REQ_ZIP = 53;

    private static final int EXPORT_NONE = 0;
    private static final int EXPORT_FILE = 1;
    private static final int EXPORT_SLOT = 2;
    /** ★ 第 141 轮：**分享用**整槽包（与 {@link #EXPORT_SLOT} 同一个包 + 剥身份信息） */
    private static final int EXPORT_SHARE = 3;
    /** ★ 第 425 轮：**归档快照**导出（槽本体已被清空，导的是池里那份快照） */
    private static final int EXPORT_ARCHIVE = 4;

    // ── 第 177 轮（杀后台 P0）：SAF 待办的磁盘日志名 ───────────────────────
    // 静态字段只活到进程死为止；这三份是同一件事的"磁盘那半"。
    private static final String PEND_MSAV = "slots.msav";
    private static final String PEND_ZIP = "slots.zip";
    private static final String PEND_EXPORT = "slots.export";

    /** 调用方页面：导入/导出完成后刷新自己 */
        /** `saves/` 下只认文件（目录会被游戏用来放别的，不列） */
    private static final FileFilter ONLY_FILES = new FileFilter() {
        @Override public boolean accept(File f) {
            return f.isFile() && !f.getName().startsWith(".");
        }
    };

    // ★ 存档列表的排序（名字升序、忽略大小写）原来在这是一份 `NAME_ORDER` 比较器；
    //   2026-10-07（第 122 轮）搬进了 `ListQuery`（见 listSaves）—— 存档页那一档"按名称"
    //   用的是同一个判据，两份比较器迟早会分叉。

    // 待办目标（跨 onActivityResult 存活；每次发起前重设、回调进来先清）
    private static String sMsavTarget;
    private static String sZipSlot;
    private static File sZipTmp;
    private static SlotZip.Info sZipInfo;
    private static int sExportKind = EXPORT_NONE;
    private static File sExportSrc;
    private static String sExportSlot;
    private static List<File> sExportRoots;
    /**
     * ★ 第 141 轮：分享包的**预计算结果**（`settings.bin` 剥完之后的字节 + 删了几个键）。
     * 与上面那几个同一条纪律：**发起前重设、回调进来先清** ——
     * 否则用户取消之后残留的计划会被下一次选择"接上"，导出一个上个槽脱敏过的包。
     */
    private static SharePack.Plan sSharePlan;

    private SlotIo() {}

    /**
     * 转发 `onActivityResult`。返回 true = 这个请求码是我们的、已经处理（调用方直接 return）。
     */
    static boolean onActivityResult(Activity a, int req, int res, Intent data, SlotOps.Host h) {
        // ★ 第 127 轮：批量导出的落点（勾了多份时走 BatchIo；一份仍走下面 REQ_EXPORT 那条老路）。
        //   存档页与槽页**都**从这里转发 ⇒ 这一条必须放在最前面。
        if (BatchIo.handleExportResult(a, req, res, data)) return true;
        if (req == REQ_MSAV) {
            // ★ 与 REQ_ZIP / REQ_EXPORT 同一条纪律：无论成败**先清目标槽**。
            //   否则用户取消后残留的槽会被下一次选择"接上"，文件落进上一个槽里。
            final JSONObject pend = Pending.take(a, PEND_MSAV);
            String slot = sMsavTarget;
            sMsavTarget = null;
            if (slot == null && pend != null) slot = pend.optString("slot", null);
            if (res != Activity.RESULT_OK || data == null) {
                return true;
            }
            if (slot == null || slot.trim().isEmpty()) {
                // 进程被杀过、磁盘待办也没了 ⇒ **不能猜**槽，别把文件落进错误的槽
                Toast.makeText(a, R.string.pending_lost, Toast.LENGTH_LONG).show();
                return true;
            }
            // ★ 第 127 轮：**可多选**。选 1 份 = 老样子（含改名框与逐个同名确认）；
            //   选 ≥2 份或选了一个 zip = 批量（按原文件名落位，同名**只问一次**），
            //   见 {@link BatchIo#runImport}。
            List<BatchIo.Doc> docs = BatchIo.docsOf(a, data);
            if (docs.isEmpty()) return true;
            importDocs(a, slot, docs, h);
            return true;
        }
        if (req == REQ_ZIP) {
            final JSONObject pend = Pending.take(a, PEND_ZIP);
            String slot = sZipSlot;
            sZipSlot = null;
            if (slot == null && pend != null) slot = pend.optString("slot", null);
            if (res != Activity.RESULT_OK || data == null || data.getData() == null) {
                return true;
            }
            if (slot == null || slot.trim().isEmpty()) {
                Toast.makeText(a, R.string.pending_lost, Toast.LENGTH_LONG).show();
                return true;
            }
            readZipThenConfirm(a, data.getData(), queryDisplayName(a, data.getData()), slot, h);
            return true;
        }
        if (req == REQ_EXPORT) {
            // ★ 无论成败都先清状态：用户取消之后残留的导出目标会被下一次选择"接上"，
            //   变成导出了上一个槽的东西。
            final JSONObject pend = Pending.take(a, PEND_EXPORT);
            int kind = sExportKind;
            File src = sExportSrc;
            String slot = sExportSlot;
            List<File> roots = sExportRoots;
            SharePack.Plan plan = sSharePlan;
            sExportKind = EXPORT_NONE;
            sExportSrc = null;
            sExportSlot = null;
            sExportRoots = null;
            sSharePlan = null;
            // ★ 第 177 轮：内存里没有 ⇒ 从磁盘待办补（进程被系统回收过的那条路）。
            if (pend != null) {
                if (kind == EXPORT_NONE) kind = pend.optInt("kind", EXPORT_NONE);
                if (slot == null) slot = pend.optString("slot", null);
                if (src == null) {
                    String p = pend.optString("src", null);
                    if (p != null && !p.isEmpty()) src = new File(p);
                }
            }
            if (res != Activity.RESULT_OK || data == null || data.getData() == null) return true;
            if (kind == EXPORT_NONE) {
                Toast.makeText(a, R.string.pending_lost, Toast.LENGTH_LONG).show();
                return true;
            }
            Uri uri = data.getData();
            if (kind == EXPORT_FILE) {
                if (src == null) {
                    Toast.makeText(a, R.string.pending_lost, Toast.LENGTH_LONG).show();
                } else {
                    doExportFile(a, uri, src);
                }
            } else if (kind == EXPORT_SLOT) {
                if (slot == null) {
                    Toast.makeText(a, R.string.pending_lost, Toast.LENGTH_LONG).show();
                } else {
                    doExportSlot(a, uri, slot,
                            roots == null ? Data.contentRoots(a, slot) : roots);
                }
            } else if (kind == EXPORT_SHARE) {
                if (slot == null) {
                    Toast.makeText(a, R.string.pending_lost, Toast.LENGTH_LONG).show();
                } else {
                    doExportShare(a, uri, slot,
                            roots == null ? Data.contentRoots(a, slot) : roots, plan);
                }
            } else if (kind == EXPORT_ARCHIVE) {
                // ★ 第 425 轮：槽本体已清空 ⇒ 导的是归档快照（从 CAS 对象流进 zip）
                if (slot == null) {
                    Toast.makeText(a, R.string.pending_lost, Toast.LENGTH_LONG).show();
                } else {
                    doExportArchive(a, uri, slot);
                }
            }
            return true;
        }
        return false;
    }


    // ── 导出到共享存储（F6） ──────────────────────────────────────────────

    /**
     * 扫一个槽的 `saves/`（只文件、跳过点开头的）并**按名称升序**排好。
     *
     * ★ 2026-10-07（第 122 轮）从 {@link #fillSaves} 里拆出来：存档**页面**现在要自己
     *   先筛（搜索词）再排（名称 / 大小 / 最新在前）⇒ "扫描"与"填列表"必须能分开。
     *   排序走 {@link ListQuery}（与页面上"按名称"那一档**同一个实现**，不另写一份比较器）。
     */
    static File[] listSaves(Activity a, String slotName) {
        File dir = new File(Data.dirOf(a, slotName), "saves");   // 手拼：**别**用会 mkdirs 的那个
        File[] fs = dir.listFiles(ONLY_FILES);
        if (fs == null) fs = new File[0];
        List<File> sorted = ListQuery.apply(Arrays.asList(fs), "", ListQuery.SORT_NAME, false,
                ListQuery.FILE_KEY);
        return sorted.toArray(new File[0]);
    }

    /**
     * 删除一份存档 —— **挪去中转站，不硬删**（第 157 轮；与 `MapFiles` / `BlueprintFiles` 同一条纪律）。
     *
     * <p>🔴 安全判据（两条都过才动）：
     * ① 它必须是 `savesDir` 的**直接子项**；
     * ② 游戏进程没在跑（存档正被游戏读写，抢文件会写出半份）。</p>
     *
     * @return 成功返回中转站里的那份；否则 null
     */
    static File deleteSaveToTrash(android.content.Context ctx, File savesDir, File saveFile, File trashDir) {
        if (savesDir == null || saveFile == null || trashDir == null) return null;
        // 2026-11-12（第 359 轮）：按**运行实例**判（以前是全局 gameAlive：别的槽在跑也删不了）。
        // 槽名从 saves 目录反查；产品路径一定反查得到，反查不到才退回全局判据（保守）。
        String slot = Data.slotOfDir(ctx, savesDir.getParentFile());
        if (WriteGate.blockedSlotOrGlobal(ctx, slot)) return null;   // 这个槽的实例在跑：不动
        try {
            if (!savesDir.getCanonicalFile().equals(saveFile.getParentFile().getCanonicalFile())) {
                return null;                                        // 不是这个目录的直接子项
            }
        } catch (Throwable t) {
            return null;
        }
        if (!saveFile.isFile()) return null;
        if (!trashDir.isDirectory() && !trashDir.mkdirs() && !trashDir.isDirectory()) return null;
        File moved = new File(trashDir, Trash.nameFor(Trash.slotLabel(savesDir), saveFile.getName()));
        if (!Trash.move(saveFile, moved)) return null;               // 跨卷兜底（见 MapFiles.place）
        Trash.pruneIn(trashDir);
        return moved;
    }

    /**
     * ★★ 2026-10-06（第 115 轮第六批）：把一个槽的存档列表**填进一个 ListView**。
     *
     * <p>为什么要抽出来：这份列表原来只填进**对话框**（`exportSave` / `showSaves`），
     * 而第六批把「看每份存档」做成了**页面**（{@link SlotsActivity}）⇒ 两边要的完全是同一套：
     * 扫描 → 排序 → "文件名 + 大小" → **meta 后台渐进补** → **只刷那一行**。
     *
     * <p>⚠️ 三条老是踩的：① 列表**没有份数上限**（几百份存档），所以只能后台补；
     * ② 补的时候**绝不能用 `notifyDataSetChanged()`**（整片重排 ⇒ 用户一边滚一边跳）；
     * ③ 后台线程要能**停**：对话框那条路靠 `aliveOrNull[0]`（关掉即停），
     * 页面那条路传 null ⇒ 用 {@link Util#dead(Activity)} 判（转屏 / 退出都会停）。
     *
     * <p>★ 2026-10-06（第 116 轮）：**顺带把预览缩略图也补上**（用户：「让存档和蓝图页面也能像
     * 地图一样有预览图片」）。存档本来就是 `.msav`（REF §72）⇒ 解码/上色/缓存全部照用地图那条
     * （{@link MapLoad#image(Context, File, String, int)}），这里只是多一个"补图"的动作：
     * 同一个后台线程、同一个"只刷这一行"、**出不了图就保持 GONE**（不留空框）。
     * ⚠️ 配色表来自**本槽指向的版本 APK**：槽没指定版本 ⇒ 没配色表 ⇒ 这一列全是空的
     * （与地图页同一条，不是新引入的退化）。
     *
     * @param aliveOrNull 对话框的"还开着吗"标志；页面传 **null**
     * @param files 要显示的（顺序就是列表顺序）；调用方拿它按下标取文件，**不要重扫**
     * @param click 行单击（**容器形态**用；对话框那条路仍走 `ListView` 的 `OnItemClickListener`，传 null）
     *
     * <p>⚠️ 第 127 轮起**只剩这一个重载**：原来那个"自己扫一遍再填"的 3 参版本只有
     *   导出对话框在用，而它改走 {@link BatchIo#pickMulti}（适配器由那边造）⇒ 已删；
     *   "异步补内容"那一半拆到 {@link #fillSavesInto}（勾选对话框也要同一份实现）。
     * <p>★★ 2026-10-16（第 151b 轮）：第 3 参从 `ListView` 放宽成 `ViewGroup` ——
     *   存档页改成"整页可滚 + 手工挂载容器"（横屏点不到下面的那个 bug），
     *   而对话框那条路仍然传 `ListView`；两种容器都由
     *   {@link MsavListAdapter#fillInto} / `refresh*` 内部判（见那里的 `rowAt`）。
     */
    static File[] fillSaves(final Activity a, final String slotName, final android.view.ViewGroup lv,
                            final boolean[] aliveOrNull, final File[] files,
                            final MsavListAdapter.RowClick click) {
        final String[] titles = new String[files.length];
        final String[] subs = new String[files.length];
        final android.graphics.Bitmap[] thumbs = new android.graphics.Bitmap[files.length];
        for (int i = 0; i < files.length; i++) {
            titles[i] = files[i].getName();
            subs[i] = Util.formatSize(files[i].length());
        }
        final MsavListAdapter adapter = new MsavListAdapter(a, titles, subs, thumbs);
        if (lv instanceof android.widget.ListView) {
            ((android.widget.ListView) lv).setAdapter(adapter);      // 对话框那条路（F13 的列表）
        } else {
            adapter.fillInto(lv, click);                              // 页面那条路（整页可滚）
        }
        fillSavesInto(a, slotName, lv, adapter, aliveOrNull, files);
        return files;
    }

    /**
     * ★ 第 127 轮：**异步补内容那一半**单独拆出来 —— 批量导出的勾选对话框
     *   （{@link BatchIo#pickMulti}）自己造适配器（它要多一个勾选列），
     *   但"名字 + 大小先出，meta 行与缩略图后台再补"这件事必须**只有一份实现**
     *   （两份的话，哪天改了"只刷那一行"的做法就会有一边反弹回整片重排）。
     */
    static void fillSavesInto(final Activity a, final String slotName, final android.view.ViewGroup lv,
                              final MsavListAdapter adapter, final boolean[] aliveOrNull,
                              final File[] files) {
        new Thread(new Runnable() {
            @Override public void run() {
                // 配色表：**本槽指向的版本 APK**（读不到就是 null ⇒ 一条缩略图都不出，界面留白）
                String apk = null;
                try {
                    apk = Mods.targetsFor(a, slotName).apkPath;
                } catch (Throwable ignored) {
                }
                final String apkPath = apk;
                for (int i = 0; i < files.length; i++) {
                    if (!stillAlive(a, aliveOrNull)) return;
                    final int idx = i;
                    final String line = msavLine(a, MsavMeta.read(files[idx]));
                    a.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!stillAlive(a, aliveOrNull)) return;
                            String size = Util.formatSize(files[idx].length());
                            adapter.setSub(idx, line.isEmpty() ? size : (size + " · " + line));
                            // ★ 只刷新**这一行**（见 {@link MsavListAdapter#refreshSub} 的长注释）
                            adapter.refreshSub(lv, idx);
                        }
                    });
                    // ★ 预览图（上面是文字、下面是图，**同一趟后台**里顺序做完）
                    final android.graphics.Bitmap bm =
                            MapLoad.image(a, files[idx], apkPath, MapLoad.THUMB, slotName);
                    if (bm == null) continue;
                    a.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!stillAlive(a, aliveOrNull)) return;
                            adapter.setThumb(idx, bm);
                            adapter.refreshThumb(lv, idx);
                        }
                    });
                }
            }
        }, "msav-list").start();
    }

    /**
     * 后台补列表时"还该继续吗" —— **两个条件都要判**（2026-10-07 第 122 轮）。
     *
     * <p>原来只有一条：对话框传自己的标志、页面传 null 走 {@link Util#dead(Activity)}。
     * 存档页加搜索框之后**每次输入都会重填一遍列表**，于是多出一条更隐蔽的路：
     * 上一趟后台线程还在跑，而它手里的 `adapter` 已经是**上一代**的了 ——
     * 它按旧下标调 {@link MsavListAdapter#refreshSub} 会写到**新**适配器的同一行上
     * （症状是"筛出来的那行文字跟行对不上"，滚一下又好了）。
     * ⇒ 页面每次都换一个新的标志数组、把旧的按掉（见 `SavesActivity.rebuildList`），
     * 这里再补上"Activity 已经死了也别写了"。
     */
    private static boolean stillAlive(Activity a, boolean[] flag) {
        return (flag == null || flag[0]) && !Util.dead(a);
    }

    /**
     * F6 ①：导出存档（把这个槽 `saves/` 里的存档拿出来）—— **可以一次导多份**。
     *
     * ★ 文件名**用原始名**（`f.getName()`）—— 存档名就是玩家在游戏里看到的那个名字
     *   （见 {@link Msav#safeName} 的注释）；导出时绝不能"安全化"成 ASCII，
     *   否则用户在文件管理器里看到一堆拼音/下划线，根本认不出哪份是哪份。
     *
     * ★ 第 127 轮：勾 1 份 = **老样子**（直接给那份 `.msav`）；勾 ≥2 份 = **一个 zip**
     *   （同一条判据贯穿四个内容页，见 {@link BatchIo} 的类注释）。
     *   列表本体仍是"名字 + 大小先出，meta 行与预览图后台再补"那一套（{@link #fillSavesInto}）。
     */
    static void exportSave(Activity a, final Data.Slot s) {
        // ★ 用 dirOf 手拼 saves/，**不要用 Data.savesDirOf** —— 后者会 mkdirs，
        //   于是"只是打开看看有没有存档"这个只读动作会把空目录造出来，
        //   进而把空槽的导出判定污染成"有内容"（本轮真机实测踩到）。
        File dir = new File(Data.dirOf(a, s.name), "saves");
        File[] fs = dir.listFiles(ONLY_FILES);
        if (fs == null || fs.length == 0) {
            toast(a, Trans.get(a, R.string.export_no_save_fmt, s.name));
            return;
        }
        // ★ 顺序与存档页"按名称"那一档**同一个实现**（ListQuery），别另写一份比较器
        final File[] ordered = listSaves(a, s.name);
        String[] titles = new String[ordered.length];
        String[] subs = new String[ordered.length];
        for (int i = 0; i < ordered.length; i++) {
            titles[i] = ordered[i].getName();
            subs[i] = Util.formatSize(ordered[i].length());
        }
        BatchIo.pickMulti(a, R.string.export_pick_title_fmt,
                Trans.get(a, R.string.batch_export_head_fmt, ordered.length),
                titles, subs, null, new BatchIo.Filler() {
                    @Override public void fill(MsavListAdapter ad, android.widget.ListView lv,
                                               boolean[] alive) {
                        // ★ 与存档页**同一套**补内容实现（后台渐进补 + 只刷那一行）
                        fillSavesInto(a, s.name, lv, ad, alive, ordered);
                    }
                }, R.string.batch_export_btn_fmt, R.string.pick_share_toggle,
                new BatchIo.OnPickShare() {
                    @Override public void onPick(List<Integer> idx, boolean share, CardStack card) {
                        if (idx.size() == 1) {
                            File f = ordered[idx.get(0).intValue()];
                            if (share) {
                                shareSave(a, f);
                                return;
                            }
                            card.dismiss();
                            startExportSave(a, f);
                            return;
                        }
                        List<Exporter.Src> srcs = new java.util.ArrayList<>();
                        for (Integer i : idx) {
                            File f = ordered[i.intValue()];
                            srcs.add(Exporter.Src.ofFile(f, f.getName()));
                        }
                        if (share) {
                            BatchIo.startShare(card, a, srcs, BatchIo.suggestZipName("saves"));
                        } else {
                            BatchIo.startExport(card, a, srcs, BatchIo.suggestZipName("saves"));
                        }
                    }
                });
    }

    /**
     * 只列「读不出来」的那几份存档 —— 槽页副标题那句「⚠ N 份读不出来」的落点。
     *
     * ★ 为什么要有它：副标题只能说"有几份"，用户下一步要知道**是哪几份、为什么**（原因在
     *   {@link MsavMeta#error}）。原来这件事只能靠点「导出存档」的列表顺带看到 ——
     *   用"导出"去查健康状态，路子不对（本仓的老毛病：功能对了、入口不对）。
     * ★ 判据与槽页副标题**同一个** {@link MsavMeta#summarize}，不是第二份实现。
     * ⚠️ 纯只读列表：**点行不做任何事**，也不提供删除 —— 存档是用户的东西，
     *   删只走游戏自己的界面或明确的操作卡。
     */
    static void showUnreadable(final Activity a, final String slotName) {
        final File dir = new File(Data.dirOf(a, slotName), "saves");
        final File[] fs = dir.listFiles();
        new Thread(new Runnable() {
            @Override public void run() {
                final MsavMeta.Saves sm = MsavMeta.summarize(fs);
                final List<MsavMeta.Bad> bad = sm.unreadable;
                final String[] titles = new String[bad.size()];
                final String[] subs = new String[bad.size()];
                for (int i = 0; i < bad.size(); i++) {
                    titles[i] = bad.get(i).file.getName();
                    subs[i] = msavLine(a, bad.get(i).meta);
                }
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        // ⚠️ 只判 isFinishing() 挡不住转屏（那一刻它是 false）——
                        //    统一走 Util.dead()，见那里的注释。
                        if (Util.dead(a)) return;
                        if (titles.length == 0) {
                            // 扫盘之后发现其实都读得出来（用户刚在游戏里覆盖保存过）
                            toast(a, Trans.get(a, R.string.msav_all_ok));
                            return;
                        }
                        View listView = a.getLayoutInflater().inflate(R.layout.dialog_msav_list, null);
                        android.widget.ListView lv =
                                (android.widget.ListView) listView.findViewById(R.id.msav_list);
                        lv.setAdapter(new MsavListAdapter(a, titles, subs));
                        new AlertDialog.Builder(a)
                                .setTitle(Trans.get(a, R.string.msav_bad_list_title_fmt, titles.length))
                                .setView(listView)
                                .setPositiveButton(R.string.close, null)
                                .show();
                    }
                });
            }
        }, "msav-unreadable").start();
    }


    /**
     * 一份存档的详情（**只读**）：文件名当标题，上面一张**预览大图**，正文是「地图名 + 那几行」，
     * 正按钮给「导出这一份…」的直接出口。
     *
     * ★ 为什么正文自己拼一句"地图："：存档的 `displayName()` 是**它是从哪张图上存下来的**
     *   （战役存档就是当时的地区名），而 {@link MsavText#detail} 是地图页与存档页**共用**的
     *   那一段（地图页的标题里已经有真名，所以那边不能重复加）。⇒ 这里加、那边不加。
     * ⚠️ 读 meta 走后台线程（大的存档要开流），与列表那条同一个理由。
     * ★ 2026-10-06（第 116 轮）：加预览大图 —— **和 meta 同一趟后台**做完再弹窗
     *   （弹窗一出来就是完整的，不用"先弹出来再刷图"）；出不了图就保持 GONE，不留空框。
     * ⚠️ 弹窗正文从 `setMessage` 换成**自定义 view**：两者在 AlertDialog 里互斥。
     */
    // ★ 2026-10-06（第六批）：包级可见（原来是 private）—— 存档**页面**（SlotsActivity）点一行要调它。
    static void showSaveDetail(final Activity a, final String slotName, final File f) {
        new Thread(new Runnable() {
            @Override public void run() {
                final MsavMeta m = MsavMeta.read(f);
                final String body = saveDetailText(a, m);
                // 预览大图：配色表取**本槽指向的版本 APK**（与列表那条同一处口径）
                String apk = null;
                try {
                    apk = Mods.targetsFor(a, slotName).apkPath;
                } catch (Throwable ignored) {
                }
                final android.graphics.Bitmap bm = MapLoad.image(a, f, apk, MapLoad.BIG, slotName);
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (Util.dead(a)) return;
                        View box = a.getLayoutInflater().inflate(R.layout.dialog_msav_detail, null);
                        ((TextView) box.findViewById(R.id.msav_detail_text)).setText(body);
                        android.widget.ImageView iv =
                                (android.widget.ImageView) box.findViewById(R.id.msav_detail_image);
                        if (bm != null && iv != null) {
                            iv.setImageBitmap(bm);
                            iv.setVisibility(View.VISIBLE);
                        }
                        new AlertDialog.Builder(a)
                                .setTitle(Trans.get(a, R.string.save_detail_title_fmt, f.getName()))
                                .setView(box)
                                .setPositiveButton(R.string.save_detail_export,
                                        new DialogInterface.OnClickListener() {
                                            @Override public void onClick(DialogInterface d, int w) {
                                                startExportSave(a, f);
                                            }
                                        })
                                .setNegativeButton(R.string.close, null)
                                .show();
                    }
                });
            }
        }, "msav-detail").start();
    }

    /**
     * 存档详情的正文（**唯一实现**，自检直接喂它 ⇒ 与界面走同一份格式化）。
     * ⚠️ 色码要去掉（`[gold]foo` 在纯文本里是噪声）—— 判据复用 {@link Mods#stripColors}。
     * ⚠️ 参数是 {@link android.content.Context} 而不是 Activity：本方法只用 `getString`
     *   （自检手里只有 Context —— 它要是 Activity 就只能靠真机看，那样等于没有判据）。
     */
    static String saveDetailText(android.content.Context a, MsavMeta m) {
        StringBuilder sb = new StringBuilder();
        if (m != null && m.ok) {
            String n = Mods.stripColors(m.displayName()).trim();
            if (!n.isEmpty()) sb.append(Trans.get(a, R.string.msav_lbl_map_fmt, n)).append('\n');
        }
        sb.append(MsavText.detail(a, m));
        return sb.toString();
    }

    /**
     * 单份存档的导出（**唯一实现**）：导出列表与存档详情两处共用。
     * ★ 待办目标（{@link #sExportSrc}）在这里写、在 `onActivityResult` 的 REQ_EXPORT 分支里清 ——
     *   "每次发起前重设、回调进来先清空"那条纪律只有这一处落点。
     */
    private static void startExportSave(Activity a, File f) {
        sExportKind = EXPORT_FILE;
        sExportSrc = f;
        sExportSlot = null;
        sExportRoots = null;
        sSharePlan = null;
        Pending.put(a, PEND_EXPORT, exportJson(EXPORT_FILE, null, f));   // 第 177 轮
        a.startActivityForResult(Intent.createChooser(
                Exporter.createDoc(f.getName(), "application/octet-stream"),
                Trans.get(a, R.string.chooser_export)), REQ_EXPORT);
    }

    /**
     * 单份存档的**分享**出口（第 156 轮）：落 `cache/share/` 再交给系统面板。
     *
     * <p>⚠️ 这条路**不需要脱敏**：§91① 的取证（写侧字节码 + 416 份语料 + 用本机真实 `usid`
     * 反搜）确认**单份存档结构上没有身份字段**；含身份凭据的是**整槽包里的 `settings.bin`**
     * —— 那是分享包那条路的事，别把脱敏逻辑搬到这里。</p>
     */
    static void shareSave(final Activity a, final File f) {
        new Thread(new Runnable() {
            @Override public void run() {
                android.net.Uri uri = null;
                String err = null;
                try {
                    uri = ShareOut.stageCopy(a, f.getName(), f);
                } catch (Throwable t) {
                    err = Util.ioReason(a, t);
                    android.util.Log.w("MDTLauncher", "save share failed", t);
                }
                final android.net.Uri fu = uri;
                final String fe = err;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (Util.dead(a)) return;
                        if (fe != null) {
                            alert(a, Trans.get(a, R.string.export_failed), fe);
                            return;
                        }
                        ShareOut.launch(a, fu);
                    }
                });
            }
        }, "save-share").start();
    }

    /** 存档行第二行（只此一处）：口径在 {@link MsavText#shortLine} */
    private static String msavLine(Activity a, MsavMeta m) {
        if (m == null || !m.ok) {
            // ★ 原因走 `MsavText.userReason()`（异常类名要翻成白话），不是原始的 `error`（那是给排查看的）
            return m == null ? "" : Trans.get(a, R.string.msav_unreadable_fmt, MsavText.userReason(a, m));
        }
        return MsavText.shortLine(a, m, true);
    }

    /**
     * F6 ②：整槽导出（打包成 zip，换机迁移用）。
     *
     * 口径 = {@link Data#contentRoots}：**槽里除排除项以外的全部内容**
     * （排除名单见 {@link Data#SLOT_EXCLUDE} —— `config.json`/`import`/`natives`
     * 是 HUB 自己的残留，`tmp`/`cache` 是游戏每次启动都会重建的）。
     * ★ **F19 起这条口径与「备份」是同一份实现** —— 理由见 {@link Data#SLOT_EXCLUDE}
     *   的注释（模组会把用户数据放在数据根顶层，白名单式枚举必然漏）。
     *
     * ⚠️ 游戏正在跑时**只提示不拦截**：导出是纯只读，最坏情况是拿到一份半写状态的存档；
     *    而"必须先退游戏"会让只想备份一下的人平白多一步。
     *    （对比：备份 / 恢复是**写**操作，必须拦，那条纪律见类头注释。）
     */
    static void exportSlot(Activity a, final Data.Slot s) {
        exportSlot(null, a, s);
    }

    /** 卡片里有栈就推一页；没有就自己开一张（第 265 轮）。 */
    static void exportSlot(final CardStack parent, final Activity a, final Data.Slot s) {
        final List<File> roots = Data.contentRoots(a, s.name);
        if (roots.isEmpty()) {
            // ★ 拦在 SAF **之前**。放到后面的话用户已经点了"保存"，
            //   系统会先建出一个 0 字节的 zip 我们才报错 —— 白留垃圾还让人以为导出过。
            //   文案刻意简短：Toast 只有两行，塞清单会被截断（实测）。
            toast(a, Trans.get(a, R.string.export_slot_empty_fmt));
            return;
        }
        final CardStack[] ref = new CardStack[1];
        ref[0] = CardStack.show(parent, a, Trans.get(a, R.string.export_slot_title_fmt, s.name),
                CardStack.text(a, Trans.get(a, R.string.export_slot_msg_fmt,
                        WriteGate.blockedSlot(a, s.name) ? Trans.get(a, R.string.export_slot_playing) : "")),
                new CardStack.Btn(Trans.get(a, R.string.cancel), new Runnable() {
                    @Override public void run() { ref[0].dismiss(); }
                }),
                new CardStack.Btn(Trans.get(a, R.string.export_ok), new Runnable() {
                    @Override public void run() {
                        ref[0].dismiss();
                        sExportKind = EXPORT_SLOT;
                        sExportSlot = s.name;
                        sExportRoots = roots;
                        sExportSrc = null;
                        sSharePlan = null;
                        Pending.put(a, PEND_EXPORT, exportJson(EXPORT_SLOT, s.name, null));
                        a.startActivityForResult(Intent.createChooser(
                                Exporter.createDoc(suggestZipName(s.name, null), "application/zip"),
                                Trans.get(a, R.string.chooser_export)), REQ_EXPORT);
                    }
                }));
    }

    // ── ★ 第 425 轮：导出归档备份（槽已归档时那一行的替代动作） ────────────────

    /**
     * 归档槽上的「导出归档备份」。
     *
     * <p>★ 与 {@link #exportSlot} 的差别只有一个：内容来源是**归档快照**（池里的对象），
     *   不是槽目录 —— 归档后槽本体已经清空，照老路导出会得到一个空包，
     *   而空槽导出又是被 `export_slot_empty_fmt` 拦着的（白让用户点两次）。
     */
    static void exportArchive(final Activity a, final Data.Slot s) {
        if (Backup.archiveOf(a, s.name) == null) {
            toast(a, Trans.get(a, R.string.slot_err_archived_missing));
            return;
        }
        final CardStack[] ref = new CardStack[1];
        // ⚠️ 第一个参数必须是 null：`CardStack.show(stack, ...)` 对非 null 的 stack 走 `push()`，
        //   而 `push` 在"还没 show 过的卡片"上只往 pages 里加页、从不 `dlg.show()` ⇒ 界面毫无反应
        //   （2026-11-24 用户：「导出归档备份点不了啊」）。空卡要用 `show(null, ...)` 或 `replace(...)`。
        ref[0] = CardStack.show(null, a, Trans.get(a, R.string.slot_archive_export),
                CardStack.text(a, Trans.get(a, R.string.slot_archive_export_sub)),
                new CardStack.Btn(Trans.get(a, R.string.cancel), new Runnable() {
                    @Override public void run() { ref[0].dismiss(); }
                }),
                new CardStack.Btn(Trans.get(a, R.string.export_ok), new Runnable() {
                    @Override public void run() {
                        ref[0].dismiss();
                        sExportKind = EXPORT_ARCHIVE;
                        sExportSlot = s.name;
                        sExportRoots = null;
                        sExportSrc = null;
                        sSharePlan = null;
                        Pending.put(a, PEND_EXPORT, exportJson(EXPORT_ARCHIVE, s.name, null));
                        a.startActivityForResult(Intent.createChooser(
                                Exporter.createDoc(suggestZipName(s.name, "archive"), "application/zip"),
                                Trans.get(a, R.string.chooser_export)), REQ_EXPORT);
                    }
                }));
    }

    private static void doExportArchive(final Activity a, final Uri uri, final String slot) {
        final Backup.Snapshot ss = Backup.archiveOf(a, slot);
        if (ss == null) {
            alert(a, Trans.get(a, R.string.export_failed),
                    Trans.get(a, R.string.slot_err_archived_missing));
            return;
        }
        final CardStack stack = new CardStack(a);
        stack.replace(Trans.get(a, R.string.export_progress_title),
                Trans.get(a, R.string.export_progress_msg_fmt, slot));
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null;
                Exporter.Result r = null;
                try {
                    r = Backup.zipSnapshot(a, uri, ss);
                } catch (Throwable e) {
                    err = Util.ioReason(a, e);
                    android.util.Log.w("MDTLauncher", "export archive failed", e);
                }
                final String fe = err;
                final Exporter.Result fr = r;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fe != null) {
                            stack.replace(Trans.get(a, R.string.export_failed), fe, closeBtn(a, stack));
                            return;
                        }
                        stack.dismiss();
                        toast(a, Trans.get(a, R.string.export_slot_done_fmt,
                                fr.files, Util.formatSize(fr.outBytes)));
                    }
                });
            }
        }, "export-archive").start();
    }

    // ── ★ 第 141 轮：分享用整槽包（脱敏导出） ─────────────────────────────────

    /**
     * **分享用**整槽包：与 {@link #exportSlot} 打的是**同一个包**
     * （同一份 {@link Data#contentRoots}、同一个 {@link Exporter#zipTo}），
     * 只多两个**逐条目动作**（{@link Exporter.Xform}）：把 `settings.bin` 换成剥过身份信息的那份、
     * 把 `server_list.json` 整份丢掉。判据（哪些键敏感 / 哪个文件要丢）全在 {@link SharePack}。
     *
     * <p>起因是用户 2026-10-13 的一句问话：「据说存档里包含玩家的 uid，分享存档会导致被冒充？」
     * —— 取证结论写在 {@link SharePack} 的类注释里（单份**存档**其实不含任何身份字段；
     * 真正含身份凭据的是**整槽包里的** `settings.bin`）。
     *
     * <p>🔴 **两段式（先算计划、再弹框、最后打包）**，两个理由：
     * <ol>
     *   <li>确认框里的数字必须是**真会发生**的（"这次会去掉 31 项"）——
     *     若先让用户点「选择保存位置」、再在后台发现设置读不出来，那时系统**已经建出一个 0 字节的 zip**
     *     （与 {@link #exportSlot} 把"空槽"拦在 SAF 之前是同一条纪律）；</li>
     *   <li>解析 `settings.bin` 是 IO + CPU（真实文件 5908 个键 / 502 KB）⇒ 不能放 UI 线程。</li>
     * </ol>
     *
     * <p>⚠️ 游戏在跑时**只提示不拦截** —— 与整槽导出同一条（导出是只读的，
     * 最坏是拿到一份半写状态的存档；"必须先退游戏"会让只想备份一下的人平白多一步）。
     */
    static void shareSlot(Activity a, final Data.Slot s) {
        shareSlot(null, a, s);
    }

    /** 卡片里有栈就推一页；没有就自己开一张（第 265 轮）。 */
    static void shareSlot(final CardStack parent, final Activity a, final Data.Slot s) {
        final List<File> roots = Data.contentRoots(a, s.name);
        if (roots.isEmpty()) {
            // 与整槽导出共用同一句：这里拦下来，用户还没点"保存"，不会白留一个 0 字节文件
            toast(a, Trans.get(a, R.string.export_slot_empty_fmt));
            return;
        }
        final File dir = Data.dirOf(a, s.name);
        new Thread(new Runnable() {
            @Override public void run() {
                final SharePack.Plan plan = SharePack.plan(dir);
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (a.isFinishing()) return;
                        if (!plan.ok()) {
                            // ★ 读不出来 ⇒ **拒绝导出**（判据与话术见 SharePack 类注释②：
                            //   不许把"没确认过"的文件塞进一个标着"已脱敏"的包里）。
                            //   原始原因只进日志（它是维护者视角的，见 SharePack.Plan.failReason）。
                            android.util.Log.w("MDTLauncher",
                                    "share pack refused: " + plan.failReason);
                            alert(a, Trans.get(a, R.string.export_failed),
                                    Trans.get(a, R.string.share_slot_err_settings));
                            return;
                        }
                        promptShare(parent, a, s, roots, plan);
                    }
                });
            }
        }, "share-plan").start();
    }

    /** 分享包的确认框：**把这次会去掉什么说在脸上**，然后才让用户去选落点 */
    private static void promptShare(final CardStack parent, final Activity a, final Data.Slot s,
                                    final List<File> roots, final SharePack.Plan plan) {
        StringBuilder extra = new StringBuilder();
        if (plan.removedKeys > 0) {
            extra.append(Trans.get(a, R.string.share_slot_found_fmt,
                    plan.removedKeys, plan.serverIds));
        } else {
            extra.append(Trans.get(a, R.string.share_slot_none));
        }
        // ★ 第 144 轮：再说一句「去掉这些东西大约省下多少」——
        //   用户的目标就是「尽可能小、要过网络」⇒ 这个数得让他看见。
        if (plan.droppedBytes > 0) {
            extra.append('\n').append(Trans.get(a, R.string.share_slot_saved_fmt,
                    Util.formatSize(plan.droppedBytes)));
        }
        // ⚠️ 这里原来还有一句条件句「另外会去掉你收藏的服务器列表」——
        //   而类别句（`share_slot_msg_fmt`）里已经说过一遍 ⇒ 真机上那一屏**同一件事说两遍**
        //   （用户 2026-10-13：「怎么存在两遍啊」）。⇒ 类别由静态句统一说，**不再有第二句**；
        //   自检里补了一条"同一屏只许出现一次"的断言钉住它。
        // ★ 第 265 轮：三个动作改成卡片里的三个按钮，顺序与原来一致（取消 / 直接分享 / 导出）
        final CardStack[] ref = new CardStack[1];
        ref[0] = CardStack.show(parent, a, Trans.get(a, R.string.share_slot_title_fmt, s.name),
                CardStack.text(a, Trans.get(a, R.string.share_slot_msg_fmt, extra.toString(),
                        WriteGate.blockedSlot(a, s.name) ? Trans.get(a, R.string.export_slot_playing) : "")),
                new CardStack.Btn(Trans.get(a, R.string.cancel), new Runnable() {
                    @Override public void run() { ref[0].dismiss(); }
                }),
                // ★ 第 156 轮：「直接分享」—— 与「导出」打的是**同一个包**（同一个 plan、
                //   同一个 zipToOut、同一个压缩级别），只是落点是缓存而不是 SAF。
                new CardStack.Btn(Trans.get(a, R.string.share_pack_btn), new Runnable() {
                    @Override public void run() {
                        ref[0].dismiss();
                        doSharePackCached(a, s.name, roots, plan);
                    }
                }),
                new CardStack.Btn(Trans.get(a, R.string.export_ok), new Runnable() {
                    @Override public void run() {
                        ref[0].dismiss();
                        sExportKind = EXPORT_SHARE;
                        sExportSlot = s.name;
                        sExportRoots = roots;
                        sExportSrc = null;
                        sSharePlan = plan;
                        Pending.put(a, PEND_EXPORT, exportJson(EXPORT_SHARE, s.name, null));
                        a.startActivityForResult(Intent.createChooser(
                                Exporter.createDoc(suggestZipName(s.name, "share"), "application/zip"),
                                Trans.get(a, R.string.chooser_export)), REQ_EXPORT);
                    }
                }));
    }

    private static void doExportShare(final Activity a, final Uri uri, final String slot,
                                      final List<File> roots, final SharePack.Plan plan) {
        if (roots == null || roots.isEmpty()) {
            alert(a, Trans.get(a, R.string.export_failed),
                    Trans.get(a, R.string.export_slot_empty_fmt));
            return;
        }
        // ★ 第 269 轮：进度画在卡片里（原来 ProgressDialog）
        final CardStack stack = new CardStack(a);
        stack.replace(Trans.get(a, R.string.export_progress_title),
                Trans.get(a, R.string.share_progress_msg_fmt, slot));
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null;
                Exporter.Result r = null;
                SharePack.Plan p = plan;
                try {
                    // ★ 第 177 轮：进程重建后内存里的 plan 没了 ⇒ 现算一份
                    //   （派生量不落盘：`settings.bin` 的字节 + 删了几个键都能从槽目录重算）。
                    if (p == null) p = SharePack.plan(Data.dirOf(a, slot));
                    if (!p.ok()) {
                        // 与 shareSlot 的预检同一句话：读不出来就**拒绝导出**
                        err = Trans.get(a, R.string.share_slot_err_settings);
                    } else {
                        // ★ 第 144 轮：分享包**要过网络** ⇒ 用最高压缩（本地备份那条路照旧 BEST_SPEED）
                        r = Exporter.zipTo(a, uri, Data.dirOf(a, slot), roots, shareXform(p),
                                java.util.zip.Deflater.BEST_COMPRESSION);
                    }
                } catch (Throwable e) {
                    err = Util.ioReason(a, e);
                    android.util.Log.w("MDTLauncher", "export share pack failed", e);
                }
                final String fe = err;
                final Exporter.Result fr = r;
                final SharePack.Plan fp = p;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fe != null) {
                            stack.replace(Trans.get(a, R.string.export_failed), fe, closeBtn(a, stack));
                            return;
                        }
                        // ★ 两个出口分开说：**本来就没有身份信息**（"包和整槽导出一样"）
                        //   与"去掉了 N 项"是两件事，混成一句会让前者看着像漏剥了
                        //   （报告里那句 `untouched()` 也是同一个判据）。
                        stack.dismiss();
                        toast(a, fp != null && fp.removedKeys > 0
                                ? Trans.get(a, R.string.share_slot_done_fmt,
                                        fr.files, Util.formatSize(fr.outBytes), fp.removedKeys)
                                : Trans.get(a, R.string.share_slot_done_clean_fmt,
                                        fr.files, Util.formatSize(fr.outBytes)));
                    }
                });
            }
        }, "export-share").start();
    }

    /**
     * 分享包的**缓存出口**（第 156 轮）：与 {@link #doExportShare} 打的是**同一个包**
     * （同一个 {@link SharePack.Plan}、同一个 {@code zipToOut}、同一个 `BEST_COMPRESSION`），
     * 区别只是**去哪**：不回 SAF，落 `cache/share/` 再由 {@link ShareOut} 交给系统面板。
     *
     * <p>⚠️ 这是个**大文件**（几十~几百 MB）：分享缓存留 24h，期间它一直占着缓存
     * （{@code Storage.Report} 的缓存项已经把它算进去）。写失败就明说，不退回保存。</p>
     */
    private static void doSharePackCached(final Activity a, final String slot,
                                          final List<File> roots, final SharePack.Plan plan) {
        if (roots == null || roots.isEmpty()) {
            alert(a, Trans.get(a, R.string.export_failed),
                    Trans.get(a, R.string.export_slot_empty_fmt));
            return;
        }
        // ★ 第 269 轮：进度画在卡片里（原来 ProgressDialog）
        final CardStack stack = new CardStack(a);
        stack.replace(Trans.get(a, R.string.export_progress_title),
                Trans.get(a, R.string.share_progress_msg_fmt, slot));
        final String name = suggestZipName(slot, "share");
        new Thread(new Runnable() {
            @Override public void run() {
                android.net.Uri uri = null;
                String err = null;
                try {
                    uri = ShareOut.stage(a, name, new ShareOut.Body() {
                        @Override public void write(OutputStream out) throws IOException {
                            Exporter.zipToOut(a, out, Data.dirOf(a, slot), roots,
                                    shareXform(plan),
                                    java.util.zip.Deflater.BEST_COMPRESSION);
                        }
                    });
                } catch (Throwable t) {
                    err = Util.ioReason(a, t);
                    android.util.Log.w("MDTLauncher", "share pack (cache) failed", t);
                }
                final android.net.Uri fu = uri;
                final String fe = err;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (a.isFinishing()) return;
                        if (fe != null) {
                            stack.replace(Trans.get(a, R.string.export_failed), fe, closeBtn(a, stack));
                            return;
                        }
                        stack.dismiss();          // 交给系统分享面板
                        ShareOut.launch(a, fu);
                    }
                });
            }
        }, "share-pack-cache").start();
    }

    /**
     * 分享包那两个**逐条目动作**（界面与 dev 口共用这一处）。
     * ⚠️ 这里只是把 {@link SharePack} 的判据接到 zip 那条路上 ——
     *   **不许**在本方法里再写一遍"哪些键敏感 / 哪个文件要丢"（第 137 轮那条教训）。
     */
    static Exporter.Xform shareXform(final SharePack.Plan plan) {
        return new Exporter.Xform() {
            @Override public boolean drop(String rel) {
                return SharePack.dropTop(rel);
            }

            @Override public byte[] bytesOf(String rel) {
                return SharePack.bytesFor(rel, plan);
            }
        };
    }

    // ── 第 177 轮（杀后台 P0）：SAF 待办的磁盘表示 ──────────────────────────

    /** `{"slot": "..."}`（导入类待办的最小信息） */
    private static JSONObject slotJson(String slot) {
        JSONObject o = new JSONObject();
        try {
            o.put("slot", slot == null ? "" : slot);
        } catch (Throwable ignored) {
        }
        return o;
    }

    /**
     * 导出类待办的最小信息：**只记"从哪来、到哪去"**。
     *
     * <p>`roots` 与分享包的 `SharePack.Plan` **刻意不落盘**：前者能从槽名重算
     * （`Data.contentRoots`），后者能从槽目录重算（`SharePack.plan`）。
     * 把派生量写进日志只会制造"日志与磁盘不一致"的第二个真相。
     */
    private static JSONObject exportJson(int kind, String slot, File src) {
        JSONObject o = new JSONObject();
        try {
            o.put("kind", kind);
            if (slot != null) o.put("slot", slot);
            if (src != null) o.put("src", src.getAbsolutePath());
        } catch (Throwable ignored) {
        }
        return o;
    }

    /**
     * 建议文件名：`mdt-<槽名>[-<tag>]-20261001-1907.zip`
     * （槽名保留原样；它已过 {@link Data#sanitizeSlot}）。
     *
     * @param tag 附加标记（分享包传 `share`；`null`/空 = 普通整槽包）
     */
    private static String suggestZipName(String slot, String tag) {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
        String n = slot == null ? "" : slot.trim();
        // EXTRA_TITLE 支持非 ASCII，但把文件系统层面非法的字符先剔掉更稳
        n = n.replace('/', '_').replace('\\', '_').replace(':', '_')
             .replace('*', '_').replace('?', '_').replace('"', '_')
             .replace('<', '_').replace('>', '_').replace('|', '_').trim();
        if (n.isEmpty()) n = "slot";
        String t = (tag == null || tag.trim().isEmpty()) ? "" : "-" + tag.trim();
        return "mdt-" + n + t + "-" + stamp + ".zip";
    }

    /**
     * ⚠️ F6c 起：要打包的条目清单**搬到了数据层** {@link Data#contentRoots}，
     * 口径 =「全部内容 − 排除名单」（{@link Data#SLOT_EXCLUDE}）。
     * ★ F19 起这份口径**备份也在用**（用户："备份槽不要用白名单，有的模组会乱放配置文件"）
     *   ⇒ 从此"导出有、备份没有"这类分叉在结构上不可能发生。
     * 这里不保留任何"本地口径"，否则两处早晚会分叉。
     */

    private static void doExportFile(final Activity a, final Uri uri, final File src) {
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null;
                long n = 0;
                try {
                    n = Exporter.writeFile(a, uri, src);
                } catch (Throwable e) {
                    err = Util.ioReason(a, e);
                    android.util.Log.w("MDTLauncher", "export file failed", e);
                }
                final String fe = err;
                final long fn = n;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fe != null) {
                            alert(a, Trans.get(a, R.string.export_failed), fe);
                            return;
                        }
                        toast(a, Trans.get(a, R.string.export_done_fmt,
                                src.getName(), Util.formatSize(fn)));
                    }
                });
            }
        }, "export-file").start();
    }

    private static void doExportSlot(final Activity a, final Uri uri, final String slot, final List<File> roots) {
        if (roots == null || roots.isEmpty()) {
            alert(a, Trans.get(a, R.string.export_failed),
                    Trans.get(a, R.string.export_slot_empty_fmt));
            return;
        }
        final CardStack stack = new CardStack(a);
        stack.replace(Trans.get(a, R.string.export_progress_title),
                Trans.get(a, R.string.export_progress_msg_fmt, slot));
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null;
                Exporter.Result r = null;
                try {
                    r = Exporter.zipTo(a, uri,
                            Data.dirOf(a, slot), roots);
                } catch (Throwable e) {
                    err = Util.ioReason(a, e);
                    android.util.Log.w("MDTLauncher", "export slot failed", e);
                }
                final String fe = err;
                final Exporter.Result fr = r;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fe != null) {
                            stack.replace(Trans.get(a, R.string.export_failed), fe, closeBtn(a, stack));
                            return;
                        }
                        stack.dismiss();
                        toast(a, Trans.get(a, R.string.export_slot_done_fmt,
                                fr.files, Util.formatSize(fr.outBytes)));
                    }
                });
            }
        }, "export-slot").start();
    }

    /*
     * ★ 2026-10-06（第 115 轮第五批）：这里原来有个 `msgOf(Exception)`（`getMessage()`，
     *   空则 `String.valueOf(e)`），五个调用点全都把它当**弹窗正文** ⇒ 用户会看到
     *   `java.io.IOException: write failed: ENOSPC (No space left on device)` 这种句子。
     *   ⇒ 已删掉，统一走 {@link Util#ioReason}（认识的 errno 翻白话、我们自己的文案原样透传）。
     */

    /** 目标槽是否正被游戏占用（占用了就不许往里写，除非是纯读的导出） */
    static boolean blockedByGame(Activity a, Data.Slot s) {
        // 2026-11-12（第 359 轮）：按**运行实例**判（多开前置）。以前是
        // `s.active && gameAlive`（只保护"当前槽"），多开下另一个在跑的槽会漏。
        if (s != null && WriteGate.blockedSlot(a, s.name)) {
            alert(a, Trans.get(a, R.string.game_busy_title),
                    Trans.get(a, R.string.game_busy_msg_fmt, s.name));
            return true;
        }
        return false;
    }

    // ── .msav 迁移 ────────────────────────────────────────────────────────

    /**
     * 存档导入入口的**唯一**判据 —— SAF 那条路（{@link #onActivityResult} 的 `REQ_MSAV`）
     * 与 F9 深链那条路（{@link SavesActivity} 的入口）共用。
     *
     * <p>≥2 份或一个压缩包 ⇒ 批量（判据 {@link BatchIo#wantsBatch}）；
     * 一份普通文件 ⇒ 单份那条老路（{@link #importMsav}：含改名框与逐个同名确认）。
     *
     * <p>⚠️ 写槽那道门禁（{@link #blockedByGame}）**没有**收进这里：它要的是 `Data.Slot`
     * （判"这个槽有没有运行实例"，2026-11-12 起按实例判，见 `WriteGate`）⇒ 留在两处调用点上
     * 各过一遍，用的是同一个实现。
     */
    static void importDocs(Activity a, String slot, List<BatchIo.Doc> docs, SlotOps.Host h) {
        if (docs == null || docs.isEmpty() || slot == null) return;
        final SlotOps.Host hh = h;
        if (BatchIo.wantsBatch(docs)) {
            BatchIo.runImport(a, slot, docs, BatchIo.KIND_SAVES,
                    hh == null ? null : new Runnable() {
                        @Override public void run() {
                            hh.onSlotChanged();         // 页面/槽页重扫自己（导入完列表要跟上）
                        }
                    });
            return;
        }
        importMsav(a, docs.get(0).uri, docs.get(0).name, slot, h);
    }

    /**
     * F15：槽菜单入口 —— 目标槽就是用户刚点的那个，**跳过选槽页**直接挑文件。
     * 这是"导入导出入口同步"的核心：从槽进来时槽已经确定了，再问一次既多余又打断。
     *
     * ★ F15b：原先还有一个"存档页入口"（先选槽页 → 再挑文件）。它与槽菜单这条
     *   是同一件事，造成同一界面上两个入口 ⇒ 已随 UI 一起移除，见 activity_saves.xml。
     */
    static void importSave(Activity a, final Data.Slot s) {
        if (blockedByGame(a, s)) return;
        sMsavTarget = s.name;
        Pending.put(a, PEND_MSAV, slotJson(s.name));       // 第 177 轮：磁盘那半
        pickMsavFile(a);
    }

    /**
     * 挑 .msav（两条入口共用；目标槽必须已经写进 sMsavTarget）。
     * ★ 第 127 轮：**可多选**（选 1 份仍走老路，见 {@link #onActivityResult}）。
     */
    private static void pickMsavFile(Activity a) {
        // */*：各家文件管理器对 .msav 的 MIME 报得五花八门，限死会让用户选不中自己的存档
        BatchIo.pickFiles(a, REQ_MSAV, R.string.chooser_pick_msav);
    }

    /**
     * 把选中的文件流拷进目标槽的 saves/（落盘与判据全在 {@link Msav}），
     * 然后弹**存档名确认框**。
     *
     * ★ F6c 起多了"改名"这一步，理由是硬事实：Mindustry 的存档名**就是文件名**
     *   （列表去掉扩展名显示，见 {@link Msav#safeName}）。导入别人给的存档时名字往往
     *   是 `save1.msav` / `困难模式 (1).msav`，直接落盘等于把别人的命名永久写进
     *   玩家的存档列表 —— 让他在这里改一次，比事后去文件管理器里找省事得多。
     *
     * 非 gzip 的文件**不**单独再弹一次确认，警告并进同一个对话框（少一次弹窗，
     * 而且用户看到警告时手边就是输入框和取消）。
     */
    private static void importMsav(final Activity a, final Uri uri, final String displayName, final String slot, final SlotOps.Host h) {
        final CardStack stack = new CardStack(a);
        stack.replace(Trans.get(a, R.string.msav_import_progress_title),
                Trans.get(a, R.string.msav_import_progress_msg_fmt, displayName, slot));
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null;
                Msav.Stage st = null;
                try {
                    st = Msav.stage(a,
                            a.getContentResolver().openInputStream(uri), displayName, slot);
                } catch (Exception e) {
                    err = Util.ioReason(a, e);
                    android.util.Log.w("MDTLauncher", "msav stage failed: " + err, e);
                }
                final String fe = err;
                final Msav.Stage fst = st;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fe != null) {
                            stack.replace(Trans.get(a, R.string.import_failed), fe, closeBtn(a, stack));
                            return;
                        }
                        // ★ 接下来弹的是**改名框**（inline AlertDialog）⇒ 实例死了就必须停在这里，
                        //   否则 BadTokenException 闪退。⚠️ 但 `.part` 要收掉，别留垃圾。
                        if (Util.dead(a)) {
                            Msav.discard(fst);
                            return;
                        }
                        showMsavNameDialog(stack, a, fst, slot, h);
                    }
                });
            }
        }).start();
    }

    /**
     * 存档名确认框（F6c）。预填**存档名（不含 `.msav`）** —— 默认什么都不改就是"和来源同名"，
     * 这最符合直觉；想改的人才去动它。（游戏列表里的名字本来就不带后缀，提示也写着"后缀会自动补上"。）
     *
     * ★ 校验不通过**不关窗**（接管 BUTTON_POSITIVE，见 promptPolicy 的注释）：
     *   否则名字填空了会静默丢弃，用户只觉得"点了没反应"。
     * ★ 取消（含返回键）要 `Msav.discard` 掉那个 `.part`，不然槽里留下垃圾。
     */
    private static void showMsavNameDialog(final Activity a, final Msav.Stage st, final String slot, final SlotOps.Host h) {
        showMsavNameDialog(null, a, st, slot, h);
    }

    /** 卡片里有栈就推一页；没有就自己开一张（第 265 轮：改名框 ↔ 同名确认原来两个窗）。 */
    private static void showMsavNameDialog(final CardStack parent, final Activity a, final Msav.Stage st,
                                           final String slot, final SlotOps.Host h) {
        View form = a.getLayoutInflater().inflate(R.layout.dialog_msav_name, null);
        final EditText name = (EditText) form.findViewById(R.id.msav_name);
        name.setText(Msav.baseName(st.base));
        name.setSelection(name.getText().length());
        // 布局里那些静态文案已搬到 Java（见 Trans）：布局够不到用户语言包
        Trans.bind(form, R.id.tx_msav_name_hint, R.string.msav_name_hint);
        Trans.bind(form, R.id.msav_warn, R.string.msav_not_zlib_warn);
        if (!st.zlib) form.findViewById(R.id.msav_warn).setVisibility(View.VISIBLE);

        final CardStack[] ref = new CardStack[1];
        ref[0] = CardStack.show(parent, a, Trans.get(a, R.string.msav_name_title_fmt, slot),
                CardStack.wrap(a, form),
                new CardStack.Btn(Trans.get(a, R.string.cancel), new Runnable() {
                    @Override public void run() {
                        Msav.discard(st);
                        ref[0].dismiss();
                    }
                }),
                new CardStack.Btn(Trans.get(a, st.zlib ? R.string.import_btn : R.string.import_anyway),
                        new Runnable() {
                    @Override public void run() {
                        String raw = name.getText().toString().trim();
                        if (raw.isEmpty()) {
                            // 名字为空**不关页**（旧版靠接管正按钮做到）
                            toast(a, Trans.get(a, R.string.msav_name_empty));
                            return;
                        }
                        st.base = Msav.safeName(raw);
                        // ★★ 同名覆盖**必须先问**（2026-10-04 修，P0）：`Msav.commit` 对同名是
                        //    "先 `delete()` 旧的、再改名"，而 `.msav` 既没有中转站也没有备份
                        //    ⇒ 不确认就是**静默删掉用户一份存档**。
                        //    ⚠️ 判据与地图导入那条对齐（`MapsActivity` 的 `map_overwrite_*`）。
                        File dest = new File(st.savesDir, st.base);
                        if (dest.exists()) {
                            // 推到确认页（不关窗）：「换个名字」= pop 回这一页，框里的字还在
                            confirmMsavOverwrite(ref[0], a, st, slot, h, dest.getName());
                            return;
                        }
                        ref[0].dismiss();
                        commitMsav(a, st, slot, h);
                    }
                }));
    }

    /**
     * 「槽里已经有同名存档」的确认页（2026-10-04 修，P0；第 265 轮改成卡片的一页）。
     *
     * ★ 为什么必须补：{@link Msav#commit} 对同名是**先 `delete()` 旧的、再改名**，
     *   而存档既没有中转站也没有备份 ⇒ 少这一问就是**静默丢一份存档**。
     * ★ 三个出口：替换 → {@link #commitMsav}；换个名字 → `pop()` 回改名页（`st` 还活着，`.part` 还在）；
     *   取消 → {@link Msav#discard}。
     * ⚠️ 用返回键 / 点外面关掉这张卡时**不会** discard（旧版靠 `setOnCancelListener`）——
     *   留下的 `.part` 由下一次 {@link Msav#sweepParts} 收，不会进存档列表。
     */
    private static void confirmMsavOverwrite(final CardStack stack, final Activity a, final Msav.Stage st,
                                             final String slot, final SlotOps.Host h,
                                             final String fileName) {
        stack.push(Trans.get(a, R.string.msav_overwrite_title),
                CardStack.text(a, Trans.get(a, R.string.msav_overwrite_msg_fmt, slot, fileName)),
                new CardStack.Btn(Trans.get(a, R.string.cancel), new Runnable() {
                    @Override public void run() {
                        Msav.discard(st);
                        stack.dismiss();
                    }
                }),
                new CardStack.Btn(Trans.get(a, R.string.msav_overwrite_rename), new Runnable() {
                    @Override public void run() { stack.pop(); }
                }),
                new CardStack.Btn(Trans.get(a, R.string.msav_overwrite_ok), new Runnable() {
                    @Override public void run() {
                        stack.dismiss();
                        commitMsav(a, st, slot, h);
                    }
                }));
    }
    private static void commitMsav(final Activity a, Msav.Stage st, String slot, final SlotOps.Host h) {
        try {
            File dest = Msav.commit(a, st);
            Toast.makeText(a, Trans.get(a, R.string.msav_imported_fmt, slot, dest.getName()),
                    Toast.LENGTH_LONG).show();
        } catch (IOException e) {
            Msav.discard(st);
            // ★ 2026-10-06：弹窗正文走 `Util.ioReason`（系统 errno 翻白话），原文进日志
            android.util.Log.w("MDTLauncher", "msav commit failed", e);
            alert(a, Trans.get(a, R.string.import_failed), Util.ioReason(a, e));
        }
        h.onSlotChanged();
    }

    // ── 整槽 zip 导入（F6c） ──────────────────────────────────────────────

    /** F15：槽菜单入口 —— 目标槽已知，跳过选槽页直接选包（与 {@link #pickMsavForSlot} 对称）
     *  ★ F15b：与 .msav 同理，原先的"存档页入口"（先选槽再选包）已移除。 */
    static void importSlot(Activity a, final Data.Slot s) {
        if (blockedByGame(a, s)) return;
        if (blockedByArchive(a, s)) return;
        sZipSlot = s.name;
        Pending.put(a, PEND_ZIP, slotJson(s.name));        // 第 177 轮：磁盘那半
        pickZipFile(a);
    }

    /**
     * ★ 第 425 轮：归档槽拒收写入（整槽导入 / 深链整包 / 分享落地都从这儿过）。
     *
     * <p>为什么单列一道：归档槽的"内容"只在归档快照里，本体是空的。
     * 这时候往里导入一个整槽包，写进去的东西**不会进那份快照**、解除归档一恢复就被覆盖/丢弃 ——
     * 用户会以为"导入成功了"，其实东西没进任何账本。所以宁可当场拒、让他先解除归档。</p>
     */
    private static boolean blockedByArchive(Activity a, Data.Slot s) {
        if (s == null) return true;
        if (!SlotArchive.isArchived(a, s.name)) return false;
        toast(a, Trans.get(a, R.string.slot_archived_rows));
        return true;
    }

    /** 挑 zip（两条入口共用；目标槽必须已经写进 sZipSlot） */
    private static void pickZipFile(Activity a) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        // 用 */* 而不是 application/zip：各家文件管理器 / 网盘对 zip 的 MIME
        // 报得五花八门（octet-stream、x-zip-compressed…），限死会让用户选不中自己的包。
        i.setType("*/*");
        a.startActivityForResult(
                Intent.createChooser(i, Trans.get(a, R.string.chooser_pick_zip)), REQ_ZIP);
    }

    /**
     * ★ F9 深链：外面已经把**整槽包**递进来了（判据 = 包的根上 / 唯一一层包裹目录里有
     * `settings.bin`，见 {@code BatchIo.Probe#slotPack}）⇒ 跳过 SAF 选包，直接走本页
     * 那条既有流程：读包 → 确认框（清单 + 三个模式）→ 解包。
     *
     * <p>⚠️ 两道既有门禁一个都不能少：① 目标槽在跑游戏 ⇒ 先挡（整槽导入 = **整槽写入**）；
     * ② 槽已经不在（被删 / 改名）⇒ 明说一句，别对着一个不存在的槽写。
     * ★ 用户「整个槽里什么都有」：正因为整槽包最"大"（可含模组 / 地图 / 存档 / 蓝图），
     *   它的判定要**最严**（只认 `settings.bin`），否则一个模组整包就会被当成整槽写入。
     */
    static void importSlotDoc(final Activity a, final String slotName, final BatchIo.Doc doc,
                              final SlotOps.Host h) {
        if (doc == null || doc.uri == null) return;
        Data.Slot s = null;
        for (Data.Slot x : Data.allSlots(a)) {
            if (x != null && slotName != null && slotName.equals(x.name)) {
                s = x;
                break;
            }
        }
        if (s == null) {
            toast(a, Trans.get(a, R.string.slot_page_gone_fmt, slotName));
            return;
        }
        if (blockedByGame(a, s)) return;
        if (blockedByArchive(a, s)) return;
        readZipThenConfirm(a, doc.uri, doc.name, s.name, h);
    }

    /**
     * **dev 口专用**：跳过 SAF 选包，直接从设备上的一个 zip 走到"读包 → 确认框"。
     *
     * ★ 为什么需要它：整槽导入的确认框是**弹窗流程**，而它前面那道 SAF 选择器
     *   **自动化点不了**（本 ROM 的「下载内容」只列应用下载过的文件，见 REF §52.5.1 那一串坑）。
     *   老 dev 口 `dev_zip_import` 只驱动数据层（`stage→inspect→extract`），**验不到弹窗**；
     *   而 2026-10-05（第 104 轮）给那个弹窗加了**三个模式**，模式选择器必须人眼过一遍。
     *   ⇒ 这一口把"选包"换成文件路径，后面的路与界面**逐字相同**
     *   （`readZipThenConfirm` → `confirmZipImport` → `doZipExtract`）。
     *
     * 用法：`--es dev_zip_confirm /path/to/x.zip [--es dev_zip_slot <槽>]`
     */
    static void devReadZip(final Activity a, final File zip, final String slotArg, final SlotOps.Host h) {
        if (zip == null || !zip.isFile()) {
            toast(a, Trans.get(a, R.string.zip_import_failed) + "：" + zip);
            return;
        }
        final String slot = (slotArg == null || slotArg.trim().isEmpty())
                ? Data.currentSlot(a) : slotArg.trim();
        readZipThenConfirm(a, Uri.fromFile(zip), zip.getName(), slot, h);
    }

    /**
     * 读包 → 弹确认框。**这一步只能读**，任何写操作都要等用户在确认框里点下去。
     *
     * ★ 为什么先把包拷到内部临时文件（{@link SlotZip#stage}）：
     *   SAF 给的流通常只能读一次，而"先看清单再解包"必须读两遍（inspect → extract）。
     *   临时文件用完必删（成功、失败、取消三条路都删，见 {@link #dropZipTemp}）。
     */
    private static void readZipThenConfirm(final Activity a, final Uri uri, final String zipName, final String slot, final SlotOps.Host h) {
        final CardStack stack = new CardStack(a);
        stack.replace(Trans.get(a, R.string.zip_read_progress_title),
                Trans.get(a, R.string.zip_read_progress_msg_fmt, zipName));
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null;
                File tmp = null;
                SlotZip.Info inf = null;
                try {
                    tmp = SlotZip.stage(a, uri);
                    inf = SlotZip.inspect(a, tmp);
                    if (inf.empty()) throw new IOException(Trans.get(a, R.string.zip_nothing));
                } catch (Exception e) {
                    err = Util.ioReason(a, e);
                    SlotZip.unstage(tmp);
                    tmp = null;
                    android.util.Log.w("MDTLauncher", "zip inspect failed: " + err, e);
                }
                final String fe = err;
                final File ftmp = tmp;
                final SlotZip.Info finf = inf;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fe != null) {
                            stack.replace(Trans.get(a, R.string.zip_read_failed), fe, closeBtn(a, stack));
                            return;
                        }
                        // ★ 下面弹的是 inline 确认框 ⇒ 实例死了必须停，并**把临时包清掉**
                        //   （`dropZipTemp` 用的是那两个 static 字段，此处还没写进去 ⇒ 直接清 ftmp）。
                        if (Util.dead(a)) {
                            SlotZip.unstage(ftmp);
                            return;
                        }
                        sZipTmp = ftmp;
                        sZipInfo = finf;
                        confirmZipImport(stack, a, slot, finf, h);
                    }
                });
            }
        }, "zip-read").start();
    }

    /**
     * 解包前的确认框：**把包里有什么摊开给用户看**，再让他选"怎么放进去"。
     *
     * ★ 2026-10-05（第 104 轮）：原来的「先清空」复选框换成了**三个模式**
     *   （更新 / 补齐 / 覆盖）—— 用户要的不只是"要不要清空"，
     *   还有"两边的同名文件谁说了算"（补齐就是为此存在的）。
     *   判据与清空实现都在 {@link SlotWrite}，与快照恢复**共用一份**。
     */
    private static void confirmZipImport(final Activity a, final String slot, final SlotZip.Info inf, final SlotOps.Host h) {
        confirmZipImport(null, a, slot, inf, h);
    }

    /** 卡片里有栈就顶替当前页（读 zip 的进度页 → 确认页），没有就自己开一张（第 269 轮）。 */
    private static void confirmZipImport(final CardStack parent, final Activity a, final String slot,
                                         final SlotZip.Info inf, final SlotOps.Host h) {
        View form = a.getLayoutInflater().inflate(R.layout.dialog_zip_import, null);
        TextView list = (TextView) form.findViewById(R.id.zip_list);
        TextView warn = (TextView) form.findViewById(R.id.zip_warn);
        final SlotModes modes = SlotModes.bind(a, form);      // 默认「更新」（= 老行为）

        StringBuilder sb = new StringBuilder();
        sb.append(Trans.get(a, R.string.zip_confirm_head_fmt, inf.files,
                inf.sizeKnown ? Util.formatSize(inf.bytes) : Trans.get(a, R.string.zip_size_unknown)));
        if (!inf.tops.isEmpty()) {
            sb.append(Trans.get(a, R.string.zip_confirm_tops_fmt, joinList(inf.tops)));
        }
        if (!inf.strip.isEmpty()) {
            sb.append(Trans.get(a, R.string.zip_confirm_strip_fmt,
                    inf.strip.substring(0, inf.strip.length() - 1)));
        }
        // ★ 第 169 轮：三态收进 `SlotZip.Info.tagRes()`（见那条注释）
        int tagRes = inf.tagRes();
        if (tagRes != 0) sb.append(Trans.get(a, tagRes));
        list.setText(sb.toString());

        StringBuilder wn = new StringBuilder();
        if (inf.showUnknown()) wn.append(Trans.get(a, R.string.zip_warn_unknown));
        if (inf.skipped > 0) {
            if (wn.length() > 0) wn.append("\n\n");
            wn.append(Trans.get(a, R.string.zip_warn_skipped_fmt, inf.skipped));
        }
        if (wn.length() > 0) {
            warn.setText(wn.toString());
            warn.setVisibility(View.VISIBLE);
        }

        // ★ 第 268 轮：确认 → 解包进度 → 结果 都在同一张卡里（原来三个窗口）
        final CardStack[] ref = new CardStack[1];
        ref[0] = CardStack.show(parent, a, Trans.get(a, R.string.zip_confirm_title_fmt, slot),
                CardStack.wrap(a, form),
                new CardStack.Btn(Trans.get(a, R.string.cancel), new Runnable() {
                    @Override public void run() {
                        dropZipTemp();
                        ref[0].dismiss();
                    }
                }),
                new CardStack.Btn(Trans.get(a, R.string.import_btn), new Runnable() {
                    @Override public void run() {
                        // 进度页直接顶替这一页（不关窗）
                        doZipExtract(ref[0], a, slot, modes == null ? SlotWrite.UPDATE : modes.mode(), h);
                    }
                }));
    }

    /** 卡片结果页的「关闭」（唯一实现）。 */
    private static CardStack.Btn closeBtn(final Activity a, final CardStack stack) {
        return new CardStack.Btn(Trans.get(a, R.string.close), new Runnable() {
            @Override public void run() { stack.dismiss(); }
        });
    }

    private static void doZipExtract(final Activity a, final String slot, final int mode, final SlotOps.Host h) {
        doZipExtract(null, a, slot, mode, h);
    }

    /** 卡片版（第 268 轮）：解包进度 → 结果，同一张卡；没有卡片就自己开一张。 */
    private static void doZipExtract(final CardStack card, final Activity a, final String slot,
                                     final int mode, final SlotOps.Host h) {
        final File zip = sZipTmp;
        final SlotZip.Info inf = sZipInfo;
        if (zip == null) {
            if (card != null) card.dismiss();
            toast(a, Trans.get(a, R.string.zip_import_failed));
            return;
        }
        final CardStack stack = (card != null) ? card : new CardStack(a);
        stack.replace(Trans.get(a, R.string.zip_extract_progress_title),
                Trans.get(a, R.string.zip_extract_progress_msg_fmt, slot));
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null;
                SlotZip.Result r = null;
                Backup.Snapshot auto = null;
                try {
                    // ★★ 第 178 轮（杀后台 P1）：**pre-op 与解包现在是同一个入口**
                    //    {@link SlotZip#importSlot} —— dev 口走同一处，不再出现
                    //    "界面导入可撤销、dev 导入不可撤销"。
                    SlotZip.Imported im = SlotZip.importSlot(a, zip, inf, slot, mode);
                    auto = im.preOp;
                    r = im.result;
                } catch (Exception e) {
                    err = Util.ioReason(a, e);
                    android.util.Log.w("MDTLauncher", "zip extract failed: " + err, e);
                }
                SlotZip.unstage(zip);
                final String fe = err;
                final SlotZip.Result fr = r;
                final Backup.Snapshot fauto = auto;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        sZipTmp = null;
                        sZipInfo = null;
                        if (Util.dead(a)) return;
                        if (fe != null) {
                            stack.replace(Trans.get(a, R.string.zip_import_failed), fe, closeBtn(a, stack));
                            h.onSlotChanged();
                            return;
                        }
                        StringBuilder ex = new StringBuilder();
                        if (fr.kept > 0) {
                            ex.append(Trans.get(a, R.string.zip_import_kept_fmt, fr.kept));
                        }
                        if (!fr.wiped.isEmpty()) {
                            ex.append(Trans.get(a, R.string.zip_import_wiped_fmt, joinList(fr.wiped)));
                        }
                        if (fr.skipped > 0) {
                            ex.append(Trans.get(a, R.string.zip_import_skipped_fmt, fr.skipped));
                        }
                        if (fauto != null) {
                            ex.append(Trans.get(a, R.string.slot_autobak_done_fmt, fauto.title()));
                        }
                        stack.replace(Trans.get(a, R.string.zip_import_done),
                                Trans.get(a, R.string.zip_import_ok_fmt, slot, fr.files,
                                        Util.formatSize(fr.bytes), ex.toString()),
                                closeBtn(a, stack));
                        h.onSlotChanged();
                    }
                });
            }
        }, "zip-extract").start();
    }

    /** 用户取消/关窗时把临时包清掉（三条出口都走这里） */
    private static void dropZipTemp() {
        SlotZip.unstage(sZipTmp);
        sZipTmp = null;
        sZipInfo = null;
    }

    private static String joinList(List<String> a) {
        StringBuilder sb = new StringBuilder();
        if (a == null) return "";
        for (int i = 0; i < a.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(a.get(i));
        }
        return sb.toString();
    }

    private static String queryDisplayName(Activity a, Uri uri) {
        try {
            Cursor c = a.getContentResolver().query(uri, null, null, null, null);
            if (c != null) {
                try {
                    int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (i >= 0 && c.moveToFirst()) {
                        String n = c.getString(i);   // ⚠️ 这里是 Cursor 的列索引，不是 R.string —— 不归 Trans 管
                        if (n != null && !n.isEmpty()) return n;
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Throwable ignored) {
        }
        String p = uri.getLastPathSegment();
        return (p == null || p.isEmpty()) ? "imported.msav" : p;
    }

    /**
     * 全类弹窗的唯一入口 —— ★ 2026-10-04 起**在这里挡"已销毁的 Activity"**。
     *
     * 为什么挡在这一层而不是每个调用点：本类的弹窗绝大多数都是**后台任务收尾**时弹的
     * （导出 / 导入 / 解包…几十秒的任务），而"任务跑完时发起它的 Activity 已经被转屏销毁"
     * 会抛 `WindowManager$BadTokenException` **直接闪退**（见 {@link Util#dead}）。
     * 收口在这一处 ⇒ 以后新增的 alert 调用自动受保护，不必记得补判据。
     */
    private static void alert(Activity a, String title, String msg) {
        if (CardStack.leaf(title, msg)) return;
        if (Util.dead(a)) return;
        new AlertDialog.Builder(a)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton(R.string.close, null)
                .show();
    }

    private static void toast(Activity a, String s) {
        Toast.makeText(a, s, Toast.LENGTH_SHORT).show();
    }
}
