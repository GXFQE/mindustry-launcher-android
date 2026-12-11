package io.mdt.launcher;

import android.app.Activity;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.mdt.launcher.api.ItemInfo;

/**
 * **v25 结果层**：插件注入的筛选 / 排序，**四个列表页共用这一份实现**（2026-10-27 第 280 轮统一）。
 *
 * <p>背景：v25（第 229 轮）只给模组页做了这一层，而且结果按 {@code ItemInfo.path} 回传 ——
 * 游戏自带图 / 模组自带图在 APK、zip 里，{@code path == null} ⇒ 那类条目会被静默丢掉。
 * 四个列表页（模组 / 存档 / 地图 / 蓝图）的「筛选与排序」是同一件事，所以这里只留一份：
 *
 * <ol>
 *   <li><b>身份</b>（{@link #idOf}）：槽内文件 = 绝对路径；包内条目 = {@code 容器绝对路径!/条目}。
 *       两处算出来必须逐字相同 —— 插件拿到的 {@link ItemInfo} 与页面自己那份（{@code Maps.Item}
 *       之类）各算各的，差一个字就会"筛完一条不剩"。</li>
 *   <li><b>应用</b>（{@link #applyFilter} / {@link #applySort}）：纯函数，不改入参。
 *       排序里**没点到名的条目排最后**（插件只认识一部分条目时不能把它们弄丢）。</li>
 *   <li><b>取数</b>（{@link #pick}）：打开插件会话 →（v33）插件要的话先弹**第二级选择卡** → 弹进度卡、
 *       后台跑一遍 → 回 UI 线程交结果。（四页同一份）</li>
 *   <li><b>菜单行</b>（{@link #choices}）：把这一页声明的插件筛选 / 排序变成"标签 + 点下去做什么"。</li>
 * </ol>
 *
 * <p>★ 只在用户选中那一项时算一次，结果由页面**缓存成身份集合 / 顺序**，别塞进每次
 * {@code rebuildList()}（打字搜索会卡）。
 *
 * <p>★ 本文件的字符串字面量一律 ASCII（门禁 SRC-02）。
 */
final class PluginPicks {

    /** 包内条目的身份分隔符：`<容器绝对路径>!/<条目名>` */
    static final String SEP = "!/";

    private PluginPicks() { }

    /** 一项的稳定身份：槽内文件 = 绝对路径；包内条目 = `容器!/条目`；都没有 = 空串。 */
    static String idOf(ItemInfo it) {
        if (it == null) return "";
        if (it.path != null && !it.path.isEmpty()) return it.path;
        return idOf(null, it.container == null ? null : new File(it.container), it.entry);
    }

    /**
     * 同上，给页面自己的条目类型用（{@code Maps.Item} / {@code Blueprints.Item} 都只有这三样）。
     * ★ 与 {@link #idOf(ItemInfo)} 必须逐字相同（自检钉着这一条）。
     */
    static String idOf(File file, File container, String entry) {
        if (file != null) return file.getAbsolutePath();
        if (container != null && entry != null && !entry.isEmpty()) {
            return container.getAbsolutePath() + SEP + entry;
        }
        return "";
    }

    /** 页面把"我这一项的身份"告诉共用层（每种条目一个）。 */
    interface IdOf<T> {
        String idOf(T item);
    }

    /**
     * 第 286 轮：**这一页现在看得见哪几项**（身份 + 有没有开筛选）。
     *
     * <p>用途：插件调 {@code pickContent} 让用户勾选时，宿主把"当前筛选结果"当**默认勾选** ——
     * 用户刚筛出 16 张、点「导出统计…」，不该再让它从 114 张里重新挑一遍
     * （用户 2026-10-28：「筛选是不是可以作用于导出统计」）。</p>
     *
     * <p>没开筛选时**不预勾**（原来是"一个都不勾"，保持原样）；换页 / 退出不管 —— 身份对不上的
     * id 在勾选那一步自然被忽略。</p>
     */
    private static final Map<String, List<String>> VIEW_IDS = new HashMap<String, List<String>>();
    private static final Map<String, Boolean> VIEW_FILTERED = new HashMap<String, Boolean>();

    /** 页面重画完调一次：把当前可见那几项的身份登记下来（`filtered` = 这一屏是不是筛过的）。 */
    static void noteView(String page, String slot, List<String> ids, boolean filtered) {
        if (page == null || slot == null) return;
        String k = page + "/" + slot;
        VIEW_IDS.put(k, ids == null ? new ArrayList<String>() : new ArrayList<String>(ids));
        VIEW_FILTERED.put(k, Boolean.valueOf(filtered));
    }

    /** 这一页**筛过且看得见**的那几项（没筛过 / 没登记 ⇒ 空表 = 不预勾）。 */
    static List<String> viewIds(String page, String slot) {
        if (page == null || slot == null) return Collections.emptyList();
        String k = page + "/" + slot;
        Boolean f = VIEW_FILTERED.get(k);
        if (f == null || !f.booleanValue()) return Collections.emptyList();
        List<String> ids = VIEW_IDS.get(k);
        return ids == null ? Collections.<String>emptyList() : ids;
    }

    /** 结果回给页面的那一边（在 UI 线程调用）。{@code key} = 选中的那一条 `pluginId/itemId`。 */
    interface Sink {
        /**
         * 插件筛选通过的条目身份。
         *
         * <p>{@code ids == null} = **这一维不筛**（用户在多选卡里一个都没勾，第 418 轮）；
         * 空集 = 一条都不通过（插件真的筛掉了全部）。两者不是一回事，页面要分开处理。</p>
         */
        void onPluginFilter(String key, Set<String> ids);

        /** 插件给的顺序（同一份清单的身份；空 = 插件没给顺序）。 */
        void onPluginSort(String key, List<String> ids);
    }

    /** 只留 {@code keep} 里点名的条目；{@code keep == null} = 没开筛选（原表返回）。 */
    static <T> List<T> applyFilter(List<T> items, Set<String> keep, IdOf<T> idOf) {
        if (items == null) return new ArrayList<T>();
        if (keep == null) return new ArrayList<T>(items);
        List<T> out = new ArrayList<T>(items.size());
        for (T it : items) {
            if (it == null) continue;
            String id = idOf == null ? "" : idOf.idOf(it);
            if (id != null && !id.isEmpty() && keep.contains(id)) out.add(it);
        }
        return out;
    }

    /**
     * 第 292 轮：**多个插件筛选同时生效**（「且」的关系）。
     *
     * <p>用户 2026-10-28：「要不全随便选（可以加个冲突机制），要不只能选择一个」—— 选了"全随便选"：
     * 每条插件筛选各自管一个身份集合，逐条取交集。冲突不需要另外处理：交集为空就是
     * 「没有符合条件的地图」，页面本来就会那么说。</p>
     *
     * @param keep 插件条目 key → 它放行的身份；空表 ⇒ 没开插件筛选
     */
    static <T> List<T> applyFilters(List<T> items, Map<String, Set<String>> keep, IdOf<T> idOf) {
        List<T> out = new ArrayList<T>(items == null ? Collections.<T>emptyList() : items);
        if (keep == null || keep.isEmpty()) return out;
        for (Set<String> one : keep.values()) {
            out = applyFilter(out, one, idOf);
            if (out.isEmpty()) return out;
        }
        return out;
    }

    /**
     * 按插件给的顺序重排（**稳定**：同名次保持原顺序；没点到名的排最后）。
     *
     * <p>{@code order == null} / 空表 / 只有一个元素 ⇒ 原表返回（插件没给顺序 = 不动，
     * 不能因为"它只认识三张图"就把别的图挪到后面再重新排一遍）。
     */
    static <T> List<T> applySort(List<T> items, List<String> order, IdOf<T> idOf) {
        List<T> out = new ArrayList<T>(items == null ? Collections.<T>emptyList() : items);
        if (order == null || order.isEmpty() || out.size() < 2) return out;
        final java.util.Map<String, Integer> rank = new java.util.HashMap<String, Integer>();
        for (int i = 0; i < order.size(); i++) {
            String id = order.get(i);
            if (id != null && !id.isEmpty() && !rank.containsKey(id)) rank.put(id, Integer.valueOf(i));
        }
        if (rank.isEmpty()) return out;
        final int missing = order.size();
        final IdOf<T> key = idOf;
        Collections.sort(out, new Comparator<T>() {
            @Override public int compare(T a, T b) {
                Integer ra = key == null ? null : rank.get(key.idOf(a));
                Integer rb = key == null ? null : rank.get(key.idOf(b));
                int va = ra == null ? missing : ra.intValue();
                int vb = rb == null ? missing : rb.intValue();
                return va < vb ? -1 : (va > vb ? 1 : 0);
            }
        });
        return out;
    }

    /**
     * 一行「插件注入的筛选 / 排序」。
     *
     * <p>第 456 轮起宿主只画两样：这行是普通行还是带详情行（{@link #detail} 非 null ⇒ 带详情），
     * 以及选中时做什么。{@code run} 管选中（含"再点一次 = 取消"），{@code detail} 只负责
     * 「详情」按钮 —— 由插件自己开第二级页，不再靠"点勾选框立刻关框执行"那条老路。</p>
     */
    static final class Choice {
        final String label;
        final Runnable run;
        /** 有第二级时点「详情」做什么（只跑插件，不带"再点一次 = 取消"）；null = 这行没有详情。 */
        final Runnable detail;
        final String key;
        final boolean active;

        Choice(String label, Runnable run, Runnable detail, String key, boolean active) {
            this.label = label == null ? "" : label;
            this.run = run;
            this.detail = detail;
            this.key = key;
            this.active = active;
        }
    }

    /**
     * 这一页在「筛选与排序」里该多出哪几行（插件排序 → 插件筛选，与模组页原来的顺序一致）。
     *
     * <p>★ 第 282 轮：选中且**选过第二级**的那一条会把选中的名字缀在标题后面
     * （「只看含某矿的图…（钨）」）—— 不然打勾只说明"筛过"，看不出筛的是哪一矿。</p>
     *
     * <p>★ 第 292 轮：**插件筛选可以多条同时生效**（「且」）。点一条已经生效的 = **取消它**
     * （{@code off} 回调让页面把那条从表里删掉），点没生效的 = 跑一遍加进来。
     * 排序仍是单选：点已生效的那条同样取消（回到宿主排序）。</p>
     *
     * @param sort         true = 排序那一类，false = 筛选那一类
     * @param currentKey   排序当前选中的 `pluginId/itemId`（打勾用；null = 没选）
     * @param activeFilter 筛选当前生效的 keys（可以多个）
     * @param off          点"已经生效"那一条时做什么（传 null = 不许取消）
     */
    static List<Choice> choices(final Activity a, String page, String slot, boolean sort,
                                String currentKey, final Set<String> activeFilter,
                                final Off off, final Sink sink) {
        List<Choice> out = new ArrayList<Choice>();
        if (a == null || page == null) return out;
        for (final PluginViews.View v : PluginViews.of(a, page,
                sort ? Extensions.SLOT_SORT : Extensions.SLOT_FILTER)) {
            final boolean on = sort ? v.key().equals(currentKey)
                    : (activeFilter != null && activeFilter.contains(v.key()));
            String chosen = on ? chosenLabel(page, v.key()) : null;
            // ★ 第 456 轮：标签不再带「✓ 」前缀 —— 选中由单选 / 复选控件本身表达。
            String label = v.title();
            if (chosen != null && !chosen.isEmpty()) label += "（" + chosen + "）";
            final String key = v.key();
            if (v.detail()) warm(a, page, slot, v);
            out.add(new Choice(label, new Runnable() {
                @Override public void run() {
                    if ((sort ? v.key().equals(currentKey)
                            : (activeFilter != null && activeFilter.contains(v.key())))
                            && off != null) {
                        off.off(v.key(), sort);      // 已经生效 ⇒ 这一点是"取消"
                        return;
                    }
                    pick(a, page, slot, v, sort, sink);
                }
            }, v.detail() ? new Runnable() {
                @Override public void run() {
                    pick(a, page, slot, v, sort, sink);
                }
            } : null, key, on));
        }
        return out;
    }

    /**
     * 预暖：带「详情」的插件行在框打开时先跑一次「取清单 + 开会话 + options()」，
     * 把 dex 与内容表（mapstats 那种要备内容表的插件）提前备好；用户点详情时只剩列名字。
     * 每个「页 / 条目」一次，进程内有效。
     */
    private static final Set<String> WARMED = new HashSet<String>();

    private static void warm(final Activity a, final String page, final String slot,
                             final PluginViews.View v) {
        final String k = page + "/" + v.key();
        synchronized (WARMED) {
            if (WARMED.contains(k)) return;
            WARMED.add(k);
        }
        new Thread(new Runnable() {
            @Override public void run() {
                PluginViews.Session s = null;
                try {
                    java.util.List<ItemInfo> items = PluginData.pageItems(a, page, slot, null);
                    s = PluginViews.Session.open(a, v, items, page, slot);
                    if (s != null) s.options();
                } catch (Throwable ignored) {
                } finally {
                    if (s != null) try { s.close(); } catch (Throwable ignored) { }
                }
            }
        }, "plugin-warm").start();
    }

    /** 点了一条**已经生效**的插件条目（第 292 轮：再点一次 = 取消）。 */
    interface Off {
        void off(String key, boolean sort);
    }

    /** 上次在第二级卡里选的名字（按"页 + 插件条目"记；进程内有效，选一次更新一次）。 */
    private static final Map<String, String> CHOSEN = new HashMap<String, String>();
    /** 多选第二级上次勾了哪些（按标签）；没有记录 = 全勾。空集 = 一项都没勾（= 一条都不留）。 */
    private static final Map<String, java.util.Set<String>> CHOSEN_MULTI = new HashMap<String, java.util.Set<String>>();

    /** 选过的名字要跨进程活下来（「确定后再打开」不能又变回全勾）。 */
    private static android.content.SharedPreferences prefs(Activity a) {
        return a.getSharedPreferences("mdt-plugin-picks", android.content.Context.MODE_PRIVATE);
    }

    private static void saveChosen(Activity a, String page, String key, String label) {
        CHOSEN.put(page + "/" + key, label == null ? "" : label);
        try { prefs(a).edit().putString("s/" + page + "/" + key, label == null ? "" : label).apply(); }
        catch (Throwable ignored) { }
    }

    private static String loadChosen(Activity a, String page, String key) {
        String k = page + "/" + key;
        if (CHOSEN.containsKey(k)) return CHOSEN.get(k);
        try {
            String v = prefs(a).getString("s/" + k, null);
            if (v != null) { CHOSEN.put(k, v); return v; }
        } catch (Throwable ignored) { }
        return null;
    }

    private static void saveMulti(Activity a, String page, String key, java.util.Set<String> names) {
        CHOSEN_MULTI.put(page + "/" + key, new java.util.LinkedHashSet<String>(names));
        try {
            prefs(a).edit().putString("m/" + page + "/" + key,
                    joined(names)).apply();
        } catch (Throwable ignored) { }
    }

    private static String joined(java.util.Collection<String> names) {
        StringBuilder sb = new StringBuilder();
        for (String one : names) {
            if (one == null || one.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\u0001');
            sb.append(one);
        }
        return sb.toString();
    }

    private static java.util.Set<String> loadMulti(Activity a, String page, String key) {
        String k = page + "/" + key;
        if (CHOSEN_MULTI.containsKey(k)) return CHOSEN_MULTI.get(k);
        try {
            String v = prefs(a).getString("m/" + k, null);
            if (v != null) {
                java.util.Set<String> out = new java.util.LinkedHashSet<String>();
                if (!v.isEmpty()) for (String one : v.split("\u0001")) if (!one.isEmpty()) out.add(one);
                CHOSEN_MULTI.put(k, out);
                return out;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static String chosenLabel(String page, String key) {
        return CHOSEN.get(page + "/" + key);
    }

    /**
     * 跑一次注入：取清单 → 打开插件会话 →（插件要的话）先让用户选一项 → 跑到进度卡 → 回 UI 交结果。
     *
     * <p>★ 第 282 轮（v33）：插件可以声明 `options()` / `choose(int)`，宿主就用**第二级卡片**问用户
     * （例如"要看哪一矿"）。取消 / 返回键 ⇒ 插件会话直接关掉，页面一个字节都不动。</p>
     *
     * <p>页面不在 / 插件不在 / 插件抛异常都**不崩**：插件那边返回空集或原顺序，页面照常重画
     * （与 {@link PluginViews} 的约定一致）。</p>
     */
    static void pick(final Activity a, final String page, final String slot,
                     final PluginViews.View v, final boolean sort, final Sink sink) {
        if (a == null || v == null || sink == null) return;
        final String key = v.key();
        final String title = v.title();
        // ① 后台：清单（可能要扫 APK）+ 打开会话（加载 dex）+ 问它"要不要先选一项"
        new Thread(new Runnable() {
            @Override public void run() {
                final List<ItemInfo> items;
                final PluginViews.Session s;
                final String[] opts;
                try {
                    items = PluginData.pageItems(a, page, slot, null);
                    s = PluginViews.Session.open(a, v, items, page, slot);
                    opts = s == null ? null : s.options();
                } catch (Throwable t) {
                    return;
                }
                if (s == null) return;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (Util.dead(a)) { s.close(); return; }
                        if (opts != null && opts.length > 0) {
                            ask(a, page, title, opts, s, items, sort, key, sink);
                        } else {
                            compute(a, s, items, null, sort, key, sink);
                        }
                    }
                });
            }
        }, "plugin-pick-open").start();
    }

    /**
     * 第二级：插件给的选项（比如"哪一矿"）。取消 / 返回键 ⇒ 关会话、什么都不动。
     *
     * <p>第 295 轮（v36）：插件声明 `multi()` ⇒ 走**勾选框**（与「来源 / 类型」同一套控件），
     * 勾几个回传几个；否则仍是单选列表（点一下就走）。</p>
     */
    private static void ask(final Activity a, final String page, String title, final String[] opts,
                            final PluginViews.Session s, final List<ItemInfo> items,
                            final boolean sort, final String key, final Sink sink) {
        if (s.multi()) {
            askMulti(a, page, title, opts, s, items, sort, key, sink);
            return;
        }
        int preset = -1;
        String last = loadChosen(a, page, key);
        if (last != null) {
            for (int i = 0; i < opts.length; i++) if (last.equals(opts[i])) preset = i;
        }
        FilterPick.single(a, title, opts, preset, new FilterPick.OnPick() {
            @Override public void onPick(java.util.List<Integer> indexes) {
                int which = indexes == null || indexes.isEmpty() ? -1 : indexes.get(0).intValue();
                if (which >= 0 && which < opts.length) {
                    saveChosen(a, page, key, opts[which]);
                }
                compute(a, s, items, new int[]{ which }, sort, key, sink);
            }
        }, new Runnable() {
            @Override public void run() { s.close(); }
        });
    }

    /** 多选那一版（第 295 轮）：勾选框列表，确定（N）；取消 ⇒ 关会话、什么都不动。 */
    private static void askMulti(final Activity a, final String page, String title,
                                 final String[] opts, final PluginViews.Session s,
                                 final List<ItemInfo> items, final boolean sort,
                                 final String key, final Sink sink) {
        java.util.Set<String> remembered = loadMulti(a, page, key);
        final boolean[] preset = new boolean[opts.length];
        java.util.Arrays.fill(preset, true);       // 没选过 / 记的名字一个都对不上 = 全勾
        if (remembered != null && !remembered.isEmpty()) {
            boolean any = false;
            for (int i = 0; i < opts.length; i++) preset[i] = remembered.contains(opts[i]);
            for (boolean b : preset) if (b) { any = true; break; }
            if (!any) java.util.Arrays.fill(preset, true);
        } else if (remembered != null) {
            java.util.Arrays.fill(preset, false);  // 上次一个都没勾 ⇒ 这次也全不勾
        }
        FilterPick.multi(a, title, opts, preset,
                R.string.list_filter_ok_fmt, new FilterPick.OnPick() {
                    @Override public void onPick(java.util.List<Integer> idx) {
                        int[] which = new int[idx == null ? 0 : idx.size()];
                        for (int i = 0; i < which.length; i++) {
                            which[i] = idx.get(i).intValue();
                        }
                        java.util.List<String> names = new java.util.ArrayList<String>();
                        for (int i : which) {
                            if (i >= 0 && i < opts.length) names.add(opts[i]);
                        }
                        saveMulti(a, page, key, new java.util.LinkedHashSet<String>(names));
                        saveChosen(a, page, key, names.isEmpty()
                                ? Trans.get(a, R.string.list_filter_none)
                                : ListQuery.joinFmt(names, Trans.get(a, R.string.list_filter_pair_fmt)));
                        compute(a, s, items, which, sort, key, sink);
                    }
                }, new Runnable() {
                    @Override public void run() { s.close(); }
                });
    }

    /** 进度卡 + 后台跑一遍 + 回 UI 交结果。{@code which != null} = 先把用户的选择交给插件。 */
    private static void compute(final Activity a, final PluginViews.Session s,
                            final List<ItemInfo> items, final int[] which,
                            final boolean sort, final String key, final Sink sink) {
        final CardStack progress = new CardStack(a);
        progress.replace(Trans.get(a, R.string.mods_filter_plugin_wait), "");
        new Thread(new Runnable() {
            @Override public void run() {
                final Set<String> keep = new LinkedHashSet<String>();
                final List<String> order = new ArrayList<String>();
                // 多选卡里一个都没勾 = 要求"一条都不通过"（`choose(空)` 的契约），
                //   不是"这一维不筛"——不选 ≠ 全选。
                try {
                    if (which != null) s.choose(which);
                    if (sort) order.addAll(s.sorted());
                    else keep.addAll(s.accepted());
                } catch (Throwable ignored) {
                    // 插件坏了 ⇒ 当没选（排序 = 原顺序；筛选 = 空集，页面会显示"筛完一条不剩"）
                } finally {
                    s.close();
                }
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try {
                            progress.dismiss();
                        } catch (Throwable ignored) { }
                        if (Util.dead(a)) return;
                        if (sort) sink.onPluginSort(key, order);
                        else sink.onPluginFilter(key, keep);
                    }
                });
            }
        }, "plugin-pick-run").start();
    }

}
