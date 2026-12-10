package io.mdt.launcher;

import android.content.Context;

/**
 * 中转站的**显示文案**（P3 之后新增的类，2026-10-05）。
 *
 * ★ 分工与 {@link MsavText} / {@link ModsText} 一模一样：
 * <pre>
 *   Trash     = 纯逻辑 + 「码 + 中性参数」（**一条中文都不写**，好在自检里逐项喂断言）
 *   TrashText = 文案（读资源，本类）
 * </pre>
 * 为什么不让 {@link Trash} 直接 `getString`：它是"能在自检里单独编译/单独跑"的那一层，
 * 而且工程的门禁 `SRC-02` 对 Java 里的中文字面量**只许降**（新文件加中文就要动台账）。
 *
 * ★ 列表行**不放术语**（用户 2026-10-02 定的文案三条：无 markdown / 短 / 少术语）：
 *   这里只出现"地图 / 模组 / 来自槽「x」/ 体积 / 时间"这几样用户自己就认识的东西。
 */
public final class TrashText {

    private TrashText() {}

    /** 这是什么：地图 / 模组 / 存档 / 整个槽 / 蓝图 / 其他文件 */
    static String kindLabel(Context c, Trash.Item it) {
        return it == null ? "" : kindLabel(c, it.kind);
    }

    /**
     * 同上，直接按种类取（筛选清单用 —— 它要的是"这一类叫什么"，不指向任何一项）。
     *
     * <p>★ 只此一处映射（`switch` 在下面）：条目行、来源说明、筛选弹窗都走它，
     *   否则加一种新的中转站内容时会出现"列表里叫游戏版本、筛选里叫别的"。
     */
    static String kindLabel(Context c, Trash.Kind kind) {
        if (kind == null) return Trans.get(c, R.string.trash_filter_all);
        switch (kind) {
            case MAP: return Trans.get(c, R.string.trash_kind_map);
            case MOD: return Trans.get(c, R.string.trash_kind_mod);
            case SAVE: return Trans.get(c, R.string.trash_kind_save);
            case SLOT: return Trans.get(c, R.string.trash_kind_slot);
            case SCHEM: return Trans.get(c, R.string.trash_kind_schem);
            case PLUGIN: return Trans.get(c, R.string.trash_kind_plugin);   // 卸载的插件（第 149 轮补）
            case VERSION: return Trans.get(c, R.string.trash_kind_version); // 删掉的导入版本（2026-10-25）
            case PATCH: return Trans.get(c, R.string.trash_kind_patch);     // 删掉的游戏补丁（第 357 轮）
            default: return Trans.get(c, R.string.trash_kind_other);
        }
    }

    /**
     * 这一类的**行图标**（第 454 轮）。
     *
     * <p>★ 为什么值得单列一处：原来所有行都走 `item_msav`（没有图标），13 份里 5 个模组、
     *   2 个版本、几张地图长得一模一样；图标是"一眼分得清"最便宜的一件东西。
     *   补丁用 `ic_mod` —— 与版本页「补丁」那一行同一枚，不新画。</p>
     */
    static int iconOf(Trash.Kind kind) {
        if (kind == null) return R.drawable.ic_zip;
        switch (kind) {
            case MAP: return R.drawable.ic_map;
            case MOD: return R.drawable.ic_mod;
            case SAVE: return R.drawable.ic_save;
            case SCHEM: return R.drawable.ic_schematic;
            case SLOT: return R.drawable.ic_folder;
            case PLUGIN: return R.drawable.ic_plugins_bar;
            case VERSION: return R.drawable.ic_app;
            case PATCH: return R.drawable.ic_mod;
            default: return R.drawable.ic_zip;
        }
    }

    /**
     * 行尾徽标（第 454 轮）。现在只有一种：只剩登记、APK 已不在的游戏版本。
     *
     * <p>★ 徽标说完了就别在正文复述（`line` 里同时**不写体积**：那个数字是 0，写了反而误导）。</p>
     */
    static String badge(Context c, Trash.Item it) {
        if (it != null && it.kind == Trash.Kind.VERSION && !Trash.versionHasApk(it)) {
            return Trans.get(c, R.string.trash_missing_payload);
        }
        return null;
    }

    /** 页脚的保留策略（第 454 轮）：天数 / 普通份数 / 整槽份数**都读当前设置**，不写死。 */
    static String keepLine(Context c) {
        return Trans.get(c, R.string.trash_keep_fmt,
                Trash.keepDays(), Trash.keep(), Trash.keepSlots());
    }

    /**
     * 筛选清单的**显示顺序**（2026-10-25 用户：「能不能给中转站加一个分类」）。
     *
     * <p>不按 `Trash.Kind` 的声明顺序：那四个"内容类"（存档 / 地图 / 蓝图 / 模组）排前面、
     *   整块的（整个槽 / 游戏版本）其次、插件与认不出的垫底 —— 用户找的多半是内容类。
     */
    static Trash.Kind[] filterOrder() {
        return new Trash.Kind[] {
                Trash.Kind.SAVE, Trash.Kind.MAP, Trash.Kind.SCHEM, Trash.Kind.MOD,
                Trash.Kind.SLOT, Trash.Kind.VERSION, Trash.Kind.PATCH,
                Trash.Kind.PLUGIN, Trash.Kind.OTHER
        };
    }

    /**
     * 列表标题 / 弹窗标题用的名字。
     * ★ 整槽特殊：文件名里带的是槽目录名（`slot-default`），而用户认识的是**槽名**（`default`）
     *    —— 这里统一由文案层决定，数据层不去猜"要不要剥前缀"。
     */
    public static String title(Trash.Item it) {
        if (it == null) return "";
        // 整槽：文件名叫 slot-default，用户认识的是槽名；整个版本：标签就是版本显示名
        if (it.kind == Trash.Kind.SLOT || it.kind == Trash.Kind.VERSION) {
            return it.slot.isEmpty() ? it.name : it.slot;
        }
        return it.name;
    }

    /**
     * 来源槽。旧格式的名字里**没有**槽（那批是 2026-10-05 之前挪进去的）⇒ 如实说"来源不清楚"，
     * 不猜、也不留空（留空会让这一行看起来像排版坏了）。
     */
    static String fromLabel(Context c, Trash.Item it) {
        String s = it == null || it.slot == null ? "" : it.slot.trim();
        if (s.isEmpty()) return Trans.get(c, R.string.trash_source_unknown);
        return Trans.get(c, R.string.trash_from_slot_fmt, s);
    }

    /**
     * 搜索命中判定（第 423 轮，用户：「我觉得需要给中转站也加上搜索」）。
     *
     * <p>标题 / 原名 / 盘上文件名**任一**包含关键词即算命中；空关键词 ⇒ 全部命中（= 不筛）。
     * 为什么连盘上文件名也比：旧格式剥不出原名（`parsed=false`），而用户记得的往往是
     * 磁盘上那一串（带时间戳与槽名）。大小写不敏感，中文没有大小写、`toLowerCase` 不影响。</p>
     */
    public static boolean matches(Trash.Item it, String query) {
        if (it == null) return false;
        String q = query == null ? "" : query.trim().toLowerCase(java.util.Locale.ROOT);
        if (q.isEmpty()) return true;
        if (title(it).toLowerCase(java.util.Locale.ROOT).contains(q)) return true;
        if (it.name != null && it.name.toLowerCase(java.util.Locale.ROOT).contains(q)) return true;
        return it.path != null && it.path.getName().toLowerCase(java.util.Locale.ROOT).contains(q);
    }

    /**
     * 一行摘要（列表副标题 + 动作弹窗正文的第一行）：
     * `地图 · 来自槽「default」 · 586 KB · 10-04 15:30`。
     *
     * ⚠️ 时间由 {@link Trash#timeText} 给（今年内只写月-日），与存档列表同一个口径 ——
     *   两处能直接对比着看。
     */
    public static String line(Context c, Trash.Item it) {
        if (it == null) return "";
        StringBuilder sb = new StringBuilder();
        sb.append(kindLabel(c, it));
        // ★ 整槽不写"来自槽「x」"：标题**就是**那个槽名（写两遍是废话，还会把这一行挤长）
        // ★ 整槽 / 插件都不写"来自槽「x」"：整槽的标题就是槽名；插件的来源是"被卸载"，
        //   写「来自槽「plugins」」是拿中转站**目录名**当槽名 ⇒ 说错来源（第 149 轮真机看到的）
        // ★ 补丁也不写来源（第 357 轮）：补丁不属于任何槽 ⇒ 写「来源不清楚」是噪音
        if (it.kind != Trash.Kind.SLOT && it.kind != Trash.Kind.PLUGIN
                && it.kind != Trash.Kind.VERSION && it.kind != Trash.Kind.PATCH) {
            sb.append(" · ").append(fromLabel(c, it));
        }
        // ★ 只剩登记的版本（原件缺失）不写体积：那是个 0 / 旧数，写了反而像"这份是空的"。
        //   徽标已经说了「原件缺失」，这里少一格即可（徽标说完了就别在正文复述）。
        if (!(it.kind == Trash.Kind.VERSION && !Trash.versionHasApk(it))) {
            sb.append(" · ").append(Util.formatSize(it.bytes));
        }
        if (it.kind == Trash.Kind.SLOT && it.files > 0) {
            sb.append(" · ").append(Trans.get(c, R.string.trash_files_fmt, it.files));
        }
        String t = Trash.timeText(it.stamp);
        if (!t.isEmpty()) sb.append(" · ").append(t);
        return sb.toString();
    }

    /** 表头：`共 3 份 · 1.2 MB` */
    public static String head(Context c, int count, long bytes) {
        return Trans.get(c, R.string.trash_head_fmt, count, Util.formatSize(bytes));
    }

    /**
     * **给用户看**的失败原因。
     *
     * ★ 为什么按码取话：{@link Trash.Result#error} 是 ASCII 原文（给报告与自检），
     *   直接显示给用户是"看不懂的英文"，而 {@link Trash} 不能 `getString`。
     * 🔴 **加一个码就要在这里加一条**：`switch` 有 `default` 兜底（"原因不明"），
     *   所以漏映射**不崩**、界面上只是静默退化 ⇒ 自检里**遍历 `ALL_CODES`** 过一遍才抓得住。
     */
    public static String reason(Context c, Trash.Result r) {
        int code = r == null ? Trash.Result.T_NONE : r.errCode;
        switch (code) {
            case Trash.Result.T_NOT_IN_TRASH:
                return Trans.get(c, R.string.trash_reason_not_in_trash);
            case Trash.Result.T_NO_TARGET:
                return Trans.get(c, R.string.trash_reason_no_target);
            case Trash.Result.T_NAME_TAKEN:
                return Trans.get(c, R.string.trash_reason_name_taken);
            case Trash.Result.T_NOT_MAP:
                return Trans.get(c, R.string.trash_reason_not_map);
            case Trash.Result.T_STASH_FAILED:
                return Trans.get(c, R.string.trash_reason_stash_failed);
            case Trash.Result.T_MOVE_FAILED:
                return Trans.get(c, R.string.trash_reason_move_failed);
            case Trash.Result.T_GAME_RUNNING:
                // 游戏在跑这条有自己的一句（比"原因不明"具体得多）—— 复用同一句，别写两份
                return Trans.get(c, R.string.trash_busy_msg);
            case Trash.Result.T_NO_KIND:
                return Trans.get(c, R.string.trash_reason_no_kind);
            case Trash.Result.T_MKDIR:
                return Trans.get(c, R.string.trash_reason_mkdir);
            case Trash.Result.T_DELETE_FAILED:
                return Trans.get(c, R.string.trash_reason_delete_failed);
            case Trash.Result.T_CURRENT_SLOT:
                // 2026-11-20 起只剩"往当前槽里放回整槽"这一条路（删当前槽已放行，见 Trash.trashSlot）
                return Trans.get(c, R.string.trash_reason_current_slot);
            case Trash.Result.T_BAD_NAME:
                return Trans.get(c, R.string.trash_reason_bad_name);
            case Trash.Result.T_NOT_SCHEM:
                return Trans.get(c, R.string.trash_reason_not_schem);
            case Trash.Result.T_IN_USE:
                return Trans.get(c, R.string.trash_reason_in_use_fmt, r.count, r.errS1);
            case Trash.Result.T_DEFAULT_SLOT:
                return Trans.get(c, R.string.trash_reason_default_slot_fmt, r.errS1);
            default:
                return Trans.get(c, R.string.trash_reason_unknown);
        }
    }
}
