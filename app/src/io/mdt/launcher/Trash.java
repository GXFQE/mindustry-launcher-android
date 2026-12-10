package io.mdt.launcher;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * **中转站**（2026-10-05，第 102 轮：地图/模组；同日第二批：存档/整槽）——
 * "挪不删"这件事的**唯一实现与唯一出口**。
 *
 * ── 它原来是什么样（用户 2026-10-05：「这个中转站像是个半成品啊」）────────────────
 *
 * 在此之前，"中转站"只是各个写入方内部的一个约定：
 * 覆盖或删除时把旧件 `renameTo` 进 `&lt;hub&gt;/maps-trash/` / `&lt;hub&gt;/mods-trash/`，
 * 然后**再也没有任何代码读过它们** ——
 * <pre>
 *   · 界面上没有入口，用户看不到里面有什么；
 *   · 没有"恢复"，所以那句「挪进中转站，不会直接删掉」在 App 里是**没有出口的承诺**；
 *   · 没有"清空"，占的空间不计入任何体检数字；
 *   · 文件名里**不带来源槽**（`yyyyMMdd-HHmmss-原名`）⇒ 就算做界面也没法默认放回原槽；
 *   · `stamp()` 只到秒 ⇒ 同一秒内两次同名覆盖会算出同一个路径，而 POSIX 上
 *     `renameTo` 落到已存在文件是**静默替换**（少一份、无痕迹）。
 * </pre>
 *
 * ── 现在它管四类东西 ────────────────────────────────────────────────────
 *
 * <pre>
 *   &lt;hub&gt;/maps-trash/   地图（被同名覆盖 / 被删除）          恢复 → &lt;槽&gt;/maps
 *   &lt;hub&gt;/mods-trash/   模组（被同名覆盖 / 跨槽复制覆盖）    恢复 → &lt;槽&gt;/mods
 *   &lt;hub&gt;/saves-trash/  存档（同名导入覆盖，第二批接上）      恢复 → &lt;槽&gt;/saves
 *   &lt;hub&gt;/slots-trash/  整个槽（删槽，第二批接上）            恢复 → &lt;槽父目录&gt;/slot-&lt;名&gt; + 它的备份
 * </pre>
 * ★ **类型由它所在的目录决定**，不看扩展名 —— 存档与地图是同一个格式（都叫 `.msav`），
 *   猜错就会"放回去放到了错的目录"。
 * ⚠️ **有意不进站的那条**：{@link AutoBackup} 按策略修剪旧快照（`Backup.delete`）——
 *   那是"省空间"的动作，进站等于策略失效、还顺手把站灌满。删槽时它的快照**跟着槽一起进站**
 *   （见 {@link #trashSlot}），所以"手动删快照"这件事本来就不存在入口。
 *
 * ── 本类的分工 ──────────────────────────────────────────────────────────
 *
 * <pre>
 *   纯逻辑（**不碰资源；只在"界面那条路"上碰 Context**）
 *     · 名字编解码（v2 = `戳__槽__原名`，同时**读得懂**旧的 v1 = `戳-原名`）
 *     · 列表 / 占用统计 · 修剪 · 单条彻底删除 · 清空
 *     · 恢复（**验过才放回去**：地图要过 {@link MsavMeta} 的解析器、存档要过 zlib 魔数；
 *       同名先回来问；整槽见 {@link #restoreSlot}）
 *   界面文案
 *     · 全在 {@link TrashText}（本类**一条中文都不写** —— SRC-02 的预算是"只许降"，
 *       新文件加中文会让台账必须跟着改；文案进资源才是 P3 定的方向）
 * </pre>
 *
 * 🔴 **恢复 = 挪回槽里，不是复制**：中转站里那份**离开**中转站（`renameTo`；跨文件系统
 *    才退化成"复制 + 校验 + 删原件"）。任何一步失败都**不许**让原件消失：
 *    · 复制路径只有在**长度校验通过之后**才删源；
 *    · 同名替换时旧的先进中转站，后面搬不动就把它**搬回来**（宁可回到原状）。
 */
public final class Trash {

    /**
     * 中转站普通条目的**出厂默认**保留份数（超出按下标里那个时间戳删最旧）：
     * 它是"能取回"的兜底，不是第二份存档。
     * ★ 第 173 轮起实际值走 {@link Config#trashKeep()}（设置页可改）；这里只留默认值给文档 / 自检。
     */
    public static final int KEEP = Config.DEF_TRASH_KEEP;

    /**
     * **整个槽**的**出厂默认**保留个数（2026-10-05 第二批）。
     *
     * 为什么与上一条分开：一份地图/存档是 KB 级，一个槽可以是**几十 MB**（设备上「冲突演示」槽
     * 就是 78 MB）⇒ 沿用 20 会让"中转站"悄悄占掉一两个 GB。3 个足够"刚删错就回来"，
     * 而且这个数字**写进了删除确认框的文案**（超出会被静默顶掉，不能不说）。
     * ★ 第 173 轮起实际值走 {@link Config#trashKeepSlots()}（设置页可改）。
     */
    public static final int KEEP_SLOTS = Config.DEF_TRASH_KEEP_SLOTS;

    /** 五个中转站目录名（`&lt;hub&gt;/` 下）—— 前四个字面量与旧代码逐字相同，改名会让老用户的东西失联 */
    static final String DIR_MAPS = "maps-trash";
    static final String DIR_MODS = "mods-trash";
    static final String DIR_SAVES = "saves-trash";
    static final String DIR_SLOTS = "slots-trash";
    /** 蓝图（`.msch`，2026-10-05 第 110 轮）—— 新目录，没有历史包袱 */
    static final String DIR_SCHEMS = "schematics-trash";
    /** 插件（整个 `<id>/` 目录，含 APK 与它的数据，第 148 轮）—— 新目录，没有历史包袱 */
    static final String DIR_PLUGINS = "plugins-trash";
    /**
     * 被删掉的**导入版本**（2026-10-25）：每个条目是一个目录，里面是 `base.apk` + 登记 + 名字/槽绑定。
     * ★ 与"整个槽"一样是几十 MB 级 ⇒ 单独一套保留份数（默认同整槽 3 份），别按普通条目算 20。
     */
    static final String DIR_VERSIONS = "versions-trash";
    /** 删掉的补丁（第 357 轮；目录形态，可放回） */
    static final String DIR_PATCHES = "patches-trash";

    /** 槽容器里的两半（整槽进站时把"槽本体"与"它的备份"装在一起，恢复时一起回去） */
    static final String INNER_SLOT = "slot";
    static final String INNER_BACKUPS = "backups";

    /**
     * `<hub>/backups` —— 与 {@link Backup#rootDir} **同一个目录**。
     * ⚠️ 这里只拼路径、**不 import Backup**：{@link Backup#allReferencedShas} 反过来要扫中转站里的
     * 容器（否则整槽进站后，那些快照引用的对象会被 GC 当孤儿删掉，恢复回来就是坏的）
     * ⇒ 两个类互相引用会成环，所以路径常量各留一份、并在两边都写明出处。
     */
    static final String DIR_BACKUPS = "backups";

    /** 名字里的字段分隔符（★ 不是 `-`：槽名与原文件名都可能带 `-`，见 {@link #nameFor}） */
    static final String SEP = "__";

    private Trash() {}

    // ── 位置 ──────────────────────────────────────────────────────────────

    /** 地图的中转站：`&lt;hub&gt;/maps-trash/` */
    public static File mapsDir(Context ctx) {
        return new File(Data.hubDir(ctx), DIR_MAPS);
    }

    /** 模组的中转站：`&lt;hub&gt;/mods-trash/` */
    public static File modsDir(Context ctx) {
        return new File(Data.hubDir(ctx), DIR_MODS);
    }

    /** 存档的中转站：`&lt;hub&gt;/saves-trash/`（同名导入覆盖时旧的那份来这里） */
    public static File savesDir(Context ctx) {
        return new File(Data.hubDir(ctx), DIR_SAVES);
    }

    /** 整槽的中转站：`&lt;hub&gt;/slots-trash/`（每个条目是一个容器：槽本体 + 它的备份） */
    public static File slotsDir(Context ctx) {
        return new File(Data.hubDir(ctx), DIR_SLOTS);
    }

    /** 蓝图的中转站：`&lt;hub&gt;/schematics-trash/`（删蓝图 = 挪进来，同名导入时旧的也来这里） */
    /**
     * 插件那类中转站目录（卸载插件时整台搬进来，第 148 轮）。
     * ⚠️ 它在**外部** hub，而插件住**内部** `app_hub/plugins` ⇒ 搬运动作**必须**走
     * {@link #move}（renameTo 失败 ⇒ 复制 + 校验长度 + 才删源），不许裸 `renameTo`。
     */
    public static File pluginsDir(Context ctx) {
        File d = new File(Data.hubDir(ctx), DIR_PLUGINS);
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    public static File schemsDir(Context ctx) {
        return new File(Data.hubDir(ctx), DIR_SCHEMS);
    }

    /** 删掉的导入版本：`<hub>/versions-trash/`（每项一个目录：APK + 登记 + 名字/槽绑定） */
    public static File versionsDir(Context ctx) {
        File d = new File(Data.hubDir(ctx), DIR_VERSIONS);
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    /** 删掉的**游戏补丁**（第 357 轮）：`<hub>/patches-trash/` */
    public static File patchesDir(Context ctx) {
        File d = new File(Data.hubDir(ctx), DIR_PATCHES);
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    /** 全部中转站目录（清空 / 统计 / 列表要一起看 —— 用户眼里中转站只有一个） */
    public static File[] allDirs(Context ctx) {
        return new File[]{mapsDir(ctx), modsDir(ctx), savesDir(ctx), slotsDir(ctx), schemsDir(ctx),
                pluginsDir(ctx), versionsDir(ctx), patchesDir(ctx)};
    }

    // ── 名字：编码 / 解码 ─────────────────────────────────────────────────

    /** 时间戳：`yyyyMMdd-HHmmss-SSS`（毫秒 —— 见类注释第 5 条，秒级会撞名） */
    public static String stamp() {
        return new java.text.SimpleDateFormat("yyyyMMdd-HHmmss-SSS", java.util.Locale.US)
                .format(new java.util.Date());
    }

    /**
     * 中转站里的落点名字：`&lt;戳&gt;__&lt;来源槽&gt;__&lt;原名&gt;`。
     *
     * ★ 为什么槽名要写进文件名（而不是另写一份索引）：一次性、原子、不会与真正的文件失配。
     * ★ 为什么分隔符是 `__`：槽名和原文件名**都**可能含 `-`（`yyyyMMdd-HHmmss-SSS` 那种戳本身就带），
     *   用 `-` 分词会有歧义（"原名以三位数字加横线开头"就会被解析错，且**恢复时落到错的文件名上**）。
     *   `__` 只需要保证**槽名那一格**不含它 —— 见 {@link #labelOf}。
     */
    public static String nameFor(String slot, String origName) {
        String s = labelOf(slot);
        String n = origName == null ? "" : origName;
        return stamp() + SEP + s + SEP + n;
    }

    /** 槽名 ⇒ 合法且不含分隔符的标签（认不出就没有标签 —— 界面据此说"来源不清楚"，**不猜**）。
     *  ⚠️ 空标签会让名字里出现连续两个分隔符（`戳____原名`），解析回来仍是空串，这是有意的。 */
    static String labelOf(String slot) {
        String s = slot == null ? "" : slot.trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '/' || c == '\\' || c == ':' || c == '*' || c == '?'
                    || c == '"' || c == '<' || c == '>' || c == '|') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        return sb.toString().replace(SEP, "_").trim();
    }

    /**
     * 从"槽里的某个目录"反推槽名（写中转站名字时用）。
     *
     * 传 `…/slot-&lt;名&gt;/maps` 得到 `&lt;名&gt;`；传 `…/files/maps` 得到 `files`
     * （远古包模式本体借住 `files/`，那时槽名与目录名本来就对不上，如实写 `files` 更有用）。
     * 拿不准就退回父目录名 —— **宁可写个近似的标签，也不要写空**（空 = 界面上"来源不清楚"）。
     */
    public static String slotLabel(File dirInsideSlot) {
        File slotDir = dirInsideSlot == null ? null : dirInsideSlot.getParentFile();
        if (slotDir == null) return "";
        String n = slotDir.getName();
        if (n.startsWith(Paths.SLOT_PREFIX)) return n.substring(Paths.SLOT_PREFIX.length());
        return n;
    }

    /** 戳的两个形态（v2 带毫秒 / v1 只到秒）—— v1 必须**一直读得懂**：老用户的中转站里就是它 */
    private static final java.util.regex.Pattern STAMP_MS =
            java.util.regex.Pattern.compile("^\\d{8}-\\d{6}-\\d{3}$");
    private static final java.util.regex.Pattern STAMP_SEC =
            java.util.regex.Pattern.compile("^(\\d{8}-\\d{6})-(.+)$");

    static long parseStamp(String s) {
        if (s == null || s.isEmpty()) return 0;
        String[] pats = {"yyyyMMdd-HHmmss-SSS", "yyyyMMdd-HHmmss"};
        for (String p : pats) {
            try {
                java.text.SimpleDateFormat f =
                        new java.text.SimpleDateFormat(p, java.util.Locale.US);
                f.setLenient(false);
                java.util.Date d = f.parse(s);
                if (d != null) return d.getTime();
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    // ── 条目 ──────────────────────────────────────────────────────────────

    /** 认得出是什么：地图 / 模组 / 存档 / 整个槽 / 蓝图 / 其它（其它**不能恢复** —— 没有地方放回去） */
    /**
     * 中转站里的种类。
     *
     * <p>★ 第 357 轮：加 `PATCH`（游戏补丁）—— 补丁删除原来**直接删**（唯一一个不进中转站的
     *   破坏性操作），用户问「游戏补丁中转站保留个数按照哪个算的啊」时才发现这个不一致。
     */
    public enum Kind { MAP, MOD, SAVE, SLOT, SCHEM, PLUGIN, VERSION, PATCH, OTHER }

    /** 中转站里的一项 */
    public static final class Item {
        /** 中转站里那份的路径 */
        public File path;
        public Kind kind = Kind.OTHER;
        /** 来源槽（旧格式认不出来 ⇒ 空串 = 界面上"来源不清楚"） */
        public String slot = "";
        /** 原文件名（剥掉戳与槽；旧格式剥掉戳） */
        public String name = "";
        /** 挪进来的时间（毫秒；认不出戳 = 0） */
        public long stamp;
        public long bytes;
        public int files;
        /** 目录形态（模组可以是目录） */
        public boolean dirForm;
        /** 名字认得出来（v1/v2）；认不出也照样列出来，只是没有来源与时间 */
        public boolean parsed;

        /** 列表排序用：认不出戳就退回文件的修改时间，别把"新挪进来的"排到最后 */
        long sortKey() {
            return stamp > 0 ? stamp : (path == null ? 0 : path.lastModified());
        }
    }

    /**
     * 这一项是什么 —— **由它所在的目录决定**，不是看扩展名。
     *
     * 🔴 为什么不能再按扩展名判（2026-10-05 第二批）：**存档也是 `.msav`**（同一个格式），
     *   于是 `maps-trash/我的图.msav` 与 `saves-trash/我的存档.msav` 光看名字分不开 ——
     *   猜错的后果是"放回去放到了错的目录"（图跑进存档列表、存档跑进地图列表）。
     *   ⇒ 目录就是类型（我们自己写的目录名，稳定可靠）；不认识的目录才退回按名字猜。
     */
    static Kind kindIn(File parentDir, String name, boolean dirForm) {
        String p = parentDir == null ? "" : parentDir.getName();
        if (DIR_MAPS.equals(p)) return Kind.MAP;
        if (DIR_MODS.equals(p)) return Kind.MOD;
        if (DIR_SAVES.equals(p)) return Kind.SAVE;
        if (DIR_SLOTS.equals(p)) return Kind.SLOT;
        if (DIR_SCHEMS.equals(p)) return Kind.SCHEM;
        if (DIR_PLUGINS.equals(p)) return Kind.PLUGIN;   // 插件整包（第 148 轮 C1-b：可一键放回）
        if (DIR_VERSIONS.equals(p)) return Kind.VERSION;  // 删掉的导入版本（目录形态，可放回）
        if (DIR_PATCHES.equals(p)) return Kind.PATCH;     // 删掉的补丁（第 357 轮）
        if (dirForm) return Kind.MOD;                     // 手工丢进来的目录：多半是目录形态的模组
        String n = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        if (n.endsWith(".msav")) return Kind.MAP;
        if (n.endsWith(".msch")) return Kind.SCHEM;        // ★ 蓝图：与地图/存档不是同一种（别猜成 MAP）
        if (n.endsWith(".jar") || n.endsWith(".zip")) return Kind.MOD;
        return Kind.OTHER;
    }

    /** 普通条目当前保留份数（设置页可改；默认 20）。 */
    public static int keep() {
        return Config.get().trashKeep();
    }

    /** 整个槽当前保留份数（设置页可改；默认 3）。 */
    public static int keepSlots() {
        return Config.get().trashKeepSlots();
    }

    /**
     * 当前保留天数（设置页可改；默认 30）。
     *
     * <p>★ 第 454 轮抽出来：{@link #pruneIn} 与中转站页脚的说明必须读**同一个值** ——
     *   页脚写着"超过 30 天"而实际按别的天数清，就是拿默认值当事实说。</p>
     */
    public static int keepDays() {
        return Config.get().trashKeepDays();
    }

    /** 这一类留几份（只有"整个槽"另有一套 —— 见 {@link #keepSlots()}）。 */
    public static int keepFor(Kind k) {
        // 整槽 / 整个版本 / 补丁都是几十 MB 级 ⇒ 共用"整槽"那套份数（默认 3）
        // ★ 第 357 轮起补丁也进中转站（用户问的就是"补丁保留几个"）⇒ 归这一档
        return (k == Kind.SLOT || k == Kind.VERSION || k == Kind.PATCH) ? keepSlots() : keep();
    }

    /**
     * 版本条目里还带着 `base.apk` 吗（第 454 轮）。
     *
     * <p>「删版本」是把**整个目录**挪进 `versions-trash/`，正常时里面有 `base.apk` + 登记 + 状态；
     * 只剩登记、APK 已经不在的条目（删版本那条路在 CAS 收走原包后重建失败的旧账）放不回去 ——
     * 界面必须说「原件缺失」，不能给一个按下去只会报错的「放回去」。</p>
     */
    public static boolean versionHasApk(Item it) {
        return it != null && it.kind == Kind.VERSION && it.path != null
                && new File(it.path, Importer.V_APK).isFile();
    }

    /**
     * 这一项还有没有地方放回去。
     *
     * <p>判据收在一处（第 454 轮）：`Kind.OTHER` 没有落点；只剩登记的版本没有原件；
     * 其余（地图 / 存档 / 蓝图 / 模组 / 整槽 / 插件 / 补丁 / 正常版本）都有。
     * 界面用它决定「放回去」出不出现，批量放回也用它分流 —— 两处各判一次迟早漂。</p>
     */
    public static boolean canRestore(Item it) {
        if (it == null || it.kind == Kind.OTHER) return false;
        if (it.kind == Kind.VERSION) return versionHasApk(it);
        return true;
    }

    /**
     * 批量放回时，这一项能不能「各自回原处」（第 454 轮）。
     *
     * <p>与 {@link #canRestore} 的差别：单份放回会**问用户放到哪个槽**，所以来源槽认不出也能放；
     * 批量是"各自回原处"，来源不明的只能先挑出来、如实报给用户，**不猜**。
     * 内容类还要求来源槽**现在还在**（槽被删了就没有落点）。</p>
     */
    public static boolean restorableInPlace(Context ctx, Item it) {
        if (!canRestore(it)) return false;
        if (it.kind == Kind.MAP || it.kind == Kind.MOD
                || it.kind == Kind.SAVE || it.kind == Kind.SCHEM) {
            if (it.slot == null || it.slot.trim().isEmpty()) return false;
            File dir = Data.dirOf(ctx, it.slot);
            return dir != null && dir.isDirectory();
        }
        return true;
    }

    /**
     * 按**目录自己的类型**修剪（`maps-trash` 用普通份数、`slots-trash` 用整槽份数）。
     *
     * <p>第 426 轮起同时应用**保留天数**（{@link Config#trashKeepDays()}，默认 30）——
     * 13 处写入路径都走这里，所以设置一改下一次挪东西进去就生效。
     */
    public static int pruneIn(File dir) {
        return prune(dir, keepFor(kindIn(dir, "", false)), keepDays());
    }

    /**
     * 全部 8 个目录按"数量 + 时间"修剪一遍（第 426 轮）。
     *
     * <p>★ 为什么不能只靠写入路径：用户半年不往中转站挪东西，30 天前那一屋子旧副本
     * 就永远不会过期。这一份给 {@link StorageGuard} 的每小时巡检用。
     *
     * @return 这次一共删了几份
     */
    public static int trimAll(Context ctx) {
        int n = 0;
        for (File d : allDirs(ctx)) {
            try {
                n += pruneIn(d);
            } catch (Throwable t) {
                android.util.Log.w("MDTLauncher", "trash trim failed: " + d.getName(), t);
            }
        }
        return n;
    }

    /** 解析一项（**永远返回一个 Item**：认不出名字也照样能列出来、能彻底删除） */
    public static Item parse(File f) {
        return parse(f, true);
    }

    /**
     * 同上，但**不递归量体积 / 数文件**（v39 评审 M11）。
     *
     * <p>为什么要有它：`parse` 对目录形态的条目会走 `Data.sizeTree` + `Data.countTree`，
     * `slots-trash` / `versions-trash` 里一项可能就是几十 MB / 上千文件。插件接口
     * `trash()` 在 UI 线程被调用时会因此卡住；插件要的是"有哪些东西"，体积不是必需的。
     * 宿主的「中转站」页面仍走 `parse`（那里真的要显示体积）。
     */
    public static Item parseLite(File f) {
        return parse(f, false);
    }

    private static Item parse(File f, boolean withSize) {
        Item it = new Item();
        it.path = f;
        String raw = f == null ? "" : f.getName();
        it.name = raw;
        it.dirForm = f != null && f.isDirectory();
        if (withSize) {
            it.bytes = f == null ? 0 : (it.dirForm ? Data.sizeTree(f) : f.length());
            it.files = f == null ? 0 : (it.dirForm ? Data.countTree(f) : 1);
        } else {
            it.bytes = f == null || it.dirForm ? 0 : f.length();
            it.files = f == null ? 0 : (it.dirForm ? 0 : 1);
        }
        String[] p = raw.split(SEP, 3);
        if (p.length == 3 && STAMP_MS.matcher(p[0]).matches()) {
            it.stamp = parseStamp(p[0]);
            it.slot = p[1];
            it.name = p[2];
            it.parsed = it.stamp > 0;
        } else {
            java.util.regex.Matcher m = STAMP_SEC.matcher(raw);
            if (m.matches()) {
                it.stamp = parseStamp(m.group(1));
                it.name = m.group(2);
                it.parsed = it.stamp > 0;
            }
        }
        it.kind = kindIn(f == null ? null : f.getParentFile(), it.name, it.dirForm);
        return it;
    }

    private static final Comparator<Item> BY_TIME_DESC = new Comparator<Item>() {
        @Override public int compare(Item a, Item b) {
            long x = a.sortKey(), y = b.sortKey();
            if (x != y) return x > y ? -1 : 1;
            return b.path.getName().compareTo(a.path.getName());
        }
    };
    private static final Comparator<Item> BY_TIME_ASC = new Comparator<Item>() {
        @Override public int compare(Item a, Item b) {
            long x = a.sortKey(), y = b.sortKey();
            if (x != y) return x < y ? -1 : 1;
            return a.path.getName().compareTo(b.path.getName());
        }
    };
    /** 名字升序（不吃大小写；并列时按完整文件名 —— 与 `ListQuery` 的兜底同一口径）。 */
    private static final Comparator<Item> BY_NAME_ASC = new Comparator<Item>() {
        @Override public int compare(Item a, Item b) {
            String x = a.name == null ? "" : a.name;
            String y = b.name == null ? "" : b.name;
            int c = x.compareToIgnoreCase(y);
            if (c != 0) return c;
            return a.path.getName().compareTo(b.path.getName());
        }
    };
    /** 体积大 → 小（并列时名字升序，别让"一样大"的几项每次都换位置）。 */
    private static final Comparator<Item> BY_SIZE_DESC = new Comparator<Item>() {
        @Override public int compare(Item a, Item b) {
            if (a.bytes != b.bytes) return a.bytes > b.bytes ? -1 : 1;
            return BY_NAME_ASC.compare(a, b);
        }
    };

    /** 中转站列表的排序方式（**纯显示层**：只影响 {@link #sorted}，不动盘上任何东西）。 */
    public static final int SORT_TIME = 0;   // 挪进来的时间，新 → 旧（默认，与原来的行为一致）
    public static final int SORT_NAME = 1;   // 名字升序
    public static final int SORT_SIZE = 2;   // 体积，大 → 小

    /**
     * 按用户选的排序方式重排（★ 返回**新表**，入参一个字节都不动）。
     *
     * <p>★ 2026-11-23（第 418 轮，用户「中转站缺排序」）：原来顺序写死在
     * {@link #listAll} 里（时间倒序），用户没有任何可选。三档与地图 / 蓝图 / 存档三页同名同序
     * （名称 / 大小），"时间"这一档只有中转站有（别的页没有"挪进来的时间"这个概念）。
     */
    public static List<Item> sorted(List<Item> in, int sort) {
        List<Item> out = new ArrayList<>(in == null ? Collections.<Item>emptyList() : in);
        Comparator<Item> cmp = sort == SORT_NAME ? BY_NAME_ASC
                : sort == SORT_SIZE ? BY_SIZE_DESC : BY_TIME_DESC;
        Collections.sort(out, cmp);
        return out;
    }

    /** 某个中转站目录里的一项项（★ 跳过 `.nomedia` / `.part` 这类非用户数据，口径与备份一致） */
    public static List<Item> list(File dir) {
        return list(dir, true);
    }

    /** 同 {@link #list}，但**不递归量体积 / 数文件**（插件只读快照用；见 {@link #parseLite}）。 */
    public static List<Item> listLite(File dir) {
        return list(dir, false);
    }

    private static List<Item> list(File dir, boolean withSize) {
        List<Item> out = new ArrayList<>();
        File[] fs = dir == null ? null : dir.listFiles();
        if (fs == null) return out;
        for (File f : fs) {
            if (Data.contentSkipped(f)) continue;
            out.add(withSize ? parse(f) : parseLite(f));
        }
        Collections.sort(out, BY_TIME_DESC);
        return out;
    }

    /** 两个目录合起来（新的在前）—— 用户眼里的"中转站"只有一个 */
    public static List<Item> listAll(Context ctx) {
        List<Item> out = new ArrayList<>();
        for (File d : allDirs(ctx)) out.addAll(list(d));
        Collections.sort(out, BY_TIME_DESC);
        return out;
    }

    /** 两个目录合起来占多少字节（中转站此前**不参与任何体检数字**） */
    public static long totalBytes(Context ctx) {
        long n = 0;
        for (File d : allDirs(ctx)) n += Data.sizeTree(d);
        return n;
    }

    // ── 修剪 ──────────────────────────────────────────────────────────────

    /**
     * 只保留最近 `keep` 项（**唯一实现** —— {@link MapFiles} / {@link Mods} 原来各有一份逐字相同的复制品）。
     *
     * <p>第 426 轮起多了**时间**这道判据（用户：「中转站按照数量+时间」）：超过
     * {@code Config.trashKeepDays()} 天的从最旧删。这个两参版本保持"只看份数"的旧语义
     * （{@code days = 0}），给自检与需要精确控制的调用方用；生产路径走 {@link #pruneIn}。
     *
     * ★ 排序用解析出来的时间戳（而不是文件名字典序）：v1/v2 两种名字混在一个目录里时，
     *   字典序在同一秒内会把它们交错，而"删最旧的"必须按**真实时间**。
     */
    public static int prune(File dir, int keep) {
        return prune(dir, keep, 0);
    }

    /**
     * 数量 + 时间两道闸（时间闸 `days <= 0` = 不按时间删）。
     *
     * <p>🔴 **时间闸永远留最新 1 份**：用户把份数调到 1 时，刚挪进来的那份不能因为
     * "戳比现在还早"就被清掉 —— 中转站的意义就是"刚删掉的东西还找得回来"。
     */
    public static int prune(File dir, int keep, int days) {
        List<Item> all = list(dir);
        if (all.isEmpty()) return 0;
        Collections.sort(all, BY_TIME_ASC);
        boolean[] dead = new boolean[all.size()];
        // ① 时间闸：升序扫到"第一份没超期"就停（后面的只会更新）
        if (days > 0) {
            long cut = System.currentTimeMillis() - days * 24L * 60L * 60L * 1000L;
            for (int i = 0; i < all.size() - 1; i++) {   // 最后一份（最新）不因时间删
                if (all.get(i).sortKey() >= cut) break;
                dead[i] = true;
            }
        }
        // ② 份数闸：只从"还活着"的里标记最旧的
        int alive = 0;
        for (boolean d : dead) if (!d) alive++;
        for (int i = 0; i < all.size() && alive > keep; i++) {
            if (dead[i]) continue;
            dead[i] = true;
            alive--;
        }
        // ③ 两道闸的结果合起来**只在这一处**删（写门禁冻结的是删除面，别为多一道闸多一处 deleteTree）
        int removed = 0;
        for (int i = 0; i < all.size(); i++) {
            if (dead[i] && Data.deleteTree(all.get(i).path)) removed++;
        }
        return removed;
    }

    // ── 结果 ──────────────────────────────────────────────────────────────

    /**
     * 操作结果。`error` 是**给维护者看的 ASCII 原文**（报告 / 自检），用户看到的是
     * {@link TrashText#reason} 按 {@link #errCode} 取的那句话 —— 与 {@link Mods.PackResult} 同一套分工。
     */
    public static final class Result {
        /** 没有错 */
        public static final int T_NONE = 0;
        /** 那一份已经不在中转站里了（或不在这个目录下）；s1 = 路径 */
        public static final int T_NOT_IN_TRASH = 1;
        /** 目标槽不存在 */
        public static final int T_NO_TARGET = 2;
        /** 目标槽里已有同名；s1 = 文件名（**界面据此弹"替换吗"**，不许读文案，SRC-01） */
        public static final int T_NAME_TAKEN = 3;
        /** 地图文件游戏已经读不出来了（**恢复前必须过解析器**）；s1 = 文件名 */
        public static final int T_NOT_MAP = 4;
        /** 挪不开槽里原有的那份（什么都没改）；s1 = 文件名 */
        public static final int T_STASH_FAILED = 5;
        /** 放不回去（原件仍在中转站里）；s1 = 文件名 */
        public static final int T_MOVE_FAILED = 6;
        /** 游戏在跑 */
        public static final int T_GAME_RUNNING = 7;
        /** 既不是地图也不是模组（没有地方放回去）；s1 = 文件名 */
        public static final int T_NO_KIND = 8;
        /** 建不了目标目录；s1 = 目录 */
        public static final int T_MKDIR = 9;
        /** 删不掉（文件被占用之类）；s1 = 文件名 */
        public static final int T_DELETE_FAILED = 10;
        /** 要动的那个槽**正被游戏用着**（当前槽不能删、也不能被"替换"）；s1 = 槽名 */
        public static final int T_CURRENT_SLOT = 11;
        /** 槽名不合法（空、保留名、带路径符号…）；s1 = 用户填的原文 */
        public static final int T_BAD_NAME = 12;
        /**
         * 蓝图放不回去（`Msch` 读不出来）。s1 = 文件名。
         *
         * ★ 与地图那条（T_NOT_MAP）**分开**：文案不一样（"这份蓝图读不出来" vs "地图或存档读不出来"），
         *   混用会让用户以为中转站里躺着一张地图。
         */
        public static final int T_NOT_SCHEM = 13;
        /**
         * 那个槽还有**启动项落着**（`Versions.rowsInSlot` > 0）；`errS1` = 槽名，`count` = 行数。
         *
         * <p>2026-11-20（第 409 轮，用户定）：删槽的最大问题是**跟着的实例**，不是"当前槽"。
         * 以前删槽会把那些行的主分配悄悄回落默认槽 / 附加行整行消失 —— 用户看不到"我的启动项没了"。
         * 现在先拦下来，让用户自己把启动项删掉或换绑（消息里给行数）。
         */
        public static final int T_IN_USE = 14;
        /** 那是**默认槽**（设置页那一项；没设置时 = `default`）：删了所有没分配槽的启动项就没去处。s1 = 槽名 */
        public static final int T_DEFAULT_SLOT = 15;

        /** **所有**错误码（自检**遍历**它：`TrashText.reason` 的 switch 有 default 兜底，
         *  漏映射**不崩**、界面上只是静默退化成"原因不明" ⇒ 只有遍历才抓得住） */
        public static final int[] ALL_CODES = {
                T_NOT_IN_TRASH, T_NO_TARGET, T_NAME_TAKEN, T_NOT_MAP, T_STASH_FAILED,
                T_MOVE_FAILED, T_GAME_RUNNING, T_NO_KIND, T_MKDIR, T_DELETE_FAILED,
                T_CURRENT_SLOT, T_BAD_NAME, T_NOT_SCHEM, T_IN_USE, T_DEFAULT_SLOT,
        };

        public boolean ok;
        public int errCode = T_NONE;
        /** 码带的**中性参数**（文件名 / 目录名 —— 中性参数可以进第一层，异常原文不行） */
        public String errS1;
        /** 失败原因原文（**ASCII，给报告与自检看**；⚠️ 别直接显示给用户） */
        public String error;
        /** 目标已被占：界面据此弹"替换 / 取消"（★ 判据字段，不许看 {@link #error} 的字面内容） */
        public boolean nameTaken;
        public File dest;
        public int count;
        public long bytes;

        Result fail(int code, String ascii, String s1) {
            errCode = code;
            errS1 = s1;
            error = ascii;
            return this;
        }
    }

    /** 造一个"只带错误码"的结果：**给自检遍历所有码用** */
    static Result withCode(int code, String s1) {
        return new Result().fail(code, "code " + code, s1);
    }

    /** 造一个失败结果（同包给 {@link Importer} 的"删版本 / 放回版本"用） */
    static Result fail(int code, String ascii, String s1) {
        return new Result().fail(code, ascii, s1);
    }

    // ── 单条彻底删除 / 清空 ───────────────────────────────────────────────

    /**
     * 彻底删掉中转站里的一项（**不可逆** —— 只由界面的二次确认调用）。
     *
     * 🔴 安全判据：它必须是 `trashDir` 的**直接子项**。少了这条，一个传错路径的调用
     *   就能删掉中转站外面的东西，而且**没有症状**（与 {@link MapFiles#deleteToTrash} 同一条纪律）。
     */
    public static Result remove(File path, File trashDir) {
        Result r = new Result();
        if (path == null || !path.exists()) {
            return r.fail(Result.T_NOT_IN_TRASH, "gone: " + path, String.valueOf(path));
        }
        if (!isDirectChild(path, trashDir)) {
            return r.fail(Result.T_NOT_IN_TRASH, "not a direct child: " + path, path.getName());
        }
        r.bytes = path.isDirectory() ? Data.sizeTree(path) : path.length();
        r.count = path.isDirectory() ? Data.countTree(path) : 1;
        if (!Data.deleteTree(path)) {
            return r.fail(Result.T_DELETE_FAILED, "delete failed: " + path, path.getName());
        }
        pruneIn(trashDir);
        r.ok = true;
        return r;
    }

    /** 清空（可以一次给四个目录）；返回删掉的份数与释放的字节 */
    public static Result empty(File... dirs) {
        Result r = new Result();
        if (dirs != null) {
            for (File d : dirs) {
                for (Item it : list(d)) {          // 先列出来：删完就算不出份数与体积了
                    r.count++;
                    r.bytes += it.bytes;
                    if (!Data.deleteTree(it.path)) {
                        r.errCode = Result.T_DELETE_FAILED;
                        r.error = "delete failed: " + it.path;
                        r.errS1 = it.path.getName();
                    }
                }
            }
        }
        r.ok = r.errCode == Result.T_NONE;
        return r;
    }

    // ── 恢复 ──────────────────────────────────────────────────────────────

    /**
     * 把中转站里的一份**放回** `targetDir`（纯逻辑，不碰 Context —— 自检直接喂它）。
     *
     * 顺序（每一步失败都**不留半成品**）：
     * <pre>
     *   ① 安全判据：itemPath 必须是 trashDir 的直接子项；
     *   ② 认得出是什么吗（OTHER ⇒ 拒绝：没有地方放回去）；
     *   ③ 地图：**必须过 `MsavMeta.read(f, true)`**（与导入同一把尺子，不是看扩展名）；
     *   ④ 同名：`overwrite=false` ⇒ 只回一个 `nameTaken`，界面去问用户；
     *      `overwrite=true` ⇒ 旧的先挪进中转站（**再进一次中转站，不是删掉**）；
     *   ⑤ 就位：`renameTo`，跨文件系统退化成"复制 + 校验 + 删原件"；
     *      失败 ⇒ 把 ④ 挪走的那份**搬回来**，并且**原件仍留在中转站**。
     * </pre>
     *
     * @param overwrite true ⇒ 同名时替换（旧的进中转站）
     * @param trashDir  同名替换时旧件挪去哪（**必须是这一份所在的那个中转站目录**）
     */
    public static Result restore(File itemPath, File targetDir, boolean overwrite, File trashDir) {
        Result r = new Result();
        if (itemPath == null || !itemPath.exists()) {
            return r.fail(Result.T_NOT_IN_TRASH, "gone: " + itemPath, String.valueOf(itemPath));
        }
        if (!isDirectChild(itemPath, trashDir)) {
            return r.fail(Result.T_NOT_IN_TRASH, "not a direct child: " + itemPath, itemPath.getName());
        }
        Item it = parse(itemPath);
        if (it.kind == Kind.OTHER) {
            return r.fail(Result.T_NO_KIND, "unknown kind: " + it.name, it.name);
        }
        if (it.kind == Kind.SLOT) {
            // 整槽不走这条路（它要动两处：槽本体 + 它的备份）—— 见 restoreSlot
            return r.fail(Result.T_NO_KIND, "slot item needs restoreSlot: " + it.name, it.name);
        }
        if (targetDir == null) {
            return r.fail(Result.T_NO_TARGET, "no target dir", null);
        }
        if (it.kind == Kind.MAP && !MsavMeta.read(itemPath, true).ok) {
            return r.fail(Result.T_NOT_MAP, "map unreadable: " + itemPath, it.name);
        }
        // ★ 存档与地图**同一个格式**（都是 zlib + MSAV），但验收纪律不同：
        //   地图走完整解析器（导入那条路一直是这么做的），存档按**导入时的尺子**只判 zlib 魔数
        //   （`Msav.stage` 判的就是它）—— 几十 MB 的存档没必要为了"放回去"整份解压一遍。
        if (it.kind == Kind.SAVE && !Util.isZlib(itemPath)) {
            return r.fail(Result.T_NOT_MAP, "save not zlib: " + itemPath, it.name);
        }
        // ★ 蓝图的尺子 = **我们自己的解析器**（`Msch`）—— 与导入那条路**同一把**
        //   （存档那条刻意宽松到只判 zlib，是因为几十 MB；蓝图是 KB 级，没必要省这一步）。
        if (it.kind == Kind.SCHEM && !Msch.read(itemPath).ok) {
            return r.fail(Result.T_NOT_SCHEM, "blueprint unreadable: " + itemPath, it.name);
        }
        if (!targetDir.isDirectory() && !targetDir.mkdirs() && !targetDir.isDirectory()) {
            return r.fail(Result.T_MKDIR, "mkdir failed: " + targetDir, targetDir.getAbsolutePath());
        }
        File dest = new File(targetDir, it.name);
        File stash = null;
        if (dest.exists()) {
            if (!overwrite) {
                // ★ 回来问一声：这一趟**什么都没动**
                r.nameTaken = true;
                return r.fail(Result.T_NAME_TAKEN, "target exists: " + dest, it.name);
            }
            if (!trashDir.isDirectory() && !trashDir.mkdirs() && !trashDir.isDirectory()) {
                return r.fail(Result.T_STASH_FAILED, "trash unusable: " + trashDir,
                        dest.getName());
            }
            stash = new File(trashDir, nameFor(slotLabel(targetDir), dest.getName()));
            if (!move(dest, stash)) {
                return r.fail(Result.T_STASH_FAILED, "could not stash: " + dest, dest.getName());
            }
        }
        if (!move(itemPath, dest)) {
            if (stash != null) move(stash, dest);      // 回滚：宁可回到原状
            return r.fail(Result.T_MOVE_FAILED, "could not restore: " + itemPath, it.name);
        }
        pruneIn(trashDir);
        r.ok = true;
        r.dest = dest;
        r.bytes = it.bytes;
        r.count = it.files;
        return r;
    }

    // ── 整个槽：进站（容器）/ 出站 ────────────────────────────────────────

    /**
     * 删槽前的**只读预检** —— 与 {@link #trashSlot} 用**同一份判据**（界面在弹确认框之前问一次，
     * 免得用户先读完"这些文件会挪走"再吃一个失败提示）。
     *
     * <p>通过时返回 `ok=true`（`errCode` 仍是 T_NONE，**别**拿它当"有错"）；失败时码与
     * trashSlot 完全一致，`TrashText.reason` 直接能用。
     */
    public static Result checkSlotRemovable(Context ctx, String slotName) {
        Result r = new Result();
        String name = slotName == null ? "" : slotName.trim();
        if (name.isEmpty()) {
            return r.fail(Result.T_NO_TARGET, "empty slot name", null);
        }
        // 默认槽：没分配槽的启动项都落在它上面（设置页「默认槽」；没设置时 = Data.SLOT_DEFAULT）
        String def = Config.get().defaultSlot();
        if (def == null || def.isEmpty()) def = Data.SLOT_DEFAULT;
        if (name.equals(def)) {
            return r.fail(Result.T_DEFAULT_SLOT, "default slot: " + name, name);
        }
        // 2026-11-12（第 359 轮）：按**运行实例**判（多开前置；见 WriteGate）
        if (WriteGate.blockedSlot(ctx, name)) {
            return r.fail(Result.T_GAME_RUNNING, "slot instance running: " + name, name);
        }
        // ★ 还有启动项落着 ⇒ 拒绝（用户 2026-11-20：「最大的问题在于跟着的实例」）。
        //   判据用 Versions.slotFor（含"没绑定 ⇒ 落默认槽"的那一片），别用显式绑定数。
        int rows = Versions.rowsInSlot(ctx, name);
        if (rows > 0) {
            r.count = rows;
            return r.fail(Result.T_IN_USE, "slot still has " + rows + " row(s)", name);
        }
        r.ok = true;
        return r;
    }

    /**
     * **把一个槽整个挪进中转站**（2026-10-05 第二批，把"删槽 = 硬删"这条也接上）。
     *
     * 容器布局（一个条目 = 这个槽的全部）：
     * <pre>
     *   &lt;hub&gt;/slots-trash/&lt;戳&gt;__&lt;槽名&gt;__&lt;槽名&gt;/
     *       ├ slot/                  ← 原来是 &lt;槽父目录&gt;/slot-&lt;槽名&gt;
     *       └ backups/&lt;槽名&gt;/&lt;快照&gt;/  ← 原来是 &lt;hub&gt;/backups/&lt;槽名&gt;/&lt;快照&gt;（没有就不建）
     * </pre>
     * 🔴 `backups/` 下**还要再套一层槽名**（不是直接把 `&lt;hub&gt;/backups/&lt;槽名&gt;` 改名叫 `backups`）：
     *   这样容器里的 `backups/` 本身就是一个"备份根"，与 {@link Backup#allReferencedShas} 扫
     *   `&lt;根&gt;/&lt;槽&gt;/&lt;快照&gt;/manifest` 的层级**逐层对齐** —— 层级差一层，那个方法就会
     *   一个 manifest 都扫不到，而症状是"整槽恢复回来快照是坏的"（自检 ㊴② 就是拿这个抓出来的）。
     * ★ 为什么备份要跟着走：槽与它的快照是**一件事**。只把槽留下一半，恢复回来会发现
     *   快照全没了（而那时用户已经以为"删掉的东西都能找回来"）—— 那就是静默丢数据。
     * ★ 为什么两步里任何一步失败都要**回滚**：宁可回到"什么都没发生"，
     *   也不要留一个"槽没了但备份还在（或反过来）"的中间态。
     * 🔴 调用方（UI）在整槽被**彻底删除**之后要 `Backup.scheduleGc()`：
     *   那些快照引用的对象池对象到那时才真的没人引用（`Backup.allReferencedShas` 会扫本站容器，
     *   所以**只要容器还在，对象就不会被回收** —— 这正是"能恢复"的前提）。
     *
     * <p><b>2026-11-20（第 409 轮，用户定）三道门禁</b>，判据按"用户能不能看见后果"排：
     *   · **当前槽放行**（以前拒绝）：当前槽只是"上次启动落在哪个槽"的指针，挪走目录之后
     *     把指针清掉即可 —— 读侧没有指针 = 新装完的路（落回默认槽），不会"存档像没了"；
     *   · **默认槽拒绝**（`T_DEFAULT_SLOT`）：它是没分配槽的启动项的落点，删了那些行就没去处；
     *   · **还有启动项拒绝**（`T_IN_USE` + `count` = 行数）：删槽不能顺手把别人的启动项
     *     悄悄回落或整行吞掉（用户原话：「最大的问题在于跟着的实例」）。
     *
     * @param backupsRoot `&lt;hub&gt;/backups`（由调用方传：{@link Backup#rootDir}）。
     *                    这里刻意不 import Backup —— 那边反过来要扫本站容器，成环不好看（见 DIR_BACKUPS）
     */
    public static Result trashSlot(Context ctx, String slotName, File backupsRoot) {
        Result check = checkSlotRemovable(ctx, slotName);
        if (!check.ok) return check;
        Result r = new Result();
        String name = slotName == null ? "" : slotName.trim();
        // ★ 当前槽**放行**：它只是"上次启动落哪个槽"的指针，挪走目录后把指针清掉即可（见下面 r.ok 前）。
        //   以前这里拒绝，理由是"读侧按目录存在校验、改名/删除会静默退回 default" —— 那是对**符号**
        //   的担心，现在由"改名重写指针 / 删槽清指针"正面解决（用户 2026-11-20：删槽最大的问题是
        //   跟着的实例，不是当前槽）。
        boolean wasCurrent = name.equals(Data.currentSlot(ctx));
        File slotDir = Data.slotDir(ctx, name);
        if (slotDir == null || !slotDir.exists()) {
            return r.fail(Result.T_NO_TARGET, "no slot dir: " + slotDir, name);
        }
        File dir = slotsDir(ctx);
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            return r.fail(Result.T_STASH_FAILED, "trash unusable: " + dir, name);
        }
        r.bytes = Data.sizeTree(slotDir);
        r.count = Data.countTree(slotDir);
        File container = new File(dir, nameFor(name, name));
        File inner = new File(container, INNER_SLOT);
        if (!container.isDirectory() && !container.mkdirs() && !container.isDirectory()) {
            return r.fail(Result.T_STASH_FAILED, "container mkdir failed: " + container, name);
        }
        if (!move(slotDir, inner)) {
            Data.deleteTree(container);
            return r.fail(Result.T_STASH_FAILED, "could not stash slot: " + slotDir, name);
        }
        File bk = backupsRoot == null ? null : new File(backupsRoot, name);
        if (bk != null && bk.isDirectory()) {
            File innerBk = new File(new File(container, INNER_BACKUPS), name);
            File bkParent = innerBk.getParentFile();
            if (!bkParent.isDirectory() && !bkParent.mkdirs() && !bkParent.isDirectory()) {
                move(inner, slotDir);
                Data.deleteTree(container);
                return r.fail(Result.T_STASH_FAILED, "backups dir mkdir failed: " + bkParent, name);
            }
            if (!move(bk, innerBk)) {
                move(inner, slotDir);                       // 回滚：槽本体放回去
                Data.deleteTree(container);
                return r.fail(Result.T_STASH_FAILED, "could not stash backups: " + bk, name);
            }
        }
        pruneIn(dir);
        // 删掉的是"上次启动所在的那个槽" ⇒ 指针没有意义了，清掉（读侧没有指针 = 新装完那条路，
        // 落回默认槽）。⚠️ 必须在目录**挪走之后**清：读侧按"slot-<名> 目录存在"校验，
        // 目录还在时清指针不过是个非当前槽；先清后挪反而会短暂出现"指针指向将被挪走的目录"
        // 这一瞬间 —— 反正删完都清，不如放在成功之后。
        if (wasCurrent) Paths.clearSlotName(ctx);
        r.ok = true;
        r.dest = container;
        return r;
    }

    /**
     * 把整槽容器**放回去**（纯逻辑）。
     *
     * @param newName 目标槽名（null / 空 = 用容器里记的那个原名）
     * @return 名字被占时 `nameTaken=true`（界面据此去问"换个名字"），**这一趟什么都没动**
     */
    public static Result restoreSlot(File itemPath, String newName, File slotsParent, File backupsRoot) {
        Result r = new Result();
        if (itemPath == null || !itemPath.exists() || !itemPath.isDirectory()) {
            return r.fail(Result.T_NOT_IN_TRASH, "gone: " + itemPath, String.valueOf(itemPath));
        }
        Item it = parse(itemPath);
        String name = newName == null || newName.trim().isEmpty() ? it.slot : newName.trim();
        String clean = Data.sanitizeSlot(name);
        if (clean == null) {
            return r.fail(Result.T_BAD_NAME, "bad slot name: " + name, name);
        }
        name = clean;
        if (slotsParent == null) {
            return r.fail(Result.T_NO_TARGET, "no slots parent", name);
        }
        File dest = new File(slotsParent, Paths.SLOT_PREFIX + name);
        if (dest.exists()) {
            r.nameTaken = true;                            // 回来问一声（"换个名字放回去"）
            return r.fail(Result.T_NAME_TAKEN, "slot exists: " + dest, name);
        }
        File inner = new File(itemPath, INNER_SLOT);
        if (!inner.isDirectory()) {
            return r.fail(Result.T_NO_KIND, "container has no slot/: " + itemPath, name);
        }
        r.bytes = Data.sizeTree(inner);
        r.count = Data.countTree(inner);
        if (!move(inner, dest)) {
            return r.fail(Result.T_MOVE_FAILED, "could not restore slot: " + inner, name);
        }
        // 备份（有就一起回去）——放不回去**不算失败**：槽本体已经就位了，
        // 把整件事判死反而会让用户以为"没恢复"，而槽其实回来了。
        // ⚠️ 容器里那一层用的是**原来的槽名**（`it.slot`），而放回去可能换了名字
        //    ⇒ 读的时候用原名、落点用新名（写错就会"槽回来了、快照没回来"，自检 ㊴③ 抓的就是它）。
        File bk = new File(new File(itemPath, INNER_BACKUPS), it.slot);
        if (bk.isDirectory() && backupsRoot != null) {
            File bkDest = new File(backupsRoot, name);
            if (!bkDest.exists()) {
                if (!move(bk, bkDest)) {
                    android.util.Log.w("MDTLauncher",
                            "restore slot backups failed: " + bk + " -> " + bkDest);
                }
            }
        }
        Data.deleteTree(itemPath);                          // 容器空了就收掉（顺手清掉残留）
        pruneIn(itemPath.getParentFile());
        r.ok = true;
        r.dest = dest;
        return r;
    }

    /**
     * 界面走的那条路：**先判游戏在不在跑**，再按类型解析目标，然后交给
     * {@link #restore}（单份）或 {@link #restoreSlot}（整槽）。
     *
     * ★ 为什么门禁在这里而不是只放界面：地图/模组/存档都在槽里，游戏正在读它们 ——
     *   这一条与 {@link MapFiles#deleteToTrash} 里那道是同一个判据（那边也写在数据层）。
     *
     * @param slot 除整槽之外：**目标槽名**；整槽：**放回去之后叫什么名字**（通常就是它原来的名字）
     */
    public static Result restoreFrom(Context ctx, Item it, String slot, boolean overwrite) {
        Result r = new Result();
        if (it == null || it.path == null) {
            return r.fail(Result.T_NOT_IN_TRASH, "no item", null);
        }
        if (it.kind == Kind.SLOT) {
            String want = slot == null || slot.trim().isEmpty() ? it.slot : slot.trim();
            // "当前槽"这条身份判据**先于**实例门禁：它更具体（错误码/文案都不同），
            // 而且两者同时为真时用户该先看到"这是当前槽"（2026-11-12 保持原语义）。
            if (want.equals(Data.currentSlot(ctx))) {
                return r.fail(Result.T_CURRENT_SLOT, "current slot: " + want, want);
            }
            // 2026-11-12（第 359 轮）：按**运行实例**判（以前是全局 gameAlive：别的槽在跑也放不回去）
            if (WriteGate.blockedSlot(ctx, want)) {
                return r.fail(Result.T_GAME_RUNNING, "game is running", want);
            }
            return restoreSlot(it.path, want, Paths.slotParent(ctx),
                    new File(Data.hubDir(ctx), DIR_BACKUPS));
        }
        // 2026-11-12（第 359 轮）：按**目标槽**判；槽名推不出来（不该发生在产品路径上）
        // 才退回全局判据（保守）。
        if (WriteGate.blockedSlotOrGlobal(ctx, slot)) {
            return r.fail(Result.T_GAME_RUNNING, "game is running", slot);
        }
        File slotDir = Data.dirOf(ctx, slot);
        if (slotDir == null || !slotDir.isDirectory()) {
            return r.fail(Result.T_NO_TARGET, "no slot dir: " + slotDir, slot);
        }
        String sub = it.kind == Kind.MAP ? "maps"
                : (it.kind == Kind.SAVE ? "saves" : (it.kind == Kind.SCHEM ? "schematics" : "mods"));
        return restore(it.path, new File(slotDir, sub), overwrite, it.path.getParentFile());
    }

    // ── 小工具 ────────────────────────────────────────────────────────────

    /** 必须是 `dir` 的直接子项（canonical 比较 —— 防 `../` 这类传参） */
    static boolean isDirectChild(File f, File dir) {
        if (f == null || dir == null) return false;
        try {
            File p = f.getCanonicalFile().getParentFile();
            return p != null && p.equals(dir.getCanonicalFile());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 挪一个文件/目录（**失败一定要让源还在**）。
     *
     * `renameTo` 跨文件系统会失败（{@link Mods} 里当场撞过：早期 trash 在内部存储、
     * 槽在外部存储）⇒ 退化成"复制 + 校验 + 删原件"：**只有校验通过之后才删源**，
     * 否则"复制失败 + 删了源"就是**静默丢数据**（本工程最忌讳的那一类）。
     */
    /**
     * 把一台**卸载掉的插件**从中转站放回 `app_hub/plugins/<id>`（第 148 轮 C1-b 的第二半）。
     *
     * <p>⚠️ 放回去是**未启用**状态（卸载时已经把登记摘干净了）—— 要不要再启用**让用户自己按**，
     * 我们不替他决定（"恢复"≠"替你打开"）。
     * ⚠️ 名字被占（同名插件又装了一个）⇒ {@code nameTaken}，界面会说清而不是覆盖。
     */
    public static Result restorePlugin(Context ctx, Item it) {
        Result r = new Result();
        if (it == null || it.path == null) return r.fail(Result.T_NO_TARGET, "no item", null);
        if (it.kind != Kind.PLUGIN) return r.fail(Result.T_NO_KIND, "not a plugin: " + it.name, it.name);
        File dst = new File(Plugins.dir(ctx), it.name);
        if (dst.exists()) {
            // ⚠️ `nameTaken` 不是 `fail()` 自动带的（那两处老代码也是手工设的）—— 漏了它界面就不会去问"换名字"
            r.fail(Result.T_NAME_TAKEN, "taken: " + dst, it.name);
            r.nameTaken = true;
            return r;
        }
        if (!move(it.path, dst)) return r.fail(Result.T_MOVE_FAILED, "move failed: " + it.path, it.name);
        r.ok = true;
        return r;
    }

    /**
     * 把中转站里的一份**补丁**放回 `app_hub/patches/<id>/<version>/`（第 357 轮）。
     *
     * <p>为什么补丁也要进中转站：其它所有删除（地图 / 存档 / 蓝图 / 模组 / 插件 / 版本 / 整槽）
     * 都是"先挪进中转站、能放回来"，只有补丁是裸删 —— 用户问「补丁中转站保留个数按哪个算」，
     * 答案原本是"根本没有中转站"。现在统一：删除 = 挪进 `patches-trash/`，
     * 保留份数走**整槽那一档**（`Trash.keepFor` / 设置页「整个槽 / 游戏版本 / 补丁」）。
     *
     * <p>★ 放回去是**未启用**状态（删除时已经把 config 里的启用引用摘掉了 —— 恢复文件 ≠ 恢复启用），
     *   要生效得去补丁页自己按。
     * <p>名字约定：挪进去时 `origName` 就是 `id@version`（见 {@link Patches#delete}），
     * 这里按**最后一个 `@`** 拆开；id / version 里出现路径分隔符 ⇒ 拒绝（不猜）。
     */
    public static Result restorePatch(Context ctx, Item it) {
        Result r = new Result();
        if (it == null || it.path == null) return r.fail(Result.T_NO_TARGET, "no item", null);
        if (it.kind != Kind.PATCH) return r.fail(Result.T_NO_KIND, "not a patch: " + it.name, it.name);
        // 2026-11-12（第 359 轮）：补丁库是 hub 全局数据（不变式 ④）—— 放回一份文件不影响
        // 正在跑的实例（它的 dex 在启动时就加载了），所以不再用全局 gameAlive 拦。
        String raw = it.name == null ? "" : it.name;
        int at = raw.lastIndexOf('@');
        String id = at > 0 ? raw.substring(0, at) : "";
        String ver = at > 0 && at + 1 < raw.length() ? raw.substring(at + 1) : "";
        if (!safeSeg(id) || !safeSeg(ver)) {
            return r.fail(Result.T_BAD_NAME, "bad patch name: " + raw, raw);
        }
        File dst = new File(new File(Patches.storeDir(ctx), id), ver);
        if (dst.exists()) {
            r.fail(Result.T_NAME_TAKEN, "taken: " + dst, raw);
            r.nameTaken = true;
            return r;
        }
        File parent = dst.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            return r.fail(Result.T_MKDIR, "mkdir failed: " + parent, raw);
        }
        if (!move(it.path, dst)) {
            return r.fail(Result.T_MOVE_FAILED, "could not restore: " + it.path, raw);
        }
        // 🔴 第 381 轮：中转站在**外部** hub、补丁库在**内部**存储 ⇒ 放回是跨文件系统复制
        //   （`renameTo` 失败后退化成 `Util.copyFile`，新文件 0600 可写），只读位在路上丢了。
        //   可写 dex 会被 ART 拒（`SecurityException: Writable dex file ...`）⇒ 启动报告只剩
        //   一行 `bad_dex`。放回后必须重新落只读（与导入 / 启动前兜底同一个实现）。
        Patches.seal(dst);
        r.dest = dst;
        r.ok = true;
        return r;
    }

    /** id / version 只当**文件名的一格**用：不许空 / `.` / `..` / 路径分隔符 */
    private static boolean safeSeg(String s) {
        if (s == null || s.isEmpty() || ".".equals(s) || "..".equals(s)) return false;
        return s.indexOf('/') < 0 && s.indexOf('\\') < 0;
    }

    static boolean move(File from, File to) {
        if (from == null || to == null) return false;
        try {
            if (from.renameTo(to)) return true;
            if (from.isDirectory()) {
                if (!copyTree(from, to)) return false;
            } else {
                Util.copyFile(from, to);
                if (to.length() != from.length()) return false;
            }
            return Data.deleteTree(from);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 递归复制（中转站那条路上只有目录形态的模组会走到） */
    static boolean copyTree(File from, File to) {
        if (from == null || to == null) return false;
        if (from.isDirectory()) {
            if (!to.isDirectory() && !to.mkdirs() && !to.isDirectory()) return false;
            File[] fs = from.listFiles();
            if (fs == null) return false;
            for (File f : fs) {
                if (!copyTree(f, new File(to, f.getName()))) return false;
            }
            return true;
        }
        try {
            Util.copyFile(from, to);
            return to.length() == from.length();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 人读的时间：**今年内只写 `MM-dd HH:mm`**，跨年才带年份（本地时区）。
     * 口径与 {@link MsavMeta#savedText} 一致 —— 中转站列表和存档列表要能直接对比着看。
     */
    public static String timeText(long ms) {
        return timeText(ms, false);
    }

    /**
     * 与 {@link #timeText} 同一个口径，只多带**秒** —— 给"一分钟内可能有好几份"的地方用
     * （备份快照：自动备份与手动备份可能落在同一分钟里，只到分就分不出谁是谁）。
     */
    public static String timeTextSec(long ms) {
        return timeText(ms, true);
    }

    private static String timeText(long ms, boolean withSec) {
        if (ms <= 0) return "";
        try {
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.setTimeInMillis(ms);
            int y = c.get(java.util.Calendar.YEAR);
            int nowYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
            String pat = (y == nowYear ? "MM-dd HH:mm" : "yyyy-MM-dd HH:mm") + (withSec ? ":ss" : "");
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(pat, java.util.Locale.US);
            return f.format(new java.util.Date(ms));
        } catch (Throwable t) {
            return "";
        }
    }
}
