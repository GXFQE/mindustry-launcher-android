package io.mdt.launcher;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

/**
 * 蓝图列表页（F22 第一步，2026-10-05 第 109 轮）：从槽二级页面的「蓝图」进来。
 *
 * <h3>这一页解决什么</h3>
 * 蓝图是**槽自己的数据**（`<槽>/schematics/`，游戏 `schematicDirectory`），加上**已启用模组**
 * 自带的那些。在启动器里能列出来之后，才有"开游戏之前先看一眼这蓝图缺不缺件"这件事
 * —— 而缺件在游戏里是**静默**的（认不出的方块直接当空气，贴出来才发现少东西）。
 *
 * <h3>形状</h3>
 * 表头（本槽 N · 模组自带 M）+ 卡片列表（名字 / 尺寸·瓦片·分类，缺件时多一行警告）+ 空态。
 * 点一条进 {@link BlueprintDetailActivity}（**独立页面**：弹窗属于发起它的页面，关掉会落到上一级）。
 *
 * 🔴 两条工程硬规矩：
 *   · **必须继承 {@link BaseActivity}** —— 深浅色的唯一生效点（写成 `extends Activity` 时
 *     用户设的主题对本页完全无效，且不崩不报错，自检 ㊱ 会拦）；
 *   · 根节点带 `@+id/root` + `Util.applySystemInsets(root)` —— 否则整页被状态栏/顶栏盖住（自检 ㉛）。
 *   · 后台任务收尾一律先 `Util.dead(this)`（转屏时 `isFinishing()` 是 false，只判它挡不住）。
 */
public class BlueprintsActivity extends BaseActivity {

    /** v24（第 226 轮）：本页的插件挂载点（content / action / section 统一由 BaseActivity 挂）。 */
    @Override protected String pluginPageId() { return Extensions.PAGE_BLUEPRINTS; }

    @Override protected String pluginSlot() { return mSlot; }
    /** 目标槽（本页一切以它为准，**绝不回落当前槽**） */
    public static final String EXTRA_SLOT = "slot";
    /** SAF：选一份 .msch 导进来 */
    private static final int REQ_BP_IMPORT = 72;
    /** SAF：把某一份写出去 */
    private static final int REQ_BP_EXPORT = 73;

    /**
     * SAF 的"待办目标"**必须是 static**（第 86 轮的硬规矩，见 `AGENTS.md` §五）：
     * 用户在系统选择器里时转屏 ⇒ Activity 会被销毁重建，实例字段在新实例里是 null
     * ⇒ 回调静默 return = "选完文件什么都没发生"。
     */
    private static String sImportSlot;
    private static Blueprints.Item sExportItem;
    /** 第 177 轮（杀后台 P0）：SAF 待办的磁盘表示（进程被杀后靠它恢复） */
    private static final String PEND_IMPORT = "bp.import";
    private static final String PEND_EXPORT = "bp.export";
    /** dev 口用：把"选文件"换成路径（SAF 自动化不了） */
    public static final String EXTRA_DEV_IMPORT = "dev_bp_import";

    private String mSlot;
    private List<Blueprints.Item> mItems;
    private android.view.ViewGroup mList;
    private MsavListAdapter mAdapter;
    /** 行单击（容器形态没有 `OnItemClickListener`，见 `onCreate`） */
    private MsavListAdapter.RowClick mRowClick;
    private TextView mHead, mEmpty;
    /** 已经扫过一轮（第一次 `onResume` 紧跟 `onCreate`，靠它避免开局扫两遍） */
    private boolean mScanned;

    // ── 搜索 / 排序 / 只看有问题的（2026-10-07 第 122 轮；**纯前端**，一个文件都不碰）──
    /** 转屏要恢复的三个状态（同模组页 / 地图页那条教训：不存就是"一转屏我打的字没了"） */
    private static final String STATE_QUERY = "mdt-bp-query";
    private static final String STATE_SORT = "mdt-bp-sort";
    private static final String STATE_ONLY = "mdt-bp-only";
    /** ★ 2026-10-11：新加的**来源筛**（`Blueprints.FROM_ANY` = 不筛）也要跟着转屏活下来 */
    private static final String STATE_SRC = "mdt-bp-src";
    private static final String STATE_SRC_ON = "mdt-bp-src-on";
    private String mQuery = "";
    private int mSort = ListQuery.SORT_NAME;
    private boolean mOnlyProblems;
    /** 来源筛：`FROM_ANY` / `FROM_SLOT` / `FROM_MOD`（纯前端，一个文件都不碰） */
    /**
     * 来源筛（**可多选**，第 293 轮）：空 = 全部来源；勾了几个就只看那几个（任一命中）。
     * 用户 2026-10-28：「宿主三个选项其实应该也能多选」。
     */
    private final java.util.LinkedHashSet<Integer> mSrcs = new java.util.LinkedHashSet<Integer>();
    /** 来源这一维**是否在筛**：false = 全部（空选 = 一项都不留）。 */
    private boolean mSrcOn;
    /**
     * 第 292 轮：插件注入的**筛选**（key → 它放行的身份，**可以多条同时生效**，「且」的关系）。
     *
     * <p>用户 2026-10-28：「要不全随便选…要不只能选择一个」—— 选了"全随便选"：每条筛选各管一个
     * 身份集合，逐条取交集；冲突不用特判（交集为空就是「没有符合条件的地图」）。</p>
     *
     * <p>★ 身份见 {@link PluginPicks#idOf} —— 游戏自带 / 模组自带的图在 APK、zip 里，
     *   没有 `path`，所以不能用路径当唯一键（这是原来的漏洞）。</p>
     */
    private final java.util.LinkedHashMap<String, java.util.Set<String>> mPluginFilters =
            new java.util.LinkedHashMap<String, java.util.Set<String>>();
    /** v25：插件注入的**排序**结果（按顺序的条目身份；null = 没选） */
    private java.util.List<String> mPluginSortIds;
    private String mPluginSortKey;

    /** 第 292 轮：再点一次**已生效**的插件条目 = 取消它（排序取消后回到宿主排序）。 */
    private final PluginPicks.Off mPluginOff = new PluginPicks.Off() {
        @Override public void off(String key, boolean sort) {
            if (sort) {
                mPluginSortIds = null;
                mPluginSortKey = null;
            } else {
                mPluginFilters.remove(key);
            }
            rebuildList();
        }
    };

    /** 插件筛选 / 排序算完那一下（四个列表页各一份，形状相同）：结果缓存下来再重画。 */
    private final PluginPicks.Sink mPluginSink = new PluginPicks.Sink() {
        @Override public void onPluginFilter(String key, java.util.Set<String> ids) {
            // ★ 第 418 轮：ids == null = 这一维不筛（空勾）⇒ 移出表，别留个"筛选中"的空壳
            if (ids == null) mPluginFilters.remove(key);
            else mPluginFilters.put(key, ids);
            rebuildList();
        }

        @Override public void onPluginSort(String key, java.util.List<String> ids) {
            mPluginSortIds = ids;
            mPluginSortKey = key;
            rebuildList();
        }
    };

    /** 蓝图条目的身份：槽内文件 = 路径；包内条目 = `容器!/条目`（与 {@code ItemInfo} 同一口径）。 */
    private static final PluginPicks.IdOf<Blueprints.Item> BP_ID = new PluginPicks.IdOf<Blueprints.Item>() {
        @Override public String idOf(Blueprints.Item it) {
            return it == null ? "" : PluginPicks.idOf(it.file, it.container, it.entry);
        }
    };
    private android.widget.EditText mSearch;
    private TextView mFiltered;
    /** 当前**显示**的那一批（筛过 / 排过）；`mItems` 仍是全部（导出对话框按它列） */
    private List<Blueprints.Item> mShown;
    /** 全部清单的缩略图（与 `mItems` 同下标；列表只显示其中一部分，见 `thumbReady`） */
    private android.graphics.Bitmap[] mThumbs;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        mSlot = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_SLOT);
        if (mSlot == null || mSlot.trim().isEmpty()) {
            finish();                       // 没槽名就退出，**不猜**
            return;
        }
        mSlot = mSlot.trim();
        // ★ 转屏恢复搜索 / 排序 / 筛选（见 STATE_* 的注释）
        if (b != null) {
            String q = b.getString(STATE_QUERY);
            if (q != null) mQuery = q;
            mSort = b.getInt(STATE_SORT, ListQuery.SORT_NAME);
            mOnlyProblems = b.getBoolean(STATE_ONLY, false);
            mSrcs.clear();
            int srcMask = b.getInt(STATE_SRC, 0);
            for (int s = Blueprints.FROM_SLOT; s <= Blueprints.FROM_MOD; s++) {
                if ((srcMask & (1 << s)) != 0) mSrcs.add(Integer.valueOf(s));
            }
            mSrcOn = b.getBoolean(STATE_SRC_ON, false);
        }

        View root = getLayoutInflater().inflate(R.layout.activity_blueprints, null);
        Util.applySystemInsets(root);
        setContentView(root);
        // v40：`place: "actions"` 的插件动作插进本页操作卡（删除行之前）
        PluginEntries.attachPlacedActions(this, Extensions.PAGE_BLUEPRINTS,
                mSlot == null || mSlot.isEmpty() ? Data.currentSlot(this) : mSlot);
        PluginEntries.attachPlacedSummary(this, Extensions.PAGE_BLUEPRINTS,
                mSlot == null || mSlot.isEmpty() ? Data.currentSlot(this) : mSlot);
        setTitle(Trans.get(BlueprintsActivity.this, R.string.bp_title_fmt, mSlot));

        mHead = (TextView) root.findViewById(R.id.bp_head);
        mHead.setText(Trans.get(BlueprintsActivity.this, R.string.bp_reading));
        mEmpty = (TextView) root.findViewById(R.id.bp_empty);

        // ★★ 2026-10-16（第 151b 轮）：列表改成整页 `ScrollView` 里手工挂载的容器（见 `activity_blueprints.xml` 头）
        mList = (android.view.ViewGroup) root.findViewById(R.id.bp_list);
        mRowClick = new MsavListAdapter.RowClick() {
            @Override public void onRow(int pos) {
                if (mShown != null && pos >= 0 && pos < mShown.size()) showDetail(mShown.get(pos));
            }
        };

        // 搜索框 + 「显示 N / 共 M」那一行（纯前端过滤，一个文件都不碰）
        mSearch = (android.widget.EditText) root.findViewById(R.id.bp_search);
        mFiltered = (TextView) root.findViewById(R.id.bp_filtered);
        Util.bindSearch(mSearch, mQuery, new Runnable() {
            @Override public void run() {
                mQuery = mSearch == null ? "" : mSearch.getText().toString();
                rebuildList();
            }
        });
        // 布局里那些静态文案已搬到 Java（见 Trans）：布局够不到用户语言包
        Trans.bind(root, R.id.bp_search, R.string.bp_search_hint);

        // ── 导入 / 导出（页面顶上两行，与地图页同一条定案）──────────────────────
        Util.bindAction(root, R.id.row_bp_import, R.drawable.ic_download,
                R.string.bp_import, R.string.bp_import_sub, new Runnable() {
                    @Override public void run() {
                        // ★ **先判游戏在不在跑**（拦在 SAF 选择器之前，别让用户白选一次）：
                        //   导入是往槽的 schematics/ 里写（同名旧件还会被挪去中转站），
                        //   而游戏本局存下来的蓝图就在那个目录里 —— 与地图导入同一条门禁。
                        if (WriteGate.blockedSlot(BlueprintsActivity.this, mSlot)) {
                            alert(Trans.get(BlueprintsActivity.this, R.string.game_busy_title),
                                    Trans.get(BlueprintsActivity.this, R.string.bp_import_busy_msg));
                            return;
                        }
                        sImportSlot = mSlot;
                        Pending.put(BlueprintsActivity.this, PEND_IMPORT, slotJson(mSlot));
                        // ★ 第 127 轮：**可多选**（选 1 份 = 老样子；≥2 份或一个 zip = 批量，
                        //   见 onActivityResult / BatchIo.runImport）
                        BatchIo.pickFiles(BlueprintsActivity.this, REQ_BP_IMPORT, R.string.bp_import);
                    }
                });
        Util.bindAction(root, R.id.row_bp_export, R.drawable.ic_upload,
                R.string.bp_export, R.string.bp_export_sub, new Runnable() {
                    @Override public void run() {
                        promptExport();
                    }
                });
        // 跨槽复制（第 453 轮）：与另外三页同一行、同一个位置
        Util.bindAction(root, R.id.row_bp_copy, R.drawable.ic_copy,
                R.string.copy_act_title, R.string.copy_row_sub_bps, new Runnable() {
                    @Override public void run() {
                        SlotCopyUi.open(BlueprintsActivity.this, mSlot, SlotCopy.BLUEPRINTS);
                    }
                });
        // ★ 2026-10-11（第 129 轮）：**批量删除**（与地图页同一行、同一套判据，细则 REF §90.7）
        Util.bindAction(root, R.id.row_bp_del, R.drawable.ic_trash,
                R.string.batch_del_row, R.string.batch_del_sub, new Runnable() {
                    @Override public void run() { promptDelete(); }
                });
        // ★ 2026-10-07（第 122 轮）：「筛选与排序」——与模组 / 地图页同一行、同一个对话框形状。
        //   ⚠️ 对话框里那几条词复用模组页的资源（名称 / 有问题的在前 / 大小 / 只看有问题的 /
        //   清空筛选）：四个列表页说的是同一件事，各写一份只会让用户语言包多四条重复翻译。
        //   这一页的「有问题的」= **缺件或解析不了**（判据见 Blueprints#isProblem）——
        //   那正是这一页存在的理由：开游戏之前先看一眼这蓝图缺不缺件。
        Util.bindAction(root, R.id.row_bp_filter, R.drawable.ic_settings,
                R.string.mods_filter_title, R.string.bp_act_filter_sub, new Runnable() {
                    @Override public void run() { pickFilter(); }
                });

        // v24（第 226 轮）：插件卡由 BaseActivity → PluginEntries.attachPage 统一挂

        scan();

        // dev 口：把"选文件"换成路径（SAF 选择器自动化不了）—— ⚠️ 必须放在 scan() 之后，
        //   因为导入成功后会 refreshList() 再看一次列表。
        final String devPath = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_DEV_IMPORT);
        if (devPath != null && !devPath.trim().isEmpty()) {
            File df = new File(devPath.trim());
            importFile(android.net.Uri.fromFile(df), df.getName(), mSlot, false);
        }

        // F9 深链：本页是被外部"打开方式"（浏览器 / 文件管理器）叫起来的
        //   ⇒ 与 SAF 那条路**同一份**分流判据（见 importDocs）
        final List<BatchIo.Doc> dl = DeepLink.docsOf(getIntent(), this);
        if (!dl.isEmpty()) importDocs(dl, mSlot);
    }

    /**
     * 导入入口的**唯一**判据 —— SAF 那条路（{@link #onActivityResult}）与 F9 深链那条路共用。
     *
     * <p>三条：① 游戏在跑 ⇒ 先挡（写槽的门禁；按钮那边也有一道同样的预检，
     * 只是为了让用户别白选一次文件）；② ≥2 份或一个压缩包 ⇒ 批量
     * （判据在 {@link BatchIo#wantsBatch}）；③ 否则走单份那条老路。
     */
    private void importDocs(List<BatchIo.Doc> docs, final String slot) {
        if (docs == null || docs.isEmpty()) return;
        // 2026-11-12（第 359 轮）：按目标槽判（多开前置，见 WriteGate）
        if (WriteGate.blockedSlot(this, slot)) {
            alert(Trans.get(BlueprintsActivity.this, R.string.game_busy_title),
                    Trans.get(BlueprintsActivity.this, R.string.bp_import_busy_msg));
            return;
        }
        if (BatchIo.wantsBatch(docs)) {
            BatchIo.runImport(this, slot, docs, BatchIo.KIND_BLUEPRINTS, new Runnable() {
                @Override public void run() { scan(); }
            });
            return;
        }
        importFile(docs.get(0).uri, docs.get(0).name, slot, false);
    }

    @Override protected void onResume() {
        super.onResume();
        // 从详情页回来、或用户在游戏里存了新蓝图再切回来 ⇒ 重扫一次
        // （几十份小文件，很便宜；`mScanned` 只为挡掉"开局紧跟 onCreate 的那一次"）
        if (mScanned) scan();
    }

    /** 重扫并刷新（**只重扫列表，不重建页面** —— 与地图页同一个理由：重建会闪） */
    private void scan() {
        if (Util.dead(this) || mList == null) return;
        mHead.setText(Trans.get(BlueprintsActivity.this, R.string.bp_reading));
        new Thread(new Runnable() {
            @Override public void run() {
                final List<Blueprints.Item> items;
                MapStats.Table tab;
                // ★ bundle 里声明过的方块名（真修 §77.5④）—— `sc` 只在 try 里可见，所以拷出来
                java.util.Map<String, String> bundleBlocks;
                int opaque;
                try {
                    items = Blueprints.scan(BlueprintsActivity.this, mSlot);
                    // 缺件判据 = **本槽已启用模组**的那张内容表（与地图统计同源，含缓存）
                    MapStatsMods.SlotContent sc = MapStatsMods.contentFor(BlueprintsActivity.this, mSlot);
                    tab = sc.table;
                    opaque = sc.opaque;
                    bundleBlocks = sc.bundleBlocks;
                } catch (Throwable ex) {
                    android.util.Log.w("MDTLauncher", "blueprint scan failed", ex);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (Util.dead(BlueprintsActivity.this)) return;
                            mHead.setText(Trans.get(BlueprintsActivity.this, R.string.bp_stats_failed));
                        }
                    });
                    return;
                }
                // 每份的派生量（方块种类 / 缺件）在后台算好，界面只渲染 —— 列表行要显示缺件警告
                // ★ 带上 `sc.bundleBlocks`（真修，REF §77.5④）：方块写在代码/脚本里的模组
                //   会在 bundle 里声明 `block.<名字>.name` ⇒ 拿它当"存在"证据，消掉误报缺件
                for (Blueprints.Item it : items) {
                    Blueprints.summarize(it, Blueprints.rows(it.msch, tab, null, bundleBlocks));
                }
                // ★ 再打一道"可能认错"的标记（判据在 MapStats.Pack#hasCode；只影响文案，不改判据）
                Blueprints.markSoft(items, opaque);
                final String[] titles = new String[items.size()];
                final String[] subs = new String[items.size()];
                // ★ 缩略图（第 116 轮）：与地图 / 存档页同一个形状 —— 先摆空数组，后台出来一张刷一张
                final android.graphics.Bitmap[] thumbs = new android.graphics.Bitmap[items.size()];
                for (int i = 0; i < items.size(); i++) {
                    Blueprints.Item it = items.get(i);
                    titles[i] = it.displayName();
                    String src = it.sourceLabel(BlueprintsActivity.this);
                    subs[i] = src + " · " + it.line(BlueprintsActivity.this);
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (Util.dead(BlueprintsActivity.this)) return;
                        mItems = items;
                        // ★ 缩略图主数组（与 mItems 同下标）：列表显示的是筛过的那一份，
                        //   所以后台补图要先落到这里（见 thumbReady）
                        mThumbs = thumbs;
                        mHead.setText(Trans.get(BlueprintsActivity.this, R.string.bp_head_fmt,
                                Blueprints.count(items, Blueprints.FROM_SLOT),
                                Blueprints.count(items, Blueprints.FROM_MOD)));
                        // ★ 列表本体（含搜索 / 排序 / 只看有问题的 / 空态）只有一处实现
                        rebuildList();
                        mScanned = true;
                    }
                });
                // ★ 后台逐张渲染（出来一张刷**那一行**）—— 与地图页同一套做法与同一条理由：
                //   几十份蓝图里 `msch` 已经在上面解析过，这里只是把瓦片画成位图 + 落缓存。
                //   ⚠️ 像素级预览要**这个槽指向的版本 APK**（图集在里面）；拿不到就回落色块档。
                String apk = null;
                try {
                    apk = Mods.targetsFor(BlueprintsActivity.this, mSlot).apkPath;
                } catch (Throwable ignored) {
                }
                final String apkPath = apk;
                for (int i = 0; i < items.size(); i++) {
                    final int idx = i;
                    final android.graphics.Bitmap bm = MschLoad.image(
                            BlueprintsActivity.this, items.get(idx), apkPath, mSlot, MschLoad.THUMB);
                    if (bm == null) continue;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (Util.dead(BlueprintsActivity.this)) return;
                            // ★ 只更新**这一行**（`notifyDataSetChanged()` 会让整张列表在滚动时重排）；
                            //   下标要绕一步 —— 图是按**全部清单**算的，列表里可能只是筛过的一部分
                            thumbReady(idx, bm);
                        }
                    });
                }
            }
        }, "bp-scan").start();
    }

    // ── 搜索 / 排序 / 只看有问题的（第 122 轮）───────────────────────────────

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString(STATE_QUERY, mQuery);
        out.putInt(STATE_SORT, mSort);
        out.putBoolean(STATE_ONLY, mOnlyProblems);
        out.putInt(STATE_SRC, srcMask());
        out.putBoolean(STATE_SRC_ON, mSrcOn);
    }

    /**
     * 重建列表 = 搜索 / 筛选 / 排序（判据在 {@link Blueprints#filterAndSort}）+ 挂行 + 那两行提示。
     *
     * <p>★ 与地图页同一份形状（那里注释写得更细）：空态分**两种**（一份蓝图都没有 / 筛完一条不剩），
     * 缩略图从主数组 `mThumbs` 里搬、不重渲染。
     * ⚠️ "只看缺件的"依赖**后台已经算好的** `missingKinds`（`Blueprints.summarize`）——
     * 本方法在扫描回调里、也就是 summarize **之后**才被调（顺序反了会把所有条目都筛掉）。
     */
    private void rebuildList() {
        if (mList == null || mItems == null) return;
        mShown = Blueprints.filterAndSort(mItems, mQuery, mSort, mOnlyProblems, Blueprints.FROM_ANY);
        // 第 293 轮：来源**可多选**（任一命中）；空 = 全部来源。排在搜索/排序之后，只收窄不改次序。
        if (mSrcOn) {
            java.util.List<Blueprints.Item> kept = new java.util.ArrayList<Blueprints.Item>(mShown.size());
            for (Blueprints.Item one : mShown) {
                if (ListQuery.sourceKept(one.from, mSrcs)) kept.add(one);
            }
            mShown = kept;
        }
        // v25（第 280 轮）：插件注入的筛选 / 排序（结果已缓存成身份集合 / 顺序，纯内存应用）
        mShown = PluginPicks.applyFilters(mShown, mPluginFilters, BP_ID);
        mShown = PluginPicks.applySort(mShown, mPluginSortIds, BP_ID);
        boolean filtering = ListQuery.filtering(mQuery, mSort, mOnlyProblems,
                ListQuery.SORT_NAME, mSrcOn) || !mPluginFilters.isEmpty();
        // 第 286 轮：登记"这一屏看得见的"（插件的勾选页拿它当默认勾选；只认筛选，排序不算）
        boolean narrowed = !mQuery.trim().isEmpty() || mOnlyProblems
                || mSrcOn || !mPluginFilters.isEmpty();
        java.util.List<String> viewIds = new java.util.ArrayList<String>(mShown.size());
        for (Blueprints.Item one : mShown) viewIds.add(BP_ID.idOf(one));
        PluginPicks.noteView(Extensions.PAGE_BLUEPRINTS, mSlot, viewIds, narrowed);
        String[] titles = new String[mShown.size()];
        String[] subs = new String[mShown.size()];
        android.graphics.Bitmap[] thumbs = new android.graphics.Bitmap[mShown.size()];
        for (int i = 0; i < mShown.size(); i++) {
            Blueprints.Item it = mShown.get(i);
            int k = allIndexOf(it);
            titles[i] = it.displayName();
            subs[i] = it.sourceLabel(this) + " · " + it.line(this);
            thumbs[i] = (k < 0 || mThumbs == null) ? null : mThumbs[k];
        }
        mAdapter = new MsavListAdapter(this, titles, subs, thumbs);
        mAdapter.fillInto(mList, mRowClick);

        if (mFiltered != null) {
            mFiltered.setVisibility(filtering ? View.VISIBLE : View.GONE);
            if (filtering) {
                mFiltered.setText(Trans.get(BlueprintsActivity.this, R.string.bp_filtered_fmt,
                        mShown.size(), mItems.size()));
            }
        }
        if (mEmpty != null) {
            boolean none = mShown.isEmpty();
            mEmpty.setVisibility(none ? View.VISIBLE : View.GONE);
            if (none) {
                mEmpty.setText(filtering
                        ? Trans.get(BlueprintsActivity.this, R.string.bp_empty_filtered)
                        : Trans.get(BlueprintsActivity.this, R.string.bp_empty, mSlot));
            }
        }
    }

    /** 一份蓝图在**全部清单**里的下标（`Item` 没有 equals ⇒ 比的是同一个对象） */
    private int allIndexOf(Blueprints.Item it) {
        if (mItems == null || it == null) return -1;
        for (int i = 0; i < mItems.size(); i++) {
            if (mItems.get(i) == it) return i;
        }
        return -1;
    }

    /** 一份蓝图在**当前显示的那一份**里的下标（-1 = 现在被筛掉了） */
    private int shownIndexOf(Blueprints.Item it) {
        if (mShown == null || it == null) return -1;
        for (int i = 0; i < mShown.size(); i++) {
            if (mShown.get(i) == it) return i;
        }
        return -1;
    }

    /** 后台渲染好一张缩略图（按**全部清单**的下标）：写主数组 + 若它此刻在列表里就只刷那一行 */
    private void thumbReady(int allIdx, android.graphics.Bitmap bm) {
        if (mThumbs != null && allIdx >= 0 && allIdx < mThumbs.length) mThumbs[allIdx] = bm;
        if (mAdapter == null || mList == null || mItems == null) return;
        if (allIdx < 0 || allIdx >= mItems.size()) return;
        int k = shownIndexOf(mItems.get(allIdx));
        if (k < 0) return;
        mAdapter.setThumb(k, bm);
        mAdapter.refreshThumb(mList, k);
    }

    /**
     * 「筛选与排序」对话框（与模组 / 地图页同一个形状，也共用它那几条词）。
     * ★ 蓝图的「有问题的」= 缺件或解析不了 —— 这一页最该被筛出来的就是缺件那些。
     * ★ 2026-10-11 补上**来源**三行（判据 `Blueprints.matchesSource`）：蓝图只有"本槽 / 模组自带"
     *   两种来源，原来也是混在一张表里。**纯前端过滤，一个文件都不碰**。
     */
    /**
     * 排序只能有一个：选了宿主这几档就清掉插件注入的排序。
     * ★ 第 285 轮用户：「为什么宿主排序和插件排序可以同时勾选」—— `mSort` 与 `mPluginSortKey`
     *   原来各管各的，界面上两个 ✓ 同时亮；而实际生效的只有插件那份（`applySort` 在
     *   `ListQuery` 排完之后整体重排）⇒ 宿主那个勾是假的，必须一起去掉。
     */
    private void clearPluginSort() {
        mPluginSortIds = null;
        mPluginSortKey = null;
    }

    private void pickFilter() {
        FilterDialog d = new FilterDialog(this, R.string.mods_filter_title);
        d.section(R.string.filter_section_sort);
        d.sort(Trans.get(this, R.string.mods_filter_sort_name),
                mSort == ListQuery.SORT_NAME && mPluginSortKey == null, new Runnable() {
                    @Override public void run() { mSort = ListQuery.SORT_NAME; clearPluginSort(); }
                });
        d.sort(Trans.get(this, R.string.mods_filter_sort_state),
                mSort == ListQuery.SORT_PROBLEM && mPluginSortKey == null, new Runnable() {
                    @Override public void run() { mSort = ListQuery.SORT_PROBLEM; clearPluginSort(); }
                });
        d.sort(Trans.get(this, R.string.mods_filter_sort_size),
                mSort == ListQuery.SORT_SIZE && mPluginSortKey == null, new Runnable() {
                    @Override public void run() { mSort = ListQuery.SORT_SIZE; clearPluginSort(); }
                });
        for (final PluginPicks.Choice c : PluginPicks.choices(this, Extensions.PAGE_BLUEPRINTS,
                mSlot, true, mPluginSortKey, null, mPluginOff, mPluginSink)) {
            Runnable pick = new Runnable() {
                @Override public void run() { if (!c.active) c.run.run(); }
            };
            if (c.detail != null) d.sort(c.label, c.active, pick, c.detail);
            else d.sort(c.label, c.active, pick);
        }
        d.gap();
        d.section(R.string.filter_section_filter);
        d.filter(Trans.get(this, R.string.mods_filter_only), mOnlyProblems,
                new FilterDialog.Toggle() {
                    @Override public void apply(boolean checked) { mOnlyProblems = checked; }
                });
        d.filter(Trans.get(this, R.string.list_filter_row_fmt,
                        Trans.get(this, R.string.list_src_title), srcLabel()),
                mSrcOn, new FilterDialog.Toggle() {
                    @Override public void apply(boolean checked) {
                        if (!checked) {
                            mSrcOn = false;
                            mSrcs.clear();
                        }
                    }
                }, new Runnable() {
                    @Override public void run() { pickSources(); }
                });
        for (final PluginPicks.Choice c : PluginPicks.choices(this, Extensions.PAGE_BLUEPRINTS,
                mSlot, false, null, mPluginFilters.keySet(), mPluginOff, mPluginSink)) {
            FilterDialog.Toggle t = new FilterDialog.Toggle() {
                @Override public void apply(boolean checked) { if (checked != c.active) c.run.run(); }
            };
            if (c.detail != null) d.filter(c.label, c.active, t, c.detail);
            else d.filter(c.label, c.active, t);
        }
        d.onApply(new Runnable() {
            @Override public void run() { rebuildList(); }
        });
        d.show();
    }

    /** 来源那一行现在显示什么（第 294 轮：「全部」/「本槽、模组自带」）。 */
    private String srcLabel() {
        if (!mSrcOn) return Trans.get(BlueprintsActivity.this, R.string.list_filter_all);
        if (mSrcs.isEmpty()) return Trans.get(BlueprintsActivity.this, R.string.list_filter_none);
        java.util.List<String> parts = new java.util.ArrayList<String>();
        if (mSrcs.contains(Integer.valueOf(Blueprints.FROM_SLOT))) {
            parts.add(Trans.get(BlueprintsActivity.this, R.string.list_src_slot));
        }
        if (mSrcs.contains(Integer.valueOf(Blueprints.FROM_MOD))) {
            parts.add(Trans.get(BlueprintsActivity.this, R.string.list_src_mod));
        }
        return ListQuery.joinFmt(parts,
                Trans.get(BlueprintsActivity.this, R.string.list_filter_pair_fmt));
    }

    /** 二级：勾几个来源（同一个列表里勾多个 = 或）。一个都不勾 = 全部来源。 */
    private void pickSources() {
        final int[] values = { Blueprints.FROM_SLOT, Blueprints.FROM_MOD };
        String[] titles = new String[values.length];
        boolean[] preset = new boolean[values.length];
        for (int i = 0; i < values.length; i++) {
            titles[i] = Trans.get(BlueprintsActivity.this,
                    i == 0 ? R.string.list_src_slot : R.string.list_src_mod);
            preset[i] = !mSrcOn || mSrcs.contains(Integer.valueOf(values[i]));
        }
        BatchIo.pickFilter(this, R.string.list_src_title, titles, preset,
                R.string.list_filter_ok_fmt, true, new BatchIo.OnPick() {
                    @Override public void onPick(java.util.List<Integer> idx, CardStack card) {
                        mSrcs.clear();
                        if (idx != null) {
                            for (Integer i : idx) {
                                if (i != null && i >= 0 && i < values.length) {
                                    mSrcs.add(Integer.valueOf(values[i]));
                                }
                            }
                        }
                        mSrcOn = mSrcs.size() < values.length;
                        if (!mSrcOn) mSrcs.clear();
                        rebuildList();
                    }
                });
    }

    /** 存进 `Bundle` 的位掩码（来源可多选，第 293 轮）。 */
    private int srcMask() {
        int mask = 0;
        for (Integer s : mSrcs) mask |= 1 << s.intValue();
        return mask;
    }

    private void showDetail(Blueprints.Item it) {
        Intent i = new Intent(this, BlueprintDetailActivity.class);
        i.putExtra(BlueprintDetailActivity.EXTRA_SLOT, mSlot);
        Blueprints.putExtra(i, it);
        // ⚠️ 用 startActivity（不收回执）：详情页删完之后本页的 `onResume` 就会重扫一次，
        //   再挂一条 RESULT_OK 分支只会**扫两遍**（而重扫本身是几十个小文件，很便宜）。
        startActivity(i);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // ★ 第 127 轮：批量导出的落点（勾了多份时走它；一份仍走下面 REQ_BP_EXPORT 那条老路）
        if (BatchIo.handleExportResult(this, requestCode, resultCode, data)) return;
        if (requestCode == REQ_BP_EXPORT) {
            // ★ 与导入同一条纪律：无论成败**先清掉待写的那一条**（否则下一次导出会认错蓝图）
            final JSONObject pend = Pending.take(this, PEND_EXPORT);
            Blueprints.Item it = sExportItem;
            sExportItem = null;
            if (it == null && pend != null) it = itemFromJson(pend);
            if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
            if (it == null) {
                Toast.makeText(this, R.string.pending_lost, Toast.LENGTH_LONG).show();
                return;
            }
            exportItem(it, data.getData());
            return;
        }
        if (requestCode != REQ_BP_IMPORT) return;
        // ★ 与地图那条同一纪律：无论成败**先清目标槽**
        final JSONObject pend = Pending.take(this, PEND_IMPORT);
        String slot = sImportSlot;
        sImportSlot = null;
        if (slot == null && pend != null) slot = pend.optString("slot", null);
        if (resultCode != RESULT_OK || data == null) return;
        if (slot == null || slot.trim().isEmpty()) {
            Toast.makeText(this, R.string.pending_lost, Toast.LENGTH_LONG).show();
            return;
        }
        // ★ 第 127 轮：一批（多选 / 一个 zip）走批量；**一份普通文件**仍走单份那条路
        //   （那条路有逐个同名确认，逐份弹框在批量里是折磨）
        importDocs(BatchIo.docsOf(this, data), slot);
    }

    /** 卡片结果页的「关闭」（唯一实现）。 */
    private CardStack.Btn closeBtn(final CardStack stack) {
        return new CardStack.Btn(Trans.get(this, R.string.close), new Runnable() {
            @Override public void run() { stack.dismiss(); }
        });
    }

    // ── 导入 ──────────────────────────────────────────────────────────────

    private void importFile(final android.net.Uri uri, final String displayName,
                            final String slot, final boolean overwrite) {
        importFile(null, uri, displayName, slot, overwrite);
    }

    /** 卡片版（第 270 轮）：进度 → 同名确认 / 命名页 / 结果 全在同一张卡里。 */
    private void importFile(final CardStack card, final android.net.Uri uri, final String displayName,
                            final String slot, final boolean overwrite) {
        final CardStack stack = (card != null) ? card : new CardStack(this);
        stack.replace(Trans.get(this, R.string.bp_import),
                Trans.get(this, R.string.bp_reading));
        new Thread(new Runnable() {
            @Override public void run() {
                final BlueprintFiles.Result r;
                java.io.InputStream in = null;
                try {
                    in = getContentResolver().openInputStream(uri);
                    File dir = BlueprintFiles.dirOf(BlueprintsActivity.this, slot);
                    r = BlueprintFiles.importSchem(BlueprintsActivity.this, dir,
                            BlueprintFiles.safeName(displayName), in, overwrite,
                            BlueprintFiles.trashDirOf(BlueprintsActivity.this));
                } catch (Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            // ★ 2026-10-15：原来是 `String.valueOf(t)`（异常原文当弹窗正文）
                            //   ⇒ 与同页导出那条一致走 `Util.ioReason`，原文进日志。
                            android.util.Log.w("MDTLauncher", "bp import failed", t);
                            stack.replace(Trans.get(BlueprintsActivity.this, R.string.bp_import),
                                    Util.ioReason(BlueprintsActivity.this, t,
                                            Trans.get(BlueprintsActivity.this,
                                                    R.string.bp_import_read_failed)),
                                    closeBtn(stack));
                        }
                    });
                    return;
                } finally {
                    if (in != null) {
                        try {
                            in.close();
                        } catch (Throwable ignored) {
                        }
                    }
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        // ★ 下面这些页都属于可能被销毁的实例 ⇒ 先判死（见 Util.dead）
                        if (Util.dead(BlueprintsActivity.this)) return;
                        if (r.ok) {
                            stack.dismiss();
                            Toast.makeText(BlueprintsActivity.this,
                                    Trans.get(BlueprintsActivity.this, R.string.bp_import_ok_fmt, r.finalName),
                                    Toast.LENGTH_SHORT).show();
                            scan();                       // ★ 与地图页统一：只重扫列表，不重建页面
                            return;
                        }
                        // ★ 判"要不要弹同名替换框"**只认 r.nameTaken**（权威判据字段），
                        //   不许去看 r.error 的字面内容（i18n P0.1；门禁规则 SRC-01）。
                        if (!overwrite && r.nameTaken) {
                            // ★ 第 262 轮：撞名确认 + 「换个名字」原来是两个弹窗（确认框 → 命名框），
                            //   换窗时 dim 重播会闪；改成同一张卡的两页（确认页 → 输入页）。

                            final String base = BlueprintFiles.safeName(displayName);
                            final String title = Trans.get(BlueprintsActivity.this, R.string.bp_import);
                            stack.root(Trans.get(BlueprintsActivity.this, R.string.bp_overwrite_title),
                                    CardStack.text(BlueprintsActivity.this,
                                            Trans.get(BlueprintsActivity.this, R.string.bp_overwrite_msg_fmt, base)),
                                    new CardStack.Btn(Trans.get(BlueprintsActivity.this, R.string.cancel),
                                            new Runnable() {
                                                @Override public void run() { stack.dismiss(); }
                                            }),
                                    // ★ 2026-10-11（用户：「蓝图改名」）：想留两份就得能改名再导。
                                    //   ⚠️ 与存档那条（`SlotIo.confirmMsavOverwrite` 的中性按钮）**同一句词**
                                    new CardStack.Btn(Trans.get(BlueprintsActivity.this, R.string.msav_overwrite_rename),
                                            new Runnable() {
                                                @Override public void run() {
                                                    stack.pushInput(title, base, null,
                                                            Trans.get(BlueprintsActivity.this, R.string.bp_import),
                                                            new CardStack.OnText() {
                                                                @Override public void run(String raw) {
                                                                    String name = raw == null ? "" : raw.trim();
                                                                    if (name.isEmpty()) {
                                                                        android.widget.Toast.makeText(BlueprintsActivity.this,
                                                                                Trans.get(BlueprintsActivity.this,
                                                                                        R.string.msav_name_empty),
                                                                                android.widget.Toast.LENGTH_SHORT).show();
                                                                        return;
                                                                    }
                                                                    stack.dismiss();
                                                                    importFile(uri, name, slot, false);
                                                                }
                                                            });
                                                }
                                            }),
                                    new CardStack.Btn(Trans.get(BlueprintsActivity.this, R.string.bp_overwrite_ok),
                                            new Runnable() {
                                                @Override public void run() {
                                                    stack.dismiss();
                                                    importFile(uri, displayName, slot, true);
                                                }
                                            }));
                            stack.show();
                            return;
                        }
                        // ⚠️ 失败原因走**码 → 文案**（`Msch` 只给码；`error` 原文是给报告与自检的）
                        //   ★ 2026-10-15：`broken == null` 时原来的 `r.error` **可能是"类名: 消息"**
                        //     （`BlueprintFiles` 读不动的那些路）⇒ 过一层 `plainError`，别把
                        //     `FileNotFoundException: /storage/…` 当正文（同族已有"原始异常不进第一层"的规矩）。
                        String why = r.broken != null ? MschText.reason(BlueprintsActivity.this, r.broken)
                                : plainError(r.error);
                        alert(Trans.get(BlueprintsActivity.this, R.string.bp_import),
                                Trans.get(BlueprintsActivity.this, R.string.bp_import_fail_fmt, why));
                    }
                });
            }
        }, "bp-import").start();
    }

    /**
     * `BlueprintFiles.Result.error` 的两副面孔：**我们自己的中文**（原样透传，它本来就是给人看的）
     * 与 **`类名: 消息`**（`getSimpleName()+": "+getMessage()` 那一族 ⇒ 换成人话）。
     *
     * ★ 判据与 {@link MsavText#userReason} / {@link SettingsText#userReason} 同一套正则
     *   （"异常形态"才翻）—— 第 78 轮立的那条：**判据 = 这句话会不会被原样显示**。
     */
    private String plainError(String err) {
        String e = err == null ? "" : err.trim();
        if (e.isEmpty() || e.matches("^[A-Za-z_$][A-Za-z0-9_$.]*(Exception|Error)\\b.*")) {
            return Trans.get(this, R.string.bp_import_read_failed);
        }
        return e;
    }

    // ── 导出 ──────────────────────────────────────────────────────────────

    /**
     * 先挑"导出哪几份"，再让用户选存到哪。
     *
     * ★ 与地图页同一条理由：**导出不限来源** —— 模组自带的蓝图在模组包（zip）里面，
     *   用户在文件管理器里根本看不见它们；只导本槽的话，"把模组带的那份拿出来"永远做不到。
     * ★ 第 127 轮：这张列表**改成多选** —— 勾 1 份仍走单份那条路（原文件名），
     *   勾 ≥2 份打成**一个 zip**（同一条判据见 {@link BatchIo}）。
     */
    private void promptExport() {
        if (mItems == null || mItems.isEmpty()) {
            Toast.makeText(this, R.string.bp_export_none, Toast.LENGTH_SHORT).show();
            return;
        }
        final List<Blueprints.Item> items = mItems;
        String[] titles = new String[items.size()];
        String[] subs = new String[items.size()];
        for (int i = 0; i < items.size(); i++) {
            titles[i] = items.get(i).displayName();
            subs[i] = items.get(i).sourceLabel(this) + " · " + items.get(i).line(this);
        }
        BatchIo.pickMulti(this, R.string.bp_export,
                Trans.get(BlueprintsActivity.this, R.string.batch_export_head_fmt, items.size()),
                titles, subs, null, null, R.string.batch_export_btn_fmt,
                R.string.pick_share_toggle, new BatchIo.OnPickShare() {
                    @Override public void onPick(List<Integer> idx, boolean share, CardStack card) {
                        if (idx.size() == 1) {
                            // ★ 文件名用**原始名**：那才是游戏里认的名字（同地图/存档导出那条纪律）
                            Blueprints.Item it = items.get(idx.get(0).intValue());
                            if (share) {
                                exportItemShared(it);
                                return;
                            }
                            sExportItem = it;
                            Pending.put(BlueprintsActivity.this, PEND_EXPORT, itemJson(it));
                            startActivityForResult(Intent.createChooser(
                                    Exporter.createDoc(it.name(), "application/octet-stream"),
                                    Trans.get(BlueprintsActivity.this, R.string.chooser_export)),
                                    REQ_BP_EXPORT);
                            return;
                        }
                        List<Exporter.Src> srcs = new java.util.ArrayList<>();
                        for (Integer i : idx) {
                            Blueprints.Item it = items.get(i.intValue());
                            if (it.file != null) {
                                srcs.add(Exporter.Src.ofFile(it.file, it.name()));
                            } else if (it.container != null && it.entry != null) {
                                srcs.add(Exporter.Src.ofEntry(it.container, it.entry, it.name()));
                            }
                        }
                        if (share) {
                            BatchIo.startShare(card, BlueprintsActivity.this, srcs,
                                    BatchIo.suggestZipName("blueprints"));
                        } else {
                            BatchIo.startExport(card, BlueprintsActivity.this, srcs,
                                    BatchIo.suggestZipName("blueprints"));
                        }
                    }
                });
    }

    /**
     * 批量删除：勾几份 ⇒ 一次性挪进中转站（2026-10-11 第 129 轮）。
     * 与地图页**同一套判据**（{@link BatchIo#deletable} / {@link BatchIo#deleteAll}）、
     * 与单份删除（{@link BlueprintDetailActivity}）**同一个助手**（`BlueprintFiles.deleteToTrash`）。
     *
     * <p>⚠️ 这一页的扫描是**递归**的（游戏也走到底），但那个助手只认 `<槽>/schematics` 的**直接子项**
     * ⇒ 子目录里的那几份会被算进"本来就不该删"那一类，动手前就说清楚（不去改那条安全检查）。
     */
    private void promptDelete() {
        if (mItems == null || mItems.isEmpty()) {
            Toast.makeText(this, R.string.bp_export_none, Toast.LENGTH_SHORT).show();
            return;
        }
        if (WriteGate.blockedSlot(this, mSlot)) {
            alert(Trans.get(this, R.string.game_busy_title),
                    Trans.get(this, R.string.bp_delete_busy_msg));
            return;
        }
        final List<Blueprints.Item> items = mItems;
        String[] titles = new String[items.size()];
        String[] subs = new String[items.size()];
        for (int i = 0; i < items.size(); i++) {
            titles[i] = items.get(i).displayName();
            subs[i] = items.get(i).sourceLabel(this) + " · " + items.get(i).line(this);
        }
        BatchIo.pickMulti(this, R.string.batch_del_row,
                Trans.get(BlueprintsActivity.this, R.string.batch_del_head_fmt, items.size()),
                titles, subs, null, null, R.string.batch_del_btn_fmt, new BatchIo.OnPick() {
                    @Override public void onPick(List<Integer> idx, CardStack card) {
                        final File kindDir = BlueprintFiles.dirOf(BlueprintsActivity.this, mSlot);
                        final List<File> files = new java.util.ArrayList<>();
                        for (Integer i : idx) files.add(items.get(i.intValue()).file);
                        int can = 0, cant = 0;
                        for (File f : files) {
                            if (BatchIo.deletable(f, kindDir)) can++; else cant++;
                        }
                        if (can == 0) {
                            card.dismiss();
                            alert(Trans.get(BlueprintsActivity.this, R.string.batch_del_row),
                                    Trans.get(BlueprintsActivity.this, R.string.batch_del_skipped_fmt, cant));
                            return;
                        }
                        String msg = Trans.get(BlueprintsActivity.this, R.string.batch_del_msg_fmt, can);
                        if (cant > 0) {
                            msg = msg + "\n\n"
                                    + Trans.get(BlueprintsActivity.this, R.string.batch_del_skipped_fmt, cant);
                        }
                        card.replace(Trans.get(BlueprintsActivity.this, R.string.batch_del_title), msg,
                                new CardStack.Btn(Trans.get(BlueprintsActivity.this, R.string.cancel), new Runnable() {
                                    @Override public void run() { card.dismiss(); }
                                }),
                                new CardStack.Btn(Trans.get(BlueprintsActivity.this, R.string.batch_del_ok), new Runnable() {
                                    @Override public void run() {
                                                BatchIo.DelReport rep = BatchIo.deleteAll(
                                                        BlueprintsActivity.this, files, kindDir,
                                                        BlueprintFiles.trashDirOf(BlueprintsActivity.this),
                                                        new BatchIo.Deleter() {
                                                            @Override public File delete(
                                                                    android.content.Context c, File f,
                                                                    File trashDir) {
                                                                return BlueprintFiles.deleteToTrash(c, kindDir,
                                                                        f, trashDir);
                                                            }
                                                        });
                                                scan();      // 少了几份 ⇒ 重新清点
                                                //  ★ 2026-11-26 真机 bug：确认卡点完**不关** ⇒ 用户以为没反应、
                                                //    再点一次时那批文件早就不在了（记进 skipped），而结果只报
                                                //    moved ⇒ 屏上「那 1 份会被挪走」+「已把 0 份」互相打脸。
                                                //    现在：成功就关卡走人，有事才留在卡里说清楚。
                                                String outcome = BatchIo.deleteOutcome(BlueprintsActivity.this, rep);
                                                if (rep.failed > 0) {
                                                    alert(Trans.get(BlueprintsActivity.this, R.string.batch_del_row), outcome);
                                                } else {
                                                    card.dismiss();
                                                    if (!outcome.isEmpty()) {
                                                        Toast.makeText(BlueprintsActivity.this, outcome,
                                                                Toast.LENGTH_LONG).show();
                                                    }
                                                }
                                    }
                                }));
                    }
                });
    }

    /** 单份蓝图的**分享**出口（第 156 轮）：同地图那条，落缓存再交给系统面板 */
    private void exportItemShared(final Blueprints.Item it) {
        final CardStack stack = new CardStack(this);
        stack.replace(Trans.get(this, R.string.bp_export),
                Trans.get(this, R.string.bp_export_working));
        new Thread(new Runnable() {
            @Override public void run() {
                android.net.Uri uri = null;
                String err = null;
                try {
                    uri = ShareOut.stage(BlueprintsActivity.this, it.name(), new ShareOut.Body() {
                        @Override public void write(OutputStream out) throws IOException {
                            if (it.file != null && it.file.isFile()) {
                                Exporter.copyTo(it.file, out);
                            } else if (it.container != null && it.entry != null) {
                                Exporter.copyEntry(BlueprintsActivity.this, it.container,
                                        it.entry, out);
                            } else {
                                throw new IOException(Trans.get(BlueprintsActivity.this,
                                        R.string.bp_export_nosrc));
                            }
                        }
                    });
                } catch (Throwable t) {
                    err = Util.ioReason(BlueprintsActivity.this, t,
                            Trans.get(BlueprintsActivity.this, R.string.bp_export_nosrc));
                    android.util.Log.w("MDTLauncher", "bp share failed", t);
                }
                final android.net.Uri fu = uri;
                final String fe = err;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (Util.dead(BlueprintsActivity.this)) return;
                        if (fe != null) {
                            stack.replace(Trans.get(BlueprintsActivity.this, R.string.export_failed), fe,
                                    closeBtn(stack));
                            return;
                        }
                        stack.dismiss();          // 交给系统分享面板
                        ShareOut.launch(BlueprintsActivity.this, fu);
                    }
                });
            }
        }, "bp-share").start();
    }

    // ── 第 177 轮（杀后台 P0）：SAF 待办的磁盘表示 ──────────────────────────

    private static JSONObject slotJson(String slot) {
        JSONObject o = new JSONObject();
        try {
            o.put("slot", slot == null ? "" : slot);
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static JSONObject itemJson(Blueprints.Item it) {
        JSONObject o = new JSONObject();
        try {
            o.put("from", it.from);
            o.put("source", it.source == null ? "" : it.source);
            o.put("where", it.where == null ? "" : it.where);
            o.put("bytes", it.bytes);
            if (it.file != null) o.put("file", it.file.getAbsolutePath());
            if (it.container != null && it.entry != null) {
                o.put("container", it.container.getAbsolutePath());
                o.put("entry", it.entry);
            }
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static Blueprints.Item itemFromJson(JSONObject o) {
        if (o == null) return null;
        String file = o.optString("file", "");
        String container = o.optString("container", "");
        String entry = o.optString("entry", "");
        if (file.isEmpty() && (container.isEmpty() || entry.isEmpty())) return null;
        Blueprints.Item it = new Blueprints.Item();
        it.from = o.optInt("from", Blueprints.FROM_SLOT);
        it.source = o.optString("source", "");
        it.where = o.optString("where", "");
        it.bytes = o.optLong("bytes", 0);
        if (!file.isEmpty()) it.file = new File(file);
        if (!container.isEmpty() && !entry.isEmpty()) {
            it.container = new File(container);
            it.entry = entry;
        }
        return it;
    }

    /** 把选中的那份写进 SAF 目标：本槽是真文件、模组自带要从 zip 条目流式拷 */
    private void exportItem(final Blueprints.Item it, final android.net.Uri uri) {
        final CardStack stack = new CardStack(this);
        stack.replace(Trans.get(this, R.string.bp_export),
                Trans.get(this, R.string.bp_export_working));
        new Thread(new Runnable() {
            @Override public void run() {
                final long n;
                try {
                    if (it.file != null && it.file.isFile()) {
                        n = Exporter.writeFile(BlueprintsActivity.this, uri, it.file);
                    } else if (it.container != null && it.entry != null) {
                        n = Exporter.writeEntry(BlueprintsActivity.this, uri, it.container, it.entry);
                    } else {
                        throw new java.io.IOException(Trans.get(BlueprintsActivity.this, R.string.bp_export_nosrc));
                    }
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            // 同 `MapsActivity` 的导出失败：`ioReason` 只翻认识的系统 errno，
                            // 我们自己的文案原样透传（没 message 时用资源兜底，不甩类名）
                            stack.replace(Trans.get(BlueprintsActivity.this, R.string.export_failed),
                                    Util.ioReason(BlueprintsActivity.this, t,
                                            Trans.get(BlueprintsActivity.this, R.string.bp_export_nosrc)),
                                    closeBtn(stack));
                        }
                    });
                    return;
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        stack.dismiss();
                        Toast.makeText(BlueprintsActivity.this,
                                Trans.get(BlueprintsActivity.this, R.string.bp_export_ok_fmt, it.name(),
                                        Util.formatSize(n)), Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }, "bp-export").start();
    }

    /**
     * 从 SAF 的 Uri 问出显示名 —— 第 127 轮起**搬进了 {@link BatchIo#displayNameOf}**：
     * 多选批量走的是同一件事（`data.getClipData()` 里每条都要问一次名字），
     * 留两份实现迟早会在"某一家文件管理器只给一部分 URI 名字"时表现不一致。
     */

    /** 全类弹窗的唯一入口（挡"已销毁的 Activity"：导入/导出是后台任务收尾时弹的） */
    private void alert(String title, String msg) {
        if (CardStack.leaf(title, msg)) return;
        if (Util.dead(this)) return;
        new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton(R.string.close, null)
                .show();
    }
}
