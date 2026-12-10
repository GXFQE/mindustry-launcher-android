package io.mdt.launcher.api;

/**
 * **v54**：一次跨槽复制的**计划**（只读数字，不动任何文件）——先看、再执行。
 *
 * <p>两个用途共用这一个类型：内容复制（{@link PluginApi#planSlotCopy}）与游戏设置复制
 * （{@link PluginApi#planSettingsCopy}）。单位由 {@link #kind} 决定：
 * <ul>
 *   <li>内容类（{@code mods} / {@code saves} / {@code maps} / {@code blueprints}）：
 *       {@link #write} / {@link #skip} / {@link #replace} / {@link #evict} 是**份数**，
 *       {@link #bytes} 是字节数，{@link #remove} 恒 0（那是设置档的"删键数"）；</li>
 *   <li>{@code settings}：{@link #write} / {@link #skip} 是**键数**，{@link #remove} 是
 *       REPLACE 档会从目标槽删掉的键数，{@link #bytes} 恒 0。</li>
 * </ul>
 *
 * <p>{@link #blocked} 非 null ⇒ 现在不能做（{@link #canApply()} 为 false）；它说的只是
 * **宿主自己的机制**（同槽 / 源槽不存在 / 目标槽有实例在跑 / 没有东西可做 / 参数不合法），
 * 不是"该不该做"的判断 —— 那归插件。
 *
 * <p>★ 本文件的字符串字面量一律 ASCII（门禁 SRC-02）。
 */
public final class CopyPlan {

    /** 内容类别：模组。 */
    public static final String KIND_MODS = "mods";
    /** 内容类别：存档。 */
    public static final String KIND_SAVES = "saves";
    /** 内容类别：地图。 */
    public static final String KIND_MAPS = "maps";
    /** 内容类别：蓝图。 */
    public static final String KIND_BLUEPRINTS = "blueprints";
    /** 设置复制（{@link PluginApi#planSettingsCopy} 专用）。 */
    public static final String KIND_SETTINGS = "settings";

    /** 阻断原因：源槽与目标槽是同一个。 */
    public static final String BLOCKED_SAME_SLOT = "same-slot";
    /** 阻断原因：源槽（或它那一类的目录）不存在。 */
    public static final String BLOCKED_NO_SOURCE = "not-found";
    /** 阻断原因：目标槽有实例在跑（写门禁拒绝）。 */
    public static final String BLOCKED_GAME_RUNNING = "game-running";
    /** 阻断原因：没有东西可做（目标已有全部同名 / 设置的键一模一样）。 */
    public static final String BLOCKED_NOTHING = "nothing";
    /** 阻断原因：参数不合法（kind 不认识 / 槽名非法 / 给的条目不属于那个槽）。 */
    public static final String BLOCKED_INVALID = "invalid";

    /** 复制哪一类（{@link #KIND_*} 之一）。 */
    public final String kind;
    /** 合并档位：{@link PluginApi#COPY_UPDATE} / {@code COPY_FILL} / {@code COPY_REPLACE}
     *  （设置复制里对应 FILL / OVERWRITE / REPLACE）。 */
    public final int mode;
    /** 源槽名。 */
    public final String fromSlot;
    /** 目标槽名。 */
    public final String toSlot;
    /** 会写过去多少（见类注释的单位）。 */
    public final int write;
    /**
     * 会被跳过多少：内容类 = 目标已有同名条目的份数；{@code settings} = 宿主按规则拒写的键数
     * （黑名单键：进度 / 身份 / 上次启动等，见 {@code SettingsCopy.denied}）。
     * <p>注意 FILL 档里"目标已有这个键"**不进这里**（既没写也没跳，只是不动它）。
     */
    public final int skip;
    /** 会从目标删掉多少（只有 settings 的 REPLACE 档非 0；内容复制恒 0）。 */
    public final int remove;
    /** UPDATE 档：{@link #write} 里有几份会替换目标已有的同名条目（旧的进中转站）。 */
    public final int replace;
    /** REPLACE 档：目标槽这一类里会被先挪进中转站的条目数（内容复制专用；设置复制恒 0）。 */
    public final int evict;
    /** 内容复制的总字节数（settings 恒 0）。 */
    public final long bytes;
    /** null = 现在能做；否则是 {@link #BLOCKED_*} 原因码。 */
    public final String blocked;

    public CopyPlan(String kind, int mode, String fromSlot, String toSlot,
                    int write, int skip, int remove, int replace, int evict, long bytes,
                    String blocked) {
        this.kind = kind == null ? "" : kind;
        this.mode = mode;
        this.fromSlot = fromSlot == null ? "" : fromSlot;
        this.toSlot = toSlot == null ? "" : toSlot;
        this.write = write;
        this.skip = skip;
        this.remove = remove;
        this.replace = replace;
        this.evict = evict;
        this.bytes = bytes;
        this.blocked = blocked;
    }

    /** 现在能不能执行（没有阻断原因）。 */
    public boolean canApply() { return blocked == null; }

    @Override public String toString() {
        return "CopyPlan{" + kind + ", mode=" + mode + ", " + fromSlot + " -> " + toSlot
                + ", write=" + write + ", skip=" + skip + ", remove=" + remove
                + ", replace=" + replace + ", evict=" + evict
                + ", bytes=" + bytes + (blocked == null ? "" : ", blocked=" + blocked) + "}";
    }
}
