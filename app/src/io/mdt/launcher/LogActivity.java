package io.mdt.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 运行日志（F7）—— 应用内看日志，不用 adb。
 *
 * ★★ 为什么这个页面非有不可（需求原文：「应该加一个可以查看日志的地方，要不然日志记录没用啊」）：
 *
 *   本 ROM **把应用自己的 main logcat 滤掉了**（`adb logcat -d | grep xxx` 零命中，
 *   见 REFERENCE §14）。所以从 M0 起，本项目所有的运行期证据都是**写文件**的：
 *     游戏侧：<数据根>/last_log.txt（截断覆盖 + 每行 flush ⇒ 崩了也在盘上）
 *             <数据根>/crashes/crash_<毫秒>.txt
 *     启动器侧：<HUB 外部>/report-launch.txt（六步管线耗时）/ report-autobackup.txt /
 *               report-settings.txt / report-health.txt / report-m3.txt / report-devtool.txt /
 *               report-import.txt（第 415 轮：游戏本体导入签名判定）
 *
 *   在此之前这些文件**只有 adb 取得出来** —— 对普通用户等于不存在。
 *   本页就是它们的唯一出口。
 *
 * ★ 三个数据源缺一不可：只有游戏侧会看到"游戏为什么崩"，只有启动器侧会看到
 *   "六步管线卡在哪一步"，只有崩溃报告会给出完整堆栈。三张卡摊在同一页，
 *   是因为排障时这三件事要**对着看**。
 *
 * ★ 只读 + 可复制 + 可清理旧崩溃。**不做编辑、不做写入** —— 启动器的日志由各模块
 *   自己原子写（Util.atomicWriteText），这里改成可编辑只会引入"两份真相"。
 *
 * ⚠️ 游戏日志卡读的是 {@link Data#dataRoot}（= `dirOf(当前槽)`）⇒ 显示的
 *   永远是**当前槽**的 last_log.txt。切了槽，这里看到的就是另一个槽的日志。
 *   F0 之后它通常是 `…/<pkg>/slot-<槽名>/last_log.txt`；只有当远古包（`build ≤ 146`）
 *   正在／刚跑过、本体被临时借住 `files/` 时，才会回落成 `…/<pkg>/files/last_log.txt`
 *   （见 {@link Data#dirOf} 的第 ③ 条分支）。
 *
 * ★ F20：**一键导出全部日志**（需求原文：「加一个一键导出所以日志的功能」）。
 *   以前只有一个"复制"（进剪贴板），对"把日志发给别人看"这件事等于没法用 ——
 *   用户要在三个卡之间来回切、复制三次、再自己拼起来。现在页首一行就把三个源
 *   合成**一个 txt**，经 SAF（`ACTION_CREATE_DOCUMENT`）存到用户选的位置。
 *
 *   🔴 导出与页面显示**用的是两套读取**，这是有意的：
 *      页面为了"几千行日志别把界面拖卡"，{@link Doc#load()} 只留**尾部 400 行**；
 *      而导出是**要交给别人看/存档的**，截断等于悄悄丢掉最前面那段（往往是启动阶段
 *      的关键信息）⇒ 导出走 {@link Doc#fullText()}，**不截断**。
 *      把两者写成一个方法是很自然、也是很错的合并（"看着能用"）。
 */
public class LogActivity extends BaseActivity {

    /** 第 160 轮：日志页也挂插件动作区（导出/分析类插件就落在这里）。 */
    @Override protected String pluginPageId() { return Extensions.PAGE_LOGS; }

    private static final String TAG = "MDTLauncher";

    /** 正文最多显示多少行（超长文件只显示尾部，meta 里会标注） */
    private static final int MAX_LINES = 400;
    /** 超过这个大小就不整读，只读尾部这段字节（避免一局长跑把内存和耗时拖起来） */
    private static final int MAX_WHOLE_BYTES = 512 * 1024;
    /**
     * 导出时**单份**文件的字节上限。
     * ★ 为什么不设"无上限"：导出要把三源全文拼进一个 StringBuilder，若某个文件被
     *   写成了几百 MB（游戏死循环刷日志），无上限就是一次 OOM —— 而 OOM 发生在
     *   导出中途，用户看到的是"闪退"，不是"日志太大"。宁可**明确告诉他被截了**
     *   （`log_export_big_fmt`），也不要静默地崩或静默地丢。
     */
    private static final int EXPORT_MAX_BYTES = 8 * 1024 * 1024;
    /** SAF 导出请求码 */
    private static final int REQ_EXPORT = 4711;
    /** 第 250 轮（7.3g）：分析外部日志 —— 选一个 .txt 回来 */
    private static final int REQ_OPEN = 4712;

    /**
     * 待导出模式的磁盘日志名（第 177 轮，杀后台 P0）。
     * ⚠️ 与 {@link #mExportScrub} 是同一件事的两层：内存里那份用于正常路径，
     *   这份用于"进程在 SAF 选择器打开时被杀"—— 没有它就只能按"原件"重拼。
     */
    private static final String PEND_EXPORT = "log.export";

    /**
     * 启动器侧报告：文件名 + 展示名。
     * 顺序 = 排障时的常用度（第一个默认选中）。
     * ⚠️ 这个清单要和 Injector / SelfTest / AutoBackup / MainActivity 里
     *    `atomicWriteText(new File(hub, "report-xxx.txt"))` 的名字保持一致。
     */
    private static final String[] HUB_FILES = {
            "report-launch.txt",
            "report-autobackup.txt",
            "report-settings.txt",
            "report-health.txt",
            "report-m3.txt",
            "report-devtool.txt",
            "report-import.txt",
    };
    private static final int[] HUB_LABELS = {
            R.string.log_hub_launch,
            R.string.log_hub_autobackup,
            R.string.log_hub_settings,
            R.string.log_hub_health,
            R.string.log_hub_m3,
            R.string.log_hub_devtool,
            R.string.log_hub_import,
    };

    // ── 视图 ──────────────────────────────────────────────────────────────
    private TextView mGameMeta;
    private TextView mGameBody;
    private TextView mHubMeta;
    private TextView mHubBody;
    private LinearLayout mHubChips;
    private TextView mCrashMeta;
    private TextView mCrashBody;
    /** F23：崩溃分析结论（正文之前的一行；没有结论时 GONE） */
    private TextView mCrashVerdict;
    /** 2026-10-25：结论里唯一的嫌疑人 ⇒ 显示「停用」按钮；并列 / 认不出 ⇒ GONE */
    private TextView mCrashDisable;
    /** 当前显示的那份结论（同步「停用」按钮用；换 chip / 重读时跟着换） */
    private CrashAnalysis.Verdict mShownVerdict;
    /** 「停用」按钮指向的内部名与显示名（没有单一嫌疑人时都是空串） */
    private String mDisableInternal = "";
    private String mDisableName = "";
    private TextView mCrashClean;
    private LinearLayout mCrashChips;
    private View mCrashChipScroll;

    // ── 状态 ──────────────────────────────────────────────────────────────
    private Doc[] mHubDocs = new Doc[0];
    private List<Doc> mCrashes = new ArrayList<Doc>();
    private Doc mShownGame;
    private Doc mShownHub;
    private Doc mShownCrash;
    private int mHubIndex = 0;
    private int mCrashIndex = 0;
    /**
     * F23：已经算过的结论（键 = 路径|大小|mtime）。
     * ★ 有它才能在 chip 之间来回点时**不重扫 dex**（一次扫描是秒级的，见 analyzeCrash）。
     * ⚠️ 必须**并发安全**：导出在后台线程里也会往里写（见 compose 的 cache 参数）。
     */
    private final java.util.Map<String, CrashAnalysis.Verdict> mVerdicts =
            new java.util.concurrent.ConcurrentHashMap<String, CrashAnalysis.Verdict>();
    /** F23：分析任务的代次（换 chip / 换页 / 重读都自增 ⇒ 在途结果直接作废） */
    private int mAnalyzeStamp = 0;
    /** 每次 reload 自增；后台线程回来时对不上就丢弃（防旋转 / 连点造成乱序回填） */
    private int mLoadStamp = 0;
    /** 最近一次读到的快照 —— 导出就是它（点"导出"时不再重新读盘，免得与屏幕上看到的不一致） */
    private Snap mSnap;
    /**
     * 已经拼好、等着写出去的正文。
     * ⚠️ 存成字段而不是只放在局部变量里：SAF 选择器是**另一个应用的界面**，
     *   它有可能让本 Activity 被回收重建；重建后字段也没了 —— 所以
     *   {@link #onActivityResult} 里发现它是 null 会**重新拼一次**，而不是放弃导出。
     */
    private String mExportText;
    /**
     * ★ 第 142 轮：这次导出是不是**脱敏版**（+ 隐去了多少处）。
     * ⚠️ 必须跨 SAF 存活：用户可能被系统回收后重建，那时正文丢了要**按同一种模式**重拼
     *   —— 否则会出现"点的是脱敏、重拼出的是原件"这种最坏的组合。
     */
    private boolean mExportScrub;
    private int mExportHits;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        android.util.Log.i(TAG, "LogActivity onCreate");
        buildUi();
    }

    /**
     * 每次回到本页都重读。
     * ★ 这就够了，不用「刷新」按钮：游戏是全屏跑的，用户看到本页时游戏必然已退出，
     *   而退出 -> 回启动器必然走一次 onResume ⇒ 每次看到的都是最新落盘的那份。
     */
    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    // ── UI 骨架 ───────────────────────────────────────────────────────────

    private void buildUi() {
        View root = getLayoutInflater().inflate(R.layout.activity_log, null);

        mGameMeta = (TextView) root.findViewById(R.id.log_game_meta);
        mGameBody = (TextView) root.findViewById(R.id.log_game_body);
        mHubMeta = (TextView) root.findViewById(R.id.log_hub_meta);
        mHubBody = (TextView) root.findViewById(R.id.log_hub_body);
        mHubChips = (LinearLayout) root.findViewById(R.id.log_hub_chips);
        mCrashMeta = (TextView) root.findViewById(R.id.log_crash_meta);
        mCrashBody = (TextView) root.findViewById(R.id.log_crash_body);
        mCrashVerdict = (TextView) root.findViewById(R.id.log_crash_verdict);
        mCrashDisable = (TextView) root.findViewById(R.id.log_crash_disable);
        mCrashDisable.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { promptDisableSuspect(); }
        });
        mCrashClean = (TextView) root.findViewById(R.id.log_crash_clean);
        mCrashChips = (LinearLayout) root.findViewById(R.id.log_crash_chips);
        mCrashChipScroll = root.findViewById(R.id.log_crash_chip_scroll);

        root.findViewById(R.id.log_game_copy).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                copy(Trans.get(LogActivity.this, R.string.log_game_title), mShownGame);
            }
        });
        root.findViewById(R.id.log_hub_copy).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                copy(Trans.get(LogActivity.this, R.string.log_hub_title), mShownHub);
            }
        });
        root.findViewById(R.id.log_crash_copy).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                copy(Trans.get(LogActivity.this, R.string.log_crash_title), mShownCrash);
            }
        });

        // F20：导出全部日志。复用 row_action 范式（图标圈 + 标题/副标题 + 箭头），
        // ⚠️ bindAction 会**从行根**findViewById —— include 多次时 id 会重复（见 Util 注释）。
        // ★ 第 142 轮：这一行现在给**两个出口**（完整 / 脱敏）⇒ 先弹一道门选。
        Util.bindAction(root, R.id.log_row_export, R.drawable.ic_download,
                R.string.log_export, R.string.log_export_sub, new Runnable() {
                    @Override public void run() { promptExport(); }
                });

        // 第 250 轮（7.3g）：外部日志分析（别人发来的 .txt / 存档里的崩溃报告）
        Util.bindAction(root, R.id.log_row_open, R.drawable.ic_folder,
                R.string.log_open, R.string.log_open_sub, new Runnable() {
                    @Override public void run() { promptOpen(); }
                });

        Util.applySystemInsets(root);
        setContentView(root);

        // 布局里那些静态文案已搬到 Java（见 Trans）：布局够不到用户语言包
        Trans.bind(root, R.id.tx_log_game_title, R.string.log_game_title);
        Trans.bind(root, R.id.log_game_copy, R.string.log_copy);
        Trans.bind(root, R.id.tx_log_hub_title, R.string.log_hub_title);
        Trans.bind(root, R.id.log_hub_copy, R.string.log_copy);
        Trans.bind(root, R.id.tx_log_crash_title, R.string.log_crash_title);
        Trans.bind(root, R.id.log_crash_copy, R.string.log_copy);

    }

    // ── 读取（全部在后台线程） ────────────────────────────────────────────

    private void reload() {
        mGameMeta.setText(Trans.get(LogActivity.this, R.string.log_loading));
        mGameBody.setText("");
        mHubMeta.setText(Trans.get(LogActivity.this, R.string.log_loading));
        mHubBody.setText("");
        mHubChips.removeAllViews();
        mCrashMeta.setText(Trans.get(LogActivity.this, R.string.log_loading));
        mCrashBody.setText("");
        mCrashChips.removeAllViews();
        mCrashClean.setVisibility(View.GONE);
        hideVerdict();

        final int stamp = ++mLoadStamp;
        new Thread(new Runnable() {
            @Override public void run() {
                final Snap snap = readAll();
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (stamp != mLoadStamp) return;   // 过期结果：丢弃
                        apply(snap);
                    }
                });
            }
        }, "log-read").start();
    }

    /**
     * 一次读取的结果。
     * ⚠️ 包级可见（不是 private）：dev 口 `dev_logs_export` 与自检的导出用例
     *   都要自己拼一份快照喂给 {@link #compose}。字段也一律包级。
     */
    static final class Snap {
        Doc game;
        Doc[] hub = new Doc[0];
        List<Doc> crashes = new ArrayList<Doc>();
        boolean dataRootMissing;
    }

    private Snap readAll() { return readAll(this); }

    /**
     * 读三个源。
     * ★ 是 static 的（而不是只做实例方法）**有明确用途**：dev 口的
     *   `dev_logs_export` 与自检的"导出内容完整性"用例都要在**没有本 Activity**
     *   的情况下拿到同一份快照 —— 若各写一份"读日志"的逻辑，导出的内容与页面看到的
     *   就会慢慢分叉（本轮 F19/F20 反复吃过这个亏：同一件事必须只有一个实现）。
     */
    /**
     * 插件只读数据面（v6）：**当前存在的**日志与崩溃报告文件，按页面同样的三个源。
     *
     * <p>与 {@link #readAll(Context)} 共用同一组 {@link #HUB_FILES} / 目录口径；
     * 不加载正文（插件自己用 {@code PluginApi.open()} 读），避免一次性读进大文件。
     */
    static List<File> pluginLogFiles(Context ctx) {
        List<File> out = new ArrayList<File>();
        if (ctx == null) return out;
        File dataRoot = Data.dataRoot(ctx);
        if (dataRoot != null) {
            File game = new File(dataRoot, "last_log.txt");
            if (game.isFile()) out.add(game);
        }
        File hub = Data.hubDir(ctx);
        if (hub != null) {
            for (int i = 0; i < HUB_FILES.length; i++) {
                File f = new File(hub, HUB_FILES[i]);
                if (f.isFile()) out.add(f);
            }
        }
        File cdir = dataRoot == null ? null : new File(dataRoot, "crashes");
        File[] fs = cdir != null && cdir.isDirectory() ? cdir.listFiles() : null;
        if (fs != null) {
            Arrays.sort(fs, new Comparator<File>() {
                @Override public int compare(File a, File b) {
                    return b.getName().compareTo(a.getName());
                }
            });
            for (File f : fs) if (f.isFile()) out.add(f);
        }
        return out;
    }

    static Snap readAll(Context ctx) {
        Snap s = new Snap();
        File dataRoot = Data.dataRoot(ctx);
        if (dataRoot == null) {
            s.dataRootMissing = true;
            return s;
        }
        s.game = new Doc("last_log.txt", Trans.get(ctx, R.string.log_game_title),
                new File(dataRoot, "last_log.txt"));
        s.game.load();

        File hub = Data.hubDir(ctx);
        s.hub = new Doc[HUB_FILES.length];
        for (int i = 0; i < HUB_FILES.length; i++) {
            s.hub[i] = new Doc(HUB_FILES[i], Trans.get(ctx, HUB_LABELS[i]),
                    new File(hub, HUB_FILES[i]));
            s.hub[i].load();
        }

        // 崩溃报告：按文件名倒序（名字就是写入时的毫秒时间戳 ⇒ 字典序 = 时间序）
        File cdir = new File(dataRoot, "crashes");
        File[] fs = cdir.isDirectory() ? cdir.listFiles() : null;
        if (fs != null) {
            Arrays.sort(fs, new Comparator<File>() {
                @Override public int compare(File a, File b) {
                    return b.getName().compareTo(a.getName());
                }
            });
            for (File f : fs) {
                if (!f.isFile()) continue;
                Doc d = new Doc(f.getName(), f);
                d.load();
                s.crashes.add(d);
            }
        }
        return s;
    }

    /** 三个源里至少有一个真的存在（全都不存在时没必要让用户白走一趟 SAF 选择器） */
    static boolean hasAnyLog(Snap s) {
        if (s == null) return false;
        if (s.game != null && s.game.file != null && s.game.file.isFile()) return true;
        if (s.hub != null) {
            for (Doc d : s.hub) if (d.file != null && d.file.isFile()) return true;
        }
        return s.crashes != null && !s.crashes.isEmpty();
    }

    // ── 回填 UI ───────────────────────────────────────────────────────────

    private void apply(Snap s) {
        mSnap = s;
        if (s.dataRootMissing) {
            mGameMeta.setText(Trans.get(LogActivity.this, R.string.log_no_storage));
            mHubMeta.setText("");
            mCrashMeta.setText("");
            mCrashChipScroll.setVisibility(View.GONE);
            return;
        }

        // ── 卡 1：游戏日志 ──
        mShownGame = s.game;
        mGameMeta.setText(metaOf(s.game, Trans.get(LogActivity.this, R.string.log_slot_fmt, Data.currentSlot(this))));
        mGameBody.setText(highlight(s.game.text, Trans.get(LogActivity.this, R.string.log_game_missing_hint)));

        // ── 卡 2：启动器日志 ──
        mHubDocs = s.hub;
        if (mHubIndex < 0 || mHubIndex >= mHubDocs.length) mHubIndex = 0;
        // 默认选中第一份「存在」的报告，省得进来先看到一句"还没生成"
        if (mHubDocs[mHubIndex].file == null || !mHubDocs[mHubIndex].file.isFile()) {
            for (int i = 0; i < mHubDocs.length; i++) {
                if (mHubDocs[i].file != null && mHubDocs[i].file.isFile()) { mHubIndex = i; break; }
            }
        }
        mountHubChips();
        showHub(mHubIndex);

        // ── 卡 3：崩溃报告 ──
        mCrashes = s.crashes;
        if (mCrashIndex >= mCrashes.size()) mCrashIndex = 0;
        mountCrashChips();
        showCrash(mCrashes.isEmpty() ? -1 : mCrashIndex);
        refreshCleanButton();
    }

    private void mountHubChips() {
        mHubChips.removeAllViews();
        for (int i = 0; i < mHubDocs.length; i++) {
            final int idx = i;
            boolean has = mHubDocs[i].file != null && mHubDocs[i].file.isFile();
            String label = Trans.get(LogActivity.this, HUB_LABELS[i]);
            if (!has) label = Trans.get(LogActivity.this, R.string.log_chip_absent_fmt, label);
            mHubChips.addView(makeChip(label, i == mHubIndex, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    mHubIndex = idx;
                    mountHubChips();
                    showHub(idx);
                }
            }));
        }
    }

    private void showHub(int i) {
        if (i < 0 || i >= mHubDocs.length) return;
        Doc d = mHubDocs[i];
        mShownHub = d;
        mHubMeta.setText(metaOf(d, null));
        mHubBody.setText(highlight(d.text, Trans.get(LogActivity.this, R.string.log_hub_missing_hint)));
    }

    private void mountCrashChips() {
        mCrashChips.removeAllViews();
        if (mCrashes.isEmpty()) {
            mCrashChipScroll.setVisibility(View.GONE);
            return;
        }
        mCrashChipScroll.setVisibility(View.VISIBLE);
        for (int i = 0; i < mCrashes.size(); i++) {
            final int idx = i;
            // 展示名 = 去掉扩展名的文件名（那就是毫秒时间戳），够短也够唯一
            String nm = mCrashes.get(i).label;
            if (nm.endsWith(".txt")) nm = nm.substring(0, nm.length() - 4);
            mCrashChips.addView(makeChip(nm, i == mCrashIndex, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    mCrashIndex = idx;
                    mountCrashChips();
                    showCrash(idx);
                }
            }));
        }
    }

    private void showCrash(int i) {
        if (i < 0 || i >= mCrashes.size()) {
            mShownCrash = null;
            mCrashMeta.setText(Trans.get(LogActivity.this, R.string.log_crash_none));
            mCrashBody.setText("");
            hideVerdict();
            return;
        }
        Doc d = mCrashes.get(i);
        mShownCrash = d;
        int keep = Config.get().maxLogFiles();
        mCrashMeta.setText(Trans.get(LogActivity.this, R.string.log_crash_meta_fmt,
                mCrashes.size(), keep, fmtTime(d.mtime)));
        mCrashBody.setText(highlight(d.text, ""));
        analyzeCrash(d);
    }

    // ── F23：崩溃分析（结论写在正文之前）────────────────────────────────────

    private void hideVerdict() {
        mAnalyzeStamp++;          // 让在途的分析结果作废
        mShownVerdict = null;
        mCrashVerdict.setText("");
        mCrashVerdict.setVisibility(View.GONE);
        syncDisableButton();
    }

    private void showVerdict(String text) {
        if (text == null || text.isEmpty()) {
            hideVerdict();
            return;
        }
        mCrashVerdict.setText(text);
        mCrashVerdict.setVisibility(View.VISIBLE);
        syncDisableButton();
    }

    /**
     * 「停用」按钮只在**单一嫌疑人**时出现 —— 判据复用 {@link CrashAnalysis#blamedInternals}。
     * ★ 并列时点哪一个都不对（与崩溃弹窗的「忽略它并再试」同一条口径）；认不出 / 原版崩 ⇒ GONE。
     */
    private void syncDisableButton() {
        if (mCrashDisable == null) return;
        java.util.List<String> names = CrashAnalysis.blamedNames(mShownVerdict);
        mDisableInternal = CrashAnalysis.soleSuspect(mShownVerdict);
        mDisableName = names.size() == 1 && names.get(0) != null ? names.get(0) : "";
        if (mDisableInternal.isEmpty()) {
            mCrashDisable.setVisibility(View.GONE);
            return;
        }
        mCrashDisable.setText(Trans.get(this, R.string.crash_disable_btn_fmt,
                mDisableName.isEmpty() ? mDisableInternal : mDisableName));
        mCrashDisable.setVisibility(View.VISIBLE);
    }

    /**
     * 「停用这个模组」：只改游戏设置（{@link Mods#setEnabled}），**不动存档**。
     * ⚠️ 游戏还在跑 ⇒ 那一层自己拒绝（E_GAME_RUNNING），失败原因走
     *   {@link SettingsText#userReason}（与模组页 / 崩溃弹窗同一套话术）。
     */
    private void promptDisableSuspect() {
        final String internal = mDisableInternal;
        if (internal.isEmpty()) return;
        final String name = mDisableName.isEmpty() ? internal : mDisableName;
        final String slot = Data.currentSlot(this);
        new AlertDialog.Builder(this)
                .setTitle(R.string.crash_disable_title)
                .setMessage(Trans.get(this, R.string.crash_disable_msg_fmt, name))
                .setPositiveButton(R.string.crash_disable_ok, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        SettingsBin.Result r = Mods.setEnabled(LogActivity.this, slot, internal, false);
                        Toast.makeText(LogActivity.this,
                                r.ok ? Trans.get(LogActivity.this, R.string.crash_disable_done_fmt, name)
                                        : SettingsText.userReason(LogActivity.this, r),
                                Toast.LENGTH_LONG).show();
                        if (r.ok) mCrashDisable.setVisibility(View.GONE);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /**
     * 分析**当前显示的那一份**崩溃报告。
     *
     * ★ 两段式（便宜层先出结论、贵的那层再补）：
     *   ① 解析 + L1/L1b（只读报告，微秒级）⇒ 有结论就**立刻**显示；
     *   ② 没有结论才去扫模组表与 dex（一个 `DeepSpace` 就 10 MB）⇒ 期间显示"正在核对模组包…"。
     *   这样"游戏自己写明了归因"这种最常见、最便宜的情况**感觉不到等待**。
     *
     * ★ 为什么要缓存：来回点 chip 会把同一份报告分析很多遍，而 dex 扫描是秒级的。
     *   键 = 路径 + 大小 + mtime（改了/换了就是另一份）。
     * ★ 结果回来时要两道校验（stamp 且 mShownCrash 仍是它）—— 与 F7 那套"过期结果丢弃"同源。
     */
    /**
     * 崩溃结论 + v24 探针提示。
     *
     * <p>提示按**这份报告的时间**挑会话（{@link ProbeRunner#sessionNoteFor}）：昨天的崩溃
     * 不该贴今天的探针；12 小时以外一律不贴。
     */
    private String verdictText(Doc d, CrashAnalysis.Verdict v) {
        String text = CrashAnalysis.text(this, v);
        try {
            long when = d != null && d.file != null
                    ? d.file.lastModified() : System.currentTimeMillis();
            String note = ProbeRunner.sessionNoteFor(this, Data.currentSlot(this), when);
            if (note != null) text = note + "\n\n" + text;
        } catch (Throwable ignored) {
        }
        return text;
    }

    private void analyzeCrash(final Doc d) {
        if (d == null || d.file == null) {
            hideVerdict();
            return;
        }
        final String key = verdictKey(d);
        CrashAnalysis.Verdict cached = mVerdicts.get(key);
        if (cached != null) {
            mShownVerdict = cached;
            showVerdict(verdictText(d, cached));
            return;
        }
        final int stamp = ++mAnalyzeStamp;
        mShownVerdict = null;
        showVerdict(Trans.get(this, R.string.crash_verdict_pending));
        new Thread(new Runnable() {
            @Override public void run() {
                // ⚠️ 必须用 fullText()：页面那份 text 只有**尾部 400 行**，
                //    而报告头（Version / Mods / Likely Cause）在**最前面**（语料里最长一份 1044 行）
                final CrashAnalysis.Report parsed = CrashAnalysis.parse(d.fullText());
                // judgeFull = 便宜层（L1/L1b/L2a，微秒级）+ 只在没结论时才扫 dex
                // ★ 第 361 轮：带上崩溃报告的写入时刻 —— 补丁启动记录只在"崩的那一局"才算数
                final long crashAt = d != null && d.file != null ? d.file.lastModified() : 0L;
                final CrashAnalysis.Verdict full = CrashAnalysis.judgeFull(
                        LogActivity.this, parsed, Data.currentSlot(LogActivity.this), crashAt);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (stamp != mAnalyzeStamp || mShownCrash != d) return;
                        mVerdicts.put(key, full);
                        mShownVerdict = full;
                        showVerdict(verdictText(d, full));
                    }
                });
            }
        }, "crash-analyze").start();
    }

    /** 超出「日志保留份数」时才出现清理入口 —— 让 F3 那个配置项在这里真正生效。 */
    private void refreshCleanButton() {
        final int keep = Config.get().maxLogFiles();
        final int over = mCrashes.size() - keep;
        if (over <= 0) {
            mCrashClean.setVisibility(View.GONE);
            mCrashClean.setOnClickListener(null);
            return;
        }
        mCrashClean.setVisibility(View.VISIBLE);
        mCrashClean.setText(Trans.get(LogActivity.this, R.string.log_crash_clean_fmt, over, keep));
        mCrashClean.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(final View v) {
                new AlertDialog.Builder(LogActivity.this)
                        .setTitle(R.string.log_crash_clean_title)
                        .setMessage(Trans.get(LogActivity.this, R.string.log_crash_clean_msg_fmt, over, keep))
                        .setPositiveButton(R.string.delete, new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                doClean(over);
                            }
                        })
                        .setNegativeButton(R.string.cancel, null)
                        .show();
            }
        });
    }

    /**
     * 删掉最旧的 over 份。
     * ⚠️ 这是**删用户数据** ⇒ 前面必有确认弹窗（列出份数 + 明确"无法恢复"）；
     *    这里只做删除本身，并把失败次数如实回报，绝不静默吞掉。
     *    mCrashes 已是「新 -> 旧」序，所以取尾部 over 个即可。
     */
    private void doClean(int over) {
        // ★ 2026-12-06：删的是**当前槽**的崩溃报告（`crashes/` 算槽内容，备份会打包它）——
        //   和别的槽写一样过写门禁：游戏在跑时先别动，免得和"正在写报告 / 正在备份"撞车。
        if (WriteGate.blockedSlot(this, Data.currentSlot(this))) {
            Toast.makeText(this, Trans.get(this, R.string.slot_err_game_running),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        int failed = 0;
        for (int i = mCrashes.size() - over; i < mCrashes.size(); i++) {
            if (i < 0) continue;
            File f = mCrashes.get(i).file;
            if (f != null && f.isFile() && !f.delete()) failed++;
        }
        Toast.makeText(this, failed == 0
                        ? Trans.get(LogActivity.this, R.string.log_crash_clean_done_fmt, over)
                        : Trans.get(LogActivity.this, R.string.log_crash_clean_fail_fmt, failed),
                Toast.LENGTH_SHORT).show();
        reload();
    }

    // ── 小工具 ────────────────────────────────────────────────────────────

    private TextView makeChip(String text, boolean on, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12f);
        t.setPadding(dp(12), dp(7), dp(12), dp(7));
        t.setBackgroundResource(on ? R.drawable.chip_tab_on : R.drawable.chip_tab_off);
        t.setTextColor(getResources().getColor(on ? R.color.accent : R.color.fg_muted, getTheme()));
        t.setClickable(true);
        t.setFocusable(false);
        t.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(6));
        t.setLayoutParams(lp);
        return t;
    }

    /** meta 行的统一格式：`文件名 · 大小 · 时间 更新（只显示最后 N 行）` [+ 尾巴] */
    private CharSequence metaOf(Doc d, String tail) {
        if (d == null || d.file == null) return "";
        StringBuilder sb = new StringBuilder();
        if (!d.file.isFile()) {
            sb.append(Trans.get(LogActivity.this, R.string.log_not_generated_fmt, d.label));
        } else {
            sb.append(Trans.get(LogActivity.this, R.string.log_meta_fmt,
                    d.label, Util.formatSize(d.size), fmtTime(d.mtime)));
            if (d.truncated) {
                sb.append(Trans.get(LogActivity.this, R.string.log_meta_truncated, d.lines));
            }
        }
        if (tail != null) sb.append('\n').append(tail);
        return sb.toString();
    }

    /**
     * 正文渲染 + 异常行高亮。
     *
     * ★ 为什么值得做：日志的用法就是"扫一眼找异常"。`[E]` / `Exception` 行染成告警色后，
     *   几百行里哪几行要看是瞬间的事 —— 这比给每行加 grep 按钮便宜得多。
     * ⚠️ 逐行 subSequence().toString() 会有一次分配，400 行量级无感；真到几万行再加索引。
     */
    private CharSequence highlight(String text, String emptyHint) {
        if (TextUtils.isEmpty(text)) return emptyHint;
        SpannableStringBuilder sb = new SpannableStringBuilder(text);
        int warn = getResources().getColor(R.color.chip_fg_warn, getTheme());
        int start = 0;
        int n = text.length();
        while (start < n) {
            // ⚠️ 定位必须在**原始 String** 上做：SpannableStringBuilder 只实现 CharSequence，
            //    没有 indexOf（本轮编译期就踩了这个），但两者的下标是同一套，可混用。
            int end = text.indexOf('\n', start);
            if (end < 0) end = n;
            if (isErrorLine(text, start, end)) {
                sb.setSpan(new ForegroundColorSpan(warn), start, end,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            start = end + 1;
        }
        return sb;
    }

    private boolean isErrorLine(String s, int a, int b) {
        String line = s.substring(a, b);
        return line.contains("[E]") || line.contains("Exception")
                || line.contains("Error") || line.contains("FAIL");
    }

    private void copy(String what, Doc d) {
        if (d == null || TextUtils.isEmpty(d.text)) {
            Toast.makeText(this, R.string.log_copy_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText(what, d.text));
        Toast.makeText(this, Trans.get(LogActivity.this, R.string.log_copied_fmt, what), Toast.LENGTH_SHORT).show();
    }

    // ── F20：一键导出全部日志 ──────────────────────────────────────────────

    /**
     * 「导出日志」这一行的**门**（第 142 轮）：完整（原始）与脱敏（分享用）二选一。
     *
     * <p>形状照抄槽页那条「整槽导入导出」：**一行 = 一件事，同一件事的两条路在一道门里选**
     *   （REF §84）。⚠️ **原始那项排在最前**（下标 0）—— 老行为的下标不变。
     *
     * <p>★ 为什么值得分两个出口：这份文件是**要发出去的**（报 bug 时贴给别人），
     *   而实测它带着 21 处绝对路径（含用户起的槽名）、设备型号、GL 驱动串
     *   —— 见 {@link CrashScrub} 的类注释。但**自己留档**时那些信息恰恰有用
     *   ⇒ 不做成"一律脱敏"，而是让用户在动手前就知道自己在导出哪一种。
     */
    // ── 第 250 轮（7.3g）：分析**外部**日志 ──────────────────────────────

    /** 选一个 .txt（别人的崩溃日志也行）—— 只读，不改任何东西 */
    private void promptOpen() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        try {
            startActivityForResult(i, REQ_OPEN);
        } catch (Throwable t) {
            Toast.makeText(this, R.string.log_open_no_picker, Toast.LENGTH_LONG).show();
        }
    }

    /** 读回来（后台）→ {@link CrashAnalysis#analyzeText}（没有槽上下文，最多到 L2）→ 弹结论 */
    private void analyzeExternal(final android.net.Uri uri) {
        new Thread(new Runnable() {
            @Override public void run() {
                String text = null;
                String err = null;
                try {
                    text = readUriText(uri, 4L * 1024 * 1024);
                } catch (Throwable t) {
                    err = t.getMessage();
                }
                final String fText = text;
                final String fErr = err;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fText == null) {
                            alert(Trans.get(LogActivity.this, R.string.log_open_title),
                                    "too-big".equals(fErr)
                                            ? Trans.get(LogActivity.this, R.string.log_open_too_big)
                                            : Trans.get(LogActivity.this, R.string.log_open_fail));
                            return;
                        }
                        CrashAnalysis.Verdict v = CrashAnalysis.analyzeText(fText);
                        if (v == null) {
                            alert(Trans.get(LogActivity.this, R.string.log_open_title),
                                    Trans.get(LogActivity.this, R.string.log_open_empty));
                            return;
                        }
                        alert(Trans.get(LogActivity.this, R.string.log_open_title),
                                CrashAnalysis.text(LogActivity.this, v));
                    }
                });
            }
        }, "log-open").start();
    }

    /** 读文本（最多 `max` 字节；超限抛 `too-big`，由调用方翻成人话） */
    private String readUriText(android.net.Uri uri, long max) throws Exception {
        java.io.InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) throw new java.io.IOException("open");
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > max) throw new java.io.IOException("too-big");
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private void alert(String title, String msg) {
        if (CardStack.leaf(title, msg)) return;
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg)
                .setNegativeButton(R.string.close, null).show();
    }

    private void promptExport() {
        if (mSnap == null || !hasAnyLog(mSnap)) {
            Toast.makeText(this, R.string.log_export_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.log_export)
                .setItems(new String[]{
                        Trans.get(this, R.string.log_export_raw),
                        Trans.get(this, R.string.log_export_scrub)},
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                onClickExport(w == 1);
                            }
                        })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /**
     * 真正导出（`scrub` = 走脱敏那一档）。
     *
     * 顺序：**先把三源全文拼好，再叫出 SAF 选择器**。
     * ★ 为什么不是"先选位置、再读文件":若在读的时候才发现"一个源都没有"，用户已经
     *   白选了路径、还得再解释一遍为什么什么都没导出。先拼（很便宜：总量在几十 KB 级）
     *   就能在**动手前**给出"还没有任何日志可导出"。
     * ★ 拼装在后台线程：`fullText()` 会整读文件，几 MB 时放主线程就是一次卡顿；
     *   脱敏那一档还要读 `settings.bin` 取"已知敏感值"（{@link #readSecrets}）。
     */
    private void onClickExport(final boolean scrub) {
        if (mSnap == null || !hasAnyLog(mSnap)) {
            Toast.makeText(this, R.string.log_export_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        final Snap s = mSnap;
        new Thread(new Runnable() {
            @Override public void run() {
                final Composed c = build(LogActivity.this, s,
                        exportHeader(LogActivity.this, scrub), mVerdicts, scrub);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        mExportText = c.text;
                        mExportScrub = scrub;
                        mExportHits = c.hits;
                        // ★ 第 177 轮（杀后台 P0）：把"这次是脱敏还是原件"写进内部存储。
                        //   进程在选择器打开时被杀 ⇒ 重建后 mExportScrub 变回 false，
                        //   旧代码就会把**原件**拼出来写出去（用户点的是脱敏）。
                        JSONObject meta = new JSONObject();
                        try {
                            meta.put("scrub", scrub);
                            meta.put("hits", c.hits);
                        } catch (Throwable ignored) {
                        }
                        Pending.put(LogActivity.this, PEND_EXPORT, meta);
                        try {
                            startActivityForResult(
                                    Exporter.createDoc(exportFileName(), "text/plain"), REQ_EXPORT);
                        } catch (android.content.ActivityNotFoundException e) {
                            // 极简 ROM 上可能一个能收 ACTION_CREATE_DOCUMENT 的应用都没有
                            mExportText = null;
                            Pending.clear(LogActivity.this, PEND_EXPORT);
                            Toast.makeText(LogActivity.this, R.string.log_export_no_picker,
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "log-export-build").start();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_OPEN) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                analyzeExternal(data.getData());
            }
            return;
        }
        if (req != REQ_EXPORT) return;
        // ★ 第 177 轮：**无论成败先取走磁盘待办**（与 SlotIo/BatchIo 同一条纪律）。
        final JSONObject pend = Pending.take(this, PEND_EXPORT);
        // 用户取消（返回键 / 不选）⇒ 什么都不做，也不弹"失败"（那不是失败）
        if (res != RESULT_OK || data == null || data.getData() == null) {
            mExportText = null;
            mExportScrub = false;
            mExportHits = 0;
            return;
        }
        final android.net.Uri uri = data.getData();
        // 兼容被系统回收后重建的情况：正文丢了就重拼一份（读盘很便宜，比重导一次强）
        // ⚠️ 重拼挪进下面那个**后台线程**：F23 的结论在"认不出"时会扫 dex，
        //    在 UI 线程里做就是一次可感知的卡顿（原来这里只拼文本，所以放在外面没问题）。
        String pre = mExportText;
        boolean scrub = mExportScrub;
        int hits = mExportHits;
        if (pre == null) {
            // 🔴 正文丢了 ⇒ **模式必须从磁盘待办里来**。两样都没有时**不许猜**：
            //   按旧代码的默认（false = 原件）重拼，用户点的是"脱敏"，导出的却是原件 ——
            //   那是隐私承诺失效。宁可明说"目标丢了，请重试"。
            Boolean mode = exportScrubOf(mExportScrub, pend);
            if (mode == null) {
                mExportText = null;
                mExportScrub = false;
                mExportHits = 0;
                Toast.makeText(this, R.string.pending_lost, Toast.LENGTH_LONG).show();
                return;
            }
            scrub = mode.booleanValue();
            hits = pend.optInt("hits", 0);
        }
        final String fpre = pre;
        final boolean fscrub = scrub;
        final int fhits = hits;
        mExportText = null;
        mExportScrub = false;
        mExportHits = 0;
        new Thread(new Runnable() {
            @Override public void run() {
                final String text;
                final int nHidden;
                if (fpre != null) {
                    text = fpre;
                    nHidden = fhits;
                } else {
                    // 进程重建后 mSnap 可能还没读回来 ⇒ 现读一份（与页面同一实现）
                    Snap snap = mSnap;
                    if (snap == null) snap = readAll(LogActivity.this);
                    Composed cp = build(LogActivity.this, snap,
                            exportHeader(LogActivity.this, fscrub), mVerdicts, fscrub);
                    text = cp.text;
                    nHidden = cp.hits;
                }
                long n = 0;
                String err = null;
                try {
                    n = Exporter.writeText(LogActivity.this, uri, text);
                } catch (Throwable t) {
                    // ⚠️ 异常**必须说出来**：目标不可写、用户选的盘被拔了 —— 静默成功最坏
                    //   ★ 2026-10-15：但**不把异常原文当那句正文**（原来是 `t.getMessage()`，
                    //     用户看到 `ENOSPC (No space left on device)`）⇒ 认识的 errno 才翻。
                    android.util.Log.w("MDTLauncher", "log export failed", t);
                    err = Util.ioReason(LogActivity.this, t,
                            Trans.get(LogActivity.this, R.string.log_export_write_failed));
                }
                final String ferr = err;
                final long fn = n;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(LogActivity.this,
                                ferr == null
                                        ? (fscrub
                                            ? Trans.get(LogActivity.this,
                                                R.string.log_export_scrub_ok_fmt,
                                                Util.formatSize(fn), nHidden)
                                            : Trans.get(LogActivity.this,
                                                R.string.log_export_ok_fmt, Util.formatSize(fn)))
                                        : Trans.get(LogActivity.this, R.string.log_export_fail_fmt, ferr),
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "log-export-write").start();
    }

    /**
     * 这次导出到底是脱敏还是原件 —— **唯一判据**（第 177 轮，杀后台 P0）。
     *
     * <p>`memScrub` 是内存里记着的模式（正常路径）；正文丢了的时候只能靠磁盘待办
     * {@code pend}。两个都没有 ⇒ 返回 **null = 不知道**，调用方必须**拒绝导出**
     * （按 `false` 猜就是"用户点脱敏、导出原件"那条隐私 bug）。
     *
     * <p>提成纯函数是为了让自检能喂两向：{@code (false,null) -> null}、
     * {@code (false, {"scrub":true}) -> TRUE}、{@code (true,null) -> TRUE}。
     */
    static Boolean exportScrubOf(boolean memScrub, JSONObject pend) {
        if (memScrub) return Boolean.TRUE;
        // ★ `pend` 存在但**没有 scrub 键**（写日志时 JSON 构造失败）也不能猜：
        //   缺键 = 不知道这次是哪种模式 ⇒ 返回 null ⇒ 拒绝导出。
        if (pend == null || !pend.has("scrub")) return null;
        return Boolean.valueOf(pend.optBoolean("scrub", false));
    }

    /** 建议文件名：全 ASCII + 时间戳（`EXTRA_TITLE` 只是建议，用户能改） */
    private static String exportFileName() {
        return "mdt-logs-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(new Date()) + ".txt";
    }

    /**
     * 导出文件的**表头**（环境信息）—— 与正文拼装分开，方便自检单独验。
     *
     * ★ 为什么要带环境：这份文件是要**离开这台设备**的（导出给别人看）。
     *   排障时"哪个版本、哪个槽、什么机器、什么 ABI"决定了日志怎么读：
     *   同一个堆栈在 arm64 与 armeabi-v7a 上、在 4K 页与 64K 页的机器上含义不同
     *   （本项目的 ELF 对齐判据就是按页大小算的）。
     */
    static String exportHeader(Context ctx) {
        return exportHeader(ctx, false);
    }

    /**
     * 同上，`scrub` = 脱敏那一档（第 142 轮）。
     *
     * <p>★ **格式串只有一份** —— 只把三个**参数值**换掉：当前槽名 → `&lt;slot&gt;`、
     *   数据根 / HUB 路径 → `&lt;ext-data&gt;` / `&lt;int-data&gt;`、设备型号 → `&lt;device&gt;`。
     *   这样"两种导出的表头长得一样、只差敏感位"是结构上保证的，不是靠两处代码同步。
     * ⚠️ ABI / API / 页大小**照旧保留** —— 它们是排障判据（本项目 ELF 对齐就是按页大小算的），
     *   换掉它们等于把脱敏做成"把日志变没用"。
     */
    static String exportHeader(Context ctx, boolean scrub) {
        File root = Data.dataRoot(ctx);
        File hub = Data.hubDir(ctx);
        String ver;
        try {
            ver = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            ver = "?";
        }
        long page = Compat.pageSize();
        return Trans.get(ctx, R.string.log_export_head_fmt,
                new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()),
                ver,
                scrub ? CrashScrub.P_SLOT : Data.currentSlot(ctx),
                root == null ? Trans.get(ctx, R.string.log_export_absent)
                        : (scrub ? CrashScrub.P_EXT : root.getAbsolutePath()),
                hub == null ? Trans.get(ctx, R.string.log_export_absent)
                        : (scrub ? CrashScrub.P_EXT : hub.getAbsolutePath()),
                // ⚠️ 只有"厂商 + 型号"被换掉：`· Android 16 (API 36)` **留着** ——
                //   系统版本与 API 级别是排障判据（自检 ④ 照这条承诺红过一次）。
                CrashScrub.deviceFor(scrub, android.os.Build.MANUFACTURER + " "
                        + android.os.Build.MODEL)
                        + " · Android " + android.os.Build.VERSION.RELEASE
                        + " (API " + android.os.Build.VERSION.SDK_INT + ")",
                TextUtils.join(", ", android.os.Build.SUPPORTED_ABIS),
                page <= 0 ? "?" : (page + " B"));
    }

    /**
     * 把三个源拼成**一个**导出文件。
     *
     * ★ 是 static 纯拼装（不碰 UI、不弹窗）⇒ 自检可以直接喂一份**人造快照**进来，
     *   断言"每一段的具体内容都在"。这是"导出漏了一段"这类错误唯一的判据 ——
     *   它不崩、不报错、文件大小也像样，只有逐段比对内容才能抓到。
     * ⚠️ 用 {@link Doc#fullText()}（全文）而**不是** {@code d.text}（尾部 400 行）。
     */
    static String compose(Context ctx, Snap s, String header) {
        return compose(ctx, s, header, null);
    }

    /**
     * 同上，但可以带一份**已算好的结论缓存**（页面实例有；dev 口/自检没有 ⇒ 现算）。
     * ★ 为什么导出要带结论（2026-10-08 补）：导出的文件是**交付物** —— 用户报 bug 时发出来的
     *   就是它；结论只活在页面上等于让收件人自己重新分析一遍。而且这一步本来就在**后台线程**里跑
     *   （见 {@link #onClickExport}），多算一次归因不影响交互。
     */
    static String compose(Context ctx, Snap s, String header,
                          java.util.Map<String, CrashAnalysis.Verdict> cache) {
        return build(ctx, s, header, cache, false).text;
    }

    /** 一次拼装的结果：正文 + **脱敏隐去了多少处**（`scrub=false` 时恒为 0） */
    static final class Composed {
        final String text;
        final int hits;

        Composed(String text, int hits) {
            this.text = text;
            this.hits = hits;
        }
    }

    /**
     * 拼装（`scrub` = 拼完再整体跑一遍 {@link CrashScrub}）。
     *
     * <p>★ 为什么剥离放在**拼完之后、对整段文本**做一次（而不是每段各自剥）：
     *   ① 表头与正文之间不会有"只剥了一边"的缝；② 计数只有一个口径（界面那句"隐去 N 处"）；
     *   ③ 自检可以直接喂任意文本给 {@link CrashScrub#scrub} —— 判据不必穿过 UI。
     */
    static Composed build(Context ctx, Snap s, String header,
                          java.util.Map<String, CrashAnalysis.Verdict> cache, boolean scrub) {
        StringBuilder sb = new StringBuilder();
        sb.append(header).append("\n\n");

        // ① 游戏日志
        sb.append(Trans.get(ctx, R.string.log_export_s1)).append('\n');
        appendDoc(sb, ctx, s == null ? null : s.game);
        sb.append('\n');

        // ② 启动器日志（六份，缺的也列出来 —— "哪份没有"本身是排障信息）
        sb.append(Trans.get(ctx, R.string.log_export_s2)).append('\n');
        if (s == null || s.hub == null || s.hub.length == 0) {
            sb.append(Trans.get(ctx, R.string.log_export_absent)).append('\n');
        } else {
            for (Doc d : s.hub) appendDoc(sb, ctx, d);
        }
        sb.append('\n');

        // ③ 崩溃报告（已在 readAll 里按新 -> 旧排好，导出沿用同一顺序）
        int n = (s == null || s.crashes == null) ? 0 : s.crashes.size();
        sb.append(Trans.get(ctx, R.string.log_export_s3_fmt, n)).append('\n');
        if (n == 0) {
            sb.append(Trans.get(ctx, R.string.log_export_absent)).append('\n');
        } else {
            for (Doc d : s.crashes) appendCrashDoc(sb, ctx, d, cache);
        }
        if (!scrub) return new Composed(sb.toString(), 0);
        CrashScrub.Result r = CrashScrub.scrub(sb.toString(), readSecrets(ctx));
        return new Composed(r.text, r.hits);
    }

    /**
     * 「本来就知道的敏感值」——本槽 `settings.bin` 的 `name` / `ip` / `usid-*` / `uuid`
     * + `server_list.json` 里的地址（{@link CrashScrub.Secrets}）。
     *
     * <p>🔴 **读不出来不算失败**：日志脱敏是"锦上添花"那一层，绝不能因为设置文件损坏
     *   就让用户**导不出日志**（那才是最坏的结果：本来要报 bug，结果什么也拿不到）。
     *   ⇒ 这里一律吞掉异常，能取多少取多少；通用模式（路径 / IPv4 / 设备型号）照样生效。
     * ⚠️ 会读盘 ⇒ 只在后台线程调用（{@link #onClickExport} / dev 口）。
     */
    static CrashScrub.Secrets readSecrets(Context ctx) {
        CrashScrub.Secrets out = new CrashScrub.Secrets();
        try {
            String slot = Data.currentSlot(ctx);
            File dir = Data.dirOf(ctx, slot);
            if (dir == null) return out;
            SettingsBin.Values v = SettingsBin.readSafe(new File(dir, SharePack.SETTINGS_FILE), null);
            out = CrashScrub.Secrets.from(v);
            File list = new File(dir, SharePack.DROP_FILE);
            if (list.isFile()) out.addAddressesFromJson(readTextFile(list));
        } catch (Throwable ignored) {
            // 见方法注释：读不到就退化成"只做通用模式"
        }
        return out;
    }

    /** 整个文件读成字符串（**只给 {@link #readSecrets} 用**；读不到给空串） */
    private static String readTextFile(File f) {
        try {
            byte[] b = SettingsBin.readAllBytes(f);
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    /** F23：崩溃报告那一段 = **结论行**（有结论时）+ 原文 */
    private static void appendCrashDoc(StringBuilder sb, Context ctx, Doc d,
                                       java.util.Map<String, CrashAnalysis.Verdict> cache) {
        CrashAnalysis.Verdict v = cachedVerdict(cache, d);
        if (v == null && d != null && d.file != null && d.file.isFile()) {
            // ⚠️ 现算时**没有**缓存的上下文也不怕：judgeFull 自己会扫 dex，而调用点都在后台线程
            v = CrashAnalysis.judgeFull(ctx, CrashAnalysis.parse(d.fullText()),
                    Data.currentSlot(ctx));
            if (cache != null) cache.put(verdictKey(d), v);
        }
        if (v != null) {
            String t = CrashAnalysis.text(ctx, v);
            if (!t.isEmpty()) {
                sb.append(Trans.get(ctx, R.string.log_export_verdict)).append('\n');
                sb.append(t.replace("\n", "\n    ")).append('\n');
            }
        }
        appendDoc(sb, ctx, d);
    }

    /** 结论缓存的键（页面与导出共用一份口径：**换了文件就不复用**） */
    static String verdictKey(Doc d) {
        return d == null || d.file == null ? ""
                : d.file.getAbsolutePath() + "|" + d.size + "|" + d.mtime;
    }

    private static CrashAnalysis.Verdict cachedVerdict(
            java.util.Map<String, CrashAnalysis.Verdict> cache, Doc d) {
        return cache == null ? null : cache.get(verdictKey(d));
    }

    /** 一段：`──────── 展示名（文件名）────────` + 全文（或"缺失"/"空文件"/"过大"说明） */
    private static void appendDoc(StringBuilder sb, Context ctx, Doc d) {
        // 展示名缺省退回文件名（崩溃报告就是靠这个 —— 它的文件名本身即时间戳，可读）
        String name = (d == null) ? "?"
                : (d.dispName != null ? d.dispName : (d.label != null ? d.label : "?"));
        String fn = (d == null || d.label == null) ? "?" : d.label;
        sb.append(Trans.get(ctx, R.string.log_export_sec_fmt, name, fn)).append('\n');
        if (d == null || d.file == null || !d.file.isFile()) {
            sb.append(Trans.get(ctx, R.string.log_export_absent)).append('\n');
            return;
        }
        String t = d.fullText();
        if (t == null || t.length() == 0) {
            sb.append(Trans.get(ctx, R.string.log_export_blank)).append('\n');
            return;
        }
        if (d.wholeTruncated) {
            sb.append(Trans.get(ctx, R.string.log_export_big_fmt,
                    Util.formatSize(d.file.length()), Util.formatSize(EXPORT_MAX_BYTES))).append('\n');
        }
        sb.append(t);
        if (!t.endsWith("\n")) sb.append('\n');
    }

    private static String fmtTime(long ms) {
        if (ms <= 0) return "?";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(ms));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ── 一份日志 ──────────────────────────────────────────────────────────

    /**
     * 一个文件的「元数据 + 正文」。
     * ★ 读是**惰性且幂等**的：readAll() 在后台线程里对每个文件调一次 load()，
     *   之后 UI 线程只读缓存 —— 点击 chip 切换报告不会触发任何磁盘 IO。
     * ⚠️ 包级可见（不是 private）：dev 口与自检都要自己造实例（见 {@link Snap}）。
     */
    static final class Doc {
        /** 文件名（也是崩溃报告的展示名 —— 它就是毫秒时间戳，够短也够唯一） */
        final String label;
        /** 页面/导出的展示名（可空 ⇒ 退回用 label）。启动器那六份走 strings 里的中文名 */
        final String dispName;
        final File file;
        long size;
        long mtime;
        /** **页面用**的正文：只保留尾部 {@link #MAX_LINES} 行 */
        String text;
        int lines;
        boolean truncated;
        private boolean loaded;

        /** **导出用**的全文（不截断）；与 text 分开缓存 —— 两者用途、体量都不同 */
        private String whole;
        private boolean wholeLoaded;
        /** fullText() 因超上限被截过（导出时会写一行说明，不静默） */
        boolean wholeTruncated;

        Doc(String label, File file) { this(label, null, file); }

        Doc(String label, String dispName, File file) {
            this.label = label;
            this.dispName = dispName;
            this.file = file;
        }

        void load() {
            if (loaded) return;
            loaded = true;
            if (file == null || !file.isFile()) return;
            size = file.length();
            mtime = file.lastModified();
            try {
                String raw = (file.length() <= MAX_WHOLE_BYTES)
                        ? Util.readText(file)
                        : readTailBytes(file, MAX_WHOLE_BYTES);

                String[] all = raw.split("\n");
                int total = all.length;
                int from = Math.max(0, total - MAX_LINES);
                StringBuilder sb = new StringBuilder();
                for (int i = from; i < total; i++) {
                    if (sb.length() > 0) sb.append('\n');
                    // 兜掉 CRLF 的 \r，否则 monospace 下每行尾会多一个方块
                    String ln = all[i];
                    if (ln.endsWith("\r")) ln = ln.substring(0, ln.length() - 1);
                    sb.append(ln);
                }
                text = sb.toString();
                lines = total - from;
                truncated = from > 0;
            } catch (IOException e) {
                text = "read failed: " + e;
            } catch (OutOfMemoryError e) {
                text = "file too large: " + size + " B";
            }
        }

        /**
         * **全文**（导出用）——★ 与 {@link #load()} 的关键差别：**不截断到 400 行**。
         *
         * 🔴 为什么不复用 `text`：页面显示可以只给尾部（用户是站着看的，能接受"只显示最后
         *   400 行"的提示），而导出的文件是**交付物** —— 交给别人之后没人会去追问
         *   "最前面那几百行去哪了"。两者混用一次，就会在**没有任何征兆**的情况下
         *   丢掉启动阶段的关键日志。
         *
         * ⚠️ 超过 {@link #EXPORT_MAX_BYTES} 时读**尾部**并置 {@link #wholeTruncated}
         *   （宁可丢老内容也不 OOM；调用方会写明"只导出最后 N"）。
         */
        String fullText() {
            if (wholeLoaded) return whole;
            wholeLoaded = true;
            if (file == null || !file.isFile()) { whole = null; return whole; }
            try {
                if (file.length() <= EXPORT_MAX_BYTES) {
                    whole = Util.readText(file);          // 已按行读，\r 已被丢掉
                } else {
                    wholeTruncated = true;
                    whole = readTailBytes(file, EXPORT_MAX_BYTES);
                }
                // 尾部字节路径没有逐行处理过 ⇒ 这里统一 CRLF（导出的文件要么给人看、
                // 要么被人拿去 grep，混着 \r 是纯噪声）
                if (whole != null) whole = whole.replace("\r\n", "\n").replace('\r', '\n');
            } catch (IOException e) {
                whole = "read failed: " + e;
            } catch (OutOfMemoryError e) {
                whole = "file too large: " + file.length() + " B";
            }
            return whole;
        }
    }

    /**
     * 只读文件尾部的 n 字节。
     * ⚠️ 截断点可能落在 UTF-8 多字节序列中间 ⇒ 头部会出现一个 U+FFFD。
     *    这是有意的取舍：为了读一个几 MB 的日志去扫整个文件不值得，
     *    而"第一个字符是乱码"对排障毫无影响。
     */
    private static String readTailBytes(File f, int n) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            long len = raf.length();
            long start = Math.max(0, len - n);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            return new String(buf, "UTF-8");
        } finally {
            raf.close();
        }
    }
}
