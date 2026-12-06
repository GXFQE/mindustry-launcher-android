package io.mdt.launcher;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.security.MessageDigest;

import android.content.Context;

/**
 * 基础工具（模块边界：最底层，不依赖任何其他模块 —— 对齐桌面版 utils 的位置）。
 *
 * ⚠️ 唯一的例外是 {@link #ioReason}：它要 `Context` 才能查资源（这是我们自己的双语资源），
 *   但它**不依赖任何业务类**，仍然算"最底层"。
 */
public final class Util {

    /**
     * ★★ 2026-10-06（第 115 轮第五批）：把**系统异常**翻成用户看得懂的一句话（**弹窗正文**专用）。
     *
     * <p>为什么需要它：磁盘满 / 没权限 / 文件被占用时，Java 抛出来的是
     * `java.io.IOException: write failed: ENOSPC (No space left on device)` 这种句子 ——
     * 直接当弹窗正文等于把维护者视角甩给用户（本工程 §五 三大纪律之一）。
     *
     * <p>🔴 判据只有一条 —— **认识的 errno 才翻译，其余原样透传**：
     * <ul>
     *   <li>认识的系统错误（`ENOSPC` / `EACCES` / `EBUSY` / `EROFS` / `ENOENT` …）⇒ 对应那一句白话；</li>
     *   <li>**我们自己抛的资源文案**（如 `bp_export_nosrc`）⇒ 原样返回 ——
     *       它们**本来就是要给用户看的**，翻译反而会把"没有可导出的文件"变成"读写失败"；</li>
     *   <li>消息为空 ⇒ `fallback`（没有就退回一句泛化的「读写失败」）。</li>
     * </ul>
     *
     * <p>⚠️ 原文**不许丢**：调用方照旧 `Log.w(...)`（报告 / 自检 / 排查看原文）——
     * 这个函数只管**第一层**那一句。
     */
    public static String ioReason(Context c, Throwable t) {
        return ioReason(c, t, null);
    }

    /** 见 {@link #ioReason(Context, Throwable)}；`fallback` = 消息为空时用的那句（可为 null） */
    public static String ioReason(Context c, Throwable t, String fallback) {
        String m = t == null ? null : t.getMessage();
        if (m == null || m.trim().isEmpty()) {
            if (fallback != null) return fallback;
            return Trans.get(c, R.string.io_reason_failed);
        }
        String s = m;
        if (has(s, "ENOSPC") || has(s, "No space left")) return Trans.get(c, R.string.io_reason_no_space);
        if (has(s, "EACCES") || has(s, "Permission denied") || has(s, "EPERM")
                || has(s, "Operation not permitted")) return Trans.get(c, R.string.io_reason_denied);
        if (has(s, "EBUSY") || has(s, "Device or resource busy") || has(s, "Text file busy")
                || has(s, "EAGAIN")) return Trans.get(c, R.string.io_reason_busy);
        if (has(s, "EROFS") || has(s, "Read-only file system")) return Trans.get(c, R.string.io_reason_readonly);
        if (has(s, "ENOENT") || has(s, "No such file")) return Trans.get(c, R.string.io_reason_missing);
        return s;      // 我们自己写的文案 / 不认识的错误：原样（信息不丢）
    }

    /** 大小写无关的子串判断（errno 在消息里可能大小写不一） */
    private static boolean has(String s, String needle) {
        return s.toLowerCase(java.util.Locale.ROOT).contains(needle.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * ★ **zlib 头判据（唯一实现）**：`78 01/5E/9C/DA` —— 与 arc 的 `writeCompressed` 同一条件。
     *
     * 🔴 来历（2026-10-03，F10）：`SettingsBin` 与 `Msav` 各写过一份；而且 `Msav` 那份是**错的** ——
     *   它按 **gzip** 魔数（`1f 8b`）判 `.msav`，可 `.msav` 是 **zlib**（真实文件头就是 `78 9C`，
     *   游戏的 `MapIO.createMap` 用的也是 `InflaterInputStream`）⇒ 每份正常存档都被误报成
     *   "不是 gzip"，而真正读不了的 gzip 文件反被放行。
     * ⇒ 判据收到这里一处，两边共用。
     */
    public static boolean isZlibHeader(int b0, int b1) {
        return b0 == 0x78 && (b1 == 0x01 || b1 == 0x5E || b1 == 0x9C || b1 == 0xDA);
    }

    /** 读文件前两字节判 zlib（读不动 ⇒ false） */
    public static boolean isZlib(File f) {
        if (f == null || !f.isFile()) return false;
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                return isZlibHeader(in.read(), in.read());
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return false;
        }
    }
    private Util() {}

    /**
     * 让根视图避开状态栏 / 导航栏。
     *
     * ★ 为什么必须有：`targetSdk ≥ 35` 起系统**强制 edge-to-edge**，
     *   窗口内容会画到状态栏和导航栏下面 —— 表现是界面顶部几行字被状态栏盖住
     *   （M3 截图里"数据根""当前槽"两行就是这么消失的）。
     *   `setFitsSystemWindows(true)` 在这个模式下不可靠，所以直接按 insets 加 padding。
     *
     * ★ F3a 修正：**四边都要算**。旧版只处理 top / bottom，
     *   而横屏时三键导航栏会跑到**窗口右侧**（该机型 129px @520dpi，自 x=2571 起）。
     *   实测操作行右边界 2648 已经伸进导航栏区 —— 行尾箭头被压住。
     *   现在 left / right 一并叠加。
     *
     * ★ 四个方向的 base 都要先存档：insets 会**反复派发**（旋转 / 手势条显隐 /
     *   进出全屏），若用 `v.getPaddingLeft()` 现读现加，多次回调会把 padding 越加越大。
     *   一律 base + inset，保证幂等。
     *
     * 用 `OnApplyWindowInsetsListener` 而不是一次性读值：旋转 / 进出全屏 / 手势条
     * 显隐都会重新派发 insets，监听器能跟着走。
     *
     * ⚠️ 宿主带 ActionBar 时 top inset 通常已被 ActionBar 消费（实测传入 0，
     *   root 的 paddingTop 保持 0，内容正好接在标题栏下方）。这里不猜"是否已消费"，
     *   拿到什么就加什么。
     */
    public static void applySystemInsets(final android.view.View root) {
        if (root == null) return;
        final int baseLeft = root.getPaddingLeft();
        final int baseTop = root.getPaddingTop();
        final int baseRight = root.getPaddingRight();
        final int baseBottom = root.getPaddingBottom();
        root.setOnApplyWindowInsetsListener(new android.view.View.OnApplyWindowInsetsListener() {
            @Override
            public android.view.WindowInsets onApplyWindowInsets(android.view.View v,
                                                                 android.view.WindowInsets insets) {
                v.setPadding(baseLeft + insets.getSystemWindowInsetLeft(),
                        baseTop + insets.getSystemWindowInsetTop(),
                        baseRight + insets.getSystemWindowInsetRight(),
                        baseBottom + insets.getSystemWindowInsetBottom());
                return insets;
            }
        });
        root.requestApplyInsets();
    }

    /**
     * F1b：绑定一个「操作行」（layout/row_action.xml）。
     *
     * ⚠️ row_action 在同一张布局里被 include 了多次，展开后 act_icon / act_title / act_sub
     *    这些 id 在整棵树里**是重复的** ⇒ 必须**从行根开始** findViewById，
     *    直接从页面根找只会命中第一行（静默错绑，很难查）。
     */
    public static void bindAction(android.view.View root, int rowId, int iconRes,
                                  int titleRes, int subRes, final Runnable onClick) {
        android.view.View row = root.findViewById(rowId);
        ((android.widget.ImageView) row.findViewById(R.id.act_icon)).setImageResource(iconRes);
        // ★ 走 Trans 而不是 setText(resId)：`TextView.setText(int)` 是**框架按 resId 自己取系统资源**，
        //   会绕过用户语言包。context 从 root 拿，所以调用点不用改（2026-10-07）。
        android.content.Context c = root.getContext();
        ((android.widget.TextView) row.findViewById(R.id.act_title)).setText(Trans.get(c, titleRes));
        ((android.widget.TextView) row.findViewById(R.id.act_sub)).setText(Trans.get(c, subRes));
        row.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) { onClick.run(); }
        });
    }

    /**
     * F3：操作行的变体 —— 副标题留空，由调用方填「当前值」（设置页用）。
     * 返回行根，调用方直接 `row.findViewById(R.id.act_sub).setText(...)`。
     * 与 bindAction 同样必须**从行根开始** findViewById（include 多次会重复 id）。
     */
    public static android.view.View bindActionValue(android.view.View root, int rowId,
                                                    int iconRes, int titleRes,
                                                    final Runnable onClick) {
        android.view.View row = root.findViewById(rowId);
        ((android.widget.ImageView) row.findViewById(R.id.act_icon)).setImageResource(iconRes);
        // ★ 同上：走 Trans，context 从 root 取（调用点不用改）。
        ((android.widget.TextView) row.findViewById(R.id.act_title))
                .setText(Trans.get(root.getContext(), titleRes));
        row.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) { onClick.run(); }
        });
        return row;
    }

    /**
     * F1b：把一张卡绑定成「点一下展开 / 收起详情」（箭头跟着转 90°）。
     * 用于页面顶部的状态卡：摘要常驻，长路径默认收起。
     */
    public static void bindExpandableCard(android.view.View root, int boxId,
                                          final int detailId, final int chevronId) {
        final android.view.View box = root.findViewById(boxId);
        box.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) {
                android.view.View detail = box.findViewById(detailId);
                boolean show = detail.getVisibility() != android.view.View.VISIBLE;
                detail.setVisibility(show ? android.view.View.VISIBLE : android.view.View.GONE);
                ((android.widget.ImageView) box.findViewById(chevronId))
                        .setRotation(show ? 90f : 0f);
            }
        });
    }

    /**
     * 设置页：绑定一个「开关行」（layout/row_switch.xml）。
     *
     * <p>返回行里的 {@link android.widget.Switch}，调用方拿它显示当前状态。
     *
     * <p>★ **不挂 OnCheckedChangeListener**：开关自己是不可点的（整行点一下切换），
     *   提交只走行点击 ⇒ 代码里 {@code setChecked(...)} 永远不会写盘、也不会误触发
     *   "用户改了一下"。
     */
    public static android.widget.Switch bindSwitchRow(android.view.View root, int rowId,
                                                      int iconRes, int titleRes,
                                                      final android.view.View.OnClickListener onClick) {
        android.view.View row = root.findViewById(rowId);
        ((android.widget.ImageView) row.findViewById(R.id.act_icon)).setImageResource(iconRes);
        ((android.widget.TextView) row.findViewById(R.id.act_title))
                .setText(Trans.get(root.getContext(), titleRes));
        row.setOnClickListener(onClick);
        return (android.widget.Switch) row.findViewById(R.id.act_switch);
    }

    /**
     * 卡片正文里的一行「标题 +（可选）副标题」；给了 {@code onClick} 才可点（可点行带系统涟漪）。
     *
     * <p>「信任的证书」与「更新线路」两张卡共用这一份尺寸 —— 别再各抄一遍，
     * 抄出来的两份迟早一个 15 sp 一个 14 sp。</p>
     */
    public static android.view.View cardRow(android.content.Context c, CharSequence title,
                                            CharSequence sub,
                                            final android.view.View.OnClickListener onClick) {
        android.widget.LinearLayout row = new android.widget.LinearLayout(c);
        row.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = dp(c, 12);
        row.setPadding(pad, pad, pad, pad);
        android.widget.TextView t = new android.widget.TextView(c);
        t.setText(title);
        t.setTextSize(15);
        t.setTextColor(c.getResources().getColor(R.color.fg));
        row.addView(t);
        if (sub != null && sub.length() > 0) {
            android.widget.TextView s = new android.widget.TextView(c);
            s.setText(sub);
            s.setTextSize(12);
            s.setTextColor(c.getResources().getColor(R.color.fg_muted));
            row.addView(s);
        }
        if (onClick != null) {
            row.setOnClickListener(onClick);
            android.util.TypedValue tv = new android.util.TypedValue();
            if (c.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) {
                row.setBackgroundResource(tv.resourceId);
            }
        }
        return row;
    }

    /** 卡片正文里的一段灰字说明（卡片开头那几句；与 {@link #cardRow} 同一套边距）。 */
    public static android.widget.TextView cardNote(android.content.Context c, CharSequence text) {
        android.widget.TextView v = new android.widget.TextView(c);
        v.setText(text);
        v.setTextSize(12);
        v.setTextColor(c.getResources().getColor(R.color.fg_muted));
        int pad = dp(c, 12);
        v.setPadding(pad, pad, pad, pad);
        v.setLineSpacing(dp(c, 4), 1f);
        return v;
    }

    /** dp → px（卡片正文那些行是代码里搭的，没有 resource 可量）。 */
    private static int dp(android.content.Context c, int v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    /** 设置页下拉行的候选：{@code labels} 与 {@code checked}（-1 = 没有选中项）。 */
    public static final class DropdownSpec {
        public final CharSequence[] labels;
        public final int checked;

        public DropdownSpec(CharSequence[] labels, int checked) {
            this.labels = labels == null ? new CharSequence[0] : labels;
            this.checked = checked;
        }
    }

    /** 每次点开下拉时现算候选（语言包名字会跟着"装没装"变）。 */
    public interface DropdownSource { DropdownSpec get(); }

    public interface OnPick { void onPick(int index); }

    /**
     * 设置页：绑定一个「下拉行」（layout/row_action.xml）。
     *
     * <p>点行 ⇒ 在行下面弹一个无标题、无取消按钮的列表 ⇒ 点一项就回调（先关列表再回调）。
     *
     * <p>★ 用 {@link android.widget.ListPopupWindow} 而不是 {@code Spinner}：
     *   Spinner 在**初次布局**时就会回调一次 {@code onItemSelected}，主题 / 语言 / 方向
     *   这几行会因此误 {@code recreate()}。ListPopupWindow 只在真的点开时才有动作。
     * <p>★ 候选为空（比如一个槽都没有）时**不弹** —— 弹个空框比没反应更让人困惑。
     */
    public static void bindDropdownRow(final android.view.View root, int rowId,
                                       int iconRes, int titleRes,
                                       final DropdownSource src, final OnPick onPick) {
        final android.view.View row = root.findViewById(rowId);
        ((android.widget.ImageView) row.findViewById(R.id.act_icon)).setImageResource(iconRes);
        ((android.widget.TextView) row.findViewById(R.id.act_title))
                .setText(Trans.get(root.getContext(), titleRes));
        final android.widget.ImageView chevron =
                (android.widget.ImageView) row.findViewById(R.id.act_chevron);
        // 原位选值 ⇒ 箭头朝下（与"点开是另一页"的 `>` 区分开；开关行则根本没有箭头）。
        if (chevron != null) chevron.setRotation(90f);
        row.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) {
                DropdownSpec spec = src == null ? null : src.get();
                if (spec == null || spec.labels.length == 0) return;
                showDropdown(row.getContext(), row, spec, onPick);
            }
        });
    }

    /** 行下拉的实现体（只有一个 call site，单独抽出来只为一处能读完）。 */
    private static void showDropdown(final android.content.Context c, final android.view.View anchor,
                                     final DropdownSpec spec, final OnPick onPick) {
        final android.widget.ListPopupWindow pop = new android.widget.ListPopupWindow(c);
        pop.setAnchorView(anchor);
        pop.setModal(true);
        pop.setInputMethodMode(android.widget.ListPopupWindow.INPUT_METHOD_NOT_NEEDED);
        int w = anchor.getWidth();
        if (w > 0) pop.setWidth(w);
        pop.setBackgroundDrawable(c.getDrawable(R.drawable.popup_bg));
        final int accent = c.getResources().getColor(R.color.accent, c.getTheme());
        final int normal = c.getResources().getColor(R.color.fg, c.getTheme());
        pop.setAdapter(new android.widget.BaseAdapter() {
            @Override public int getCount() { return spec.labels.length; }
            @Override public Object getItem(int position) { return spec.labels[position]; }
            @Override public long getItemId(int position) { return position; }
            @Override public android.view.View getView(int position, android.view.View convertView,
                                                       android.view.ViewGroup parent) {
                android.widget.TextView tv = (android.widget.TextView) android.view.LayoutInflater
                        .from(c).inflate(R.layout.item_dropdown, parent, false);
                tv.setText(spec.labels[position]);
                tv.setTextColor(position == spec.checked ? accent : normal);
                return tv;
            }
        });
        pop.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> p, android.view.View v,
                                              int position, long id) {
                // ★ 先关再回调：回调里很可能要 recreate()，popup 挂着会跟着旧窗口一起漏。
                pop.dismiss();
                if (onPick != null) onPick.onPick(position);
            }
        });
        pop.show();
    }

    /**
     * ★★ 这个 Activity 是不是已经"死了"（正在退出 **或** 已被销毁）。
     *
     * 用途只有一个：**后台任务完成 → `runOnUiThread` 里弹窗/更新 View 之前**先判它，
     * 为 true 就直接 `return`。
     *
     * 为什么必须有它（2026-10-04 修，P1）：那种收尾方式是**唯一会直接崩**的一种 ——
     * `new AlertDialog.Builder(已销毁的 Activity).show()` 会抛
     * `WindowManager$BadTokenException: ... is your activity running?`，主进程直接闪退
     * （而本工程又没有全局未捕获处理器，崩了不留任何文件）。
     *
     * 🔴 **两样都要判，缺一个都挡不住**：转屏走的是"销毁旧实例 + 建新实例"，
     *   那一刻用户并没有退出 ⇒ **`isFinishing()` 是 `false`**，只有 `isDestroyed()` 为 true。
     *   本工程原有的几处判据（MapsActivity / SlotActivity / SettingsActivity）恰好**只判了
     *   isFinishing** —— 对"更新一行文字"够用（`setText` 不会崩），对"弹新窗口"不够。
     *
     * ⚠️ 代价要知道：判死之后那句提示就**不显示了**（用户转屏期间任务跑完 ⇒ 看不到结果）。
     *   这比闪退好，但不是"把结果补给他" —— 要后者得另做一套"挂起消息"机制。
     */
    public static boolean dead(android.app.Activity a) {
        return a == null || a.isFinishing() || a.isDestroyed();
    }

    /**
     * ★★ 把一个搜索框接上（**四个列表页共用**：模组 / 地图 / 蓝图 / 存档，2026-10-07 第 122 轮）。
     *
     * <p>它做三件事，顺序**不能换**：
     * <ol>
     *   <li>`setText(初始词)` —— 转屏恢复时框里也要有那几个字（否则用户看到的是"我打的字没了"，
     *       而日志里什么都不会有；模组页当初就是这么修的）；</li>
     *   <li>光标移到末尾（否则恢复后光标停在开头，接着打字是**从中间插**）；</li>
     *   <li>**最后**才挂 `TextWatcher` —— 反过来的话第 ① 步会立刻触发一次回调，
     *       而那时页面往往还没扫完（`mItems == null`），属于白跑一次（不崩，但没必要）。</li>
     * </ol>
     *
     * @param onChange 每一次输入之后要做的事（各页面自己去读框里的文字再重建列表）
     */
    public static void bindSearch(final android.widget.EditText e, String initial,
                                  final Runnable onChange) {
        if (e == null) return;
        if (initial != null && !initial.isEmpty()) {
            e.setText(initial);
            e.setSelection(e.getText().length());
        }
        e.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override public void afterTextChanged(android.text.Editable s) {
                // ★ 第 297 轮：搜索框彩蛋 —— 整串正好是关键词时弹一句；第 300 轮起关键词与文案
                //   都来自 content.json（这里不再有字面量）。判据只认整串（见 ListQuery.isEggQuery），
                //   所以"42 号图"这种正常搜索不会被打扰；转屏恢复是"先 setText 再挂 watcher"，不补弹。
                Content content = Content.get(e.getContext());
                if (content != null && content.eggs != null
                        && ListQuery.isEggQuery(s, content.eggs.searchToken)) {
                    String msg = content.format(e.getContext(), content.eggs.searchToast,
                            content.eggs.searchToken);
                    if (msg.length() > 0) {
                        android.widget.Toast.makeText(e.getContext(), msg,
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                }
                if (onChange != null) onChange.run();
            }
        });
    }

    /**
     * ★ 当前进程是不是**主进程**（不是 `:game` 子进程）。
     *
     * 为什么需要它：`LauncherApp.onCreate` 在**两个进程各跑一次**（工程头注释就写着这条），
     * 而有些"只该在主进程做"的事（例如 {@link Crash} 装未捕获处理器 —— `:game` 里那是游戏的进程，
     * 它有自己的崩溃转储）必须先问一句"我是谁"。
     *
     * 判据：主进程的名字**就是包名本身**；`:game` 进程是 `包名:game`。
     * ⚠️ `Application.getProcessName()` 是 **API 28+**，minSdk 26 要在旧机上回落读
     *   `/proc/self/cmdline`；两者都拿不到时**当主进程**处理（宁可多装一次，也别漏装）。
     */
    public static boolean isMainProcess(android.content.Context ctx) {
        String p = processName();
        return p.isEmpty() || p.equals(ctx.getPackageName());
    }

    /**
     * **当前进程名**（`pkg` / `pkg:game` / `pkg:probe` / 将来的 `pkg:game0`…）。
     *
     * <p>实现与 {@link #isMainProcess} 原来那段一字不差，抽出来是给
     * {@link Instances#publish} 用（登记项要记进程名，读侧靠它防 pid 复用）。
     *
     * @return 取不到时返回空串（**不要**当"主进程"—— 那是 isMainProcess 的兜底语义，
     *         这里只诚实地说"不知道"）
     */
    public static String processName() {
        String p = null;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                p = android.app.Application.getProcessName();
            }
        } catch (Throwable ignored) {
        }
        if (p == null || p.isEmpty()) {
            java.io.InputStream in = null;
            try {
                in = new java.io.FileInputStream("/proc/self/cmdline");
                byte[] b = new byte[160];
                int n = in.read(b);
                if (n > 0) {
                    int e = 0;
                    while (e < n && b[e] != 0) e++;
                    p = new String(b, 0, e, "UTF-8");
                }
            } catch (Throwable ignored) {
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return p == null ? "" : p;
    }

    public static String readText(File f) throws IOException {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), "UTF-8"));
        try {
            String line;
            while ((line = r.readLine()) != null) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
        } finally {
            r.close();
        }
        return sb.toString();
    }

    /** 原子写：先写 .tmp 再改名（对齐桌面版 atomic_write_text，绝不让读者看到半个文件） */
    public static void atomicWriteText(File f, String text) throws IOException {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        Writer w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8");
        try {
            w.write(text);
        } finally {
            w.close();
        }
        if (!tmp.renameTo(f)) {
            // 目标已存在时部分文件系统拒绝覆盖式 rename：退化为删了再改
            if (f.exists() && !f.delete()) {
                throw new IOException("cannot replace " + f);
            }
            if (!tmp.renameTo(f)) {
                throw new IOException("rename failed: " + tmp + " -> " + f);
            }
        }
    }

    /**
     * 相对路径（"条目名"）：返回 `f` 相对基准目录 `base` 的路径，统一用 `/` 分隔。
     *
     * ★ 唯一实现 —— {@link Exporter} 的 zip 条目名与 {@link Backup} 的清单 rel
     *   都走这里。以前是两份（`Exporter.relOf` / `Backup.rel`）且**内容不一致**。
     *
     * ⚠️ 两条兜底都**别删**（F19 的由来）：
     *   · `f` 就是 `base` 本身 ⇒ 差集是空串 ⇒ 返回 `f.getName()`；
     *   · `f` 不在 `base` 之下 ⇒ **返回 `f.getName()` 而不是原样绝对路径**。
     *     少了第一条时 `Backup.rel` 会返回 **空串**，而 `new File(root, "")` 会被
     *     Java 规范化成 `root` **自己** ⇒ 清单里写出 `"settings.bin/"` 这种带尾斜杠的
     *     条目、恢复时试图把文件写到目录路径上 —— 靠"File 丢掉尾部分隔符"侥幸能用，
     *     **没有任何症状**，只会在换了 JDK / 改了调用方式后突然变成硬失败。
     *     第二条是防"绝对路径漏进清单"：清单里的 rel 会被 `new File(dstRoot, rel)` 直接
     *     拼成写入目标 ⇒ 绝对路径意味着**写到槽目录外面去**。宁可退化成重名，也不越界。
     */
    public static String relOf(File base, File f) {
        String root = base.getAbsolutePath();
        String p = f.getAbsolutePath();
        String s = p;
        if (p.startsWith(root)) {
            s = p.substring(root.length());
            while (s.startsWith(File.separator)) s = s.substring(1);
        } else {
            return f.getName();
        }
        s = s.replace(File.separatorChar, '/');
        return s.isEmpty() ? f.getName() : s;
    }

    /**
     * 把流整个搬进一个文件（**只搬字节**：临时名 / 改名 / 校验都由调用方决定）。
     *
     * ★ 为什么新代码一律走这里：本工程原先有 4 处各写一遍的流拷贝
     *   （`Importer` / `Msav` / `SlotZip` / `Backup.copyRecursive`），
     *   每一处的缓冲区大小、异常处理、计数口径都略有差别 —— 又一次"同一件事多份实现"。
     *   老的 4 处**这轮不动**（动它们要重跑各自的自检），但新增调用方只走这一处。
     *
     * @return 写入的字节数
     */
    public static long copyStream(java.io.InputStream in, File dst) throws IOException {
        File p = dst.getParentFile();
        if (p != null && !p.exists() && !p.mkdirs()) throw new IOException("建目录失败：" + p);
        FileOutputStream out = new FileOutputStream(dst);
        long total = 0;
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
            }
            out.flush();
        } finally {
            out.close();
        }
        return total;
    }

    /** 文件 → 文件（同上，只是省得调用方自己开流） */
    public static long copyFile(File src, File dst) throws IOException {
        FileInputStream in = new FileInputStream(src);
        try {
            return copyStream(in, dst);
        } finally {
            in.close();
        }
    }

    public static String md5(File f) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            } finally {
                in.close();
            }
            StringBuilder sb = new StringBuilder(32);
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "?";
        }
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double v = bytes;
        String[] units = {"KB", "MB", "GB"};
        int i = -1;
        do { v /= 1024.0; i++; } while (v >= 1024 && i < units.length - 1);
        return String.format(java.util.Locale.US, "%.1f %s", v, units[i]);
    }
}
