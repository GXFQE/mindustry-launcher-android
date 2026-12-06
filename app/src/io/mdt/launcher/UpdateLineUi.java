package io.mdt.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 「更新线路」卡片：一张卡里维护**线路表**（内置 + 用户新增），勾选的先后就是尝试顺序。
 *
 * <p>★ 结构与「信任的证书」同一套（共用 {@link CardTable}）：一行一条，内置的排在前面、
 *   删不掉；用户新增的排在后面、行尾一个「移除」。区别是这张表**多选排序**：
 *   行首打勾并带序号（「✓1」「✓2」…），序号就是下载时的尝试顺序；再点一下取消、
 *   后面的序号顺延。</p>
 *
 * <p>★ 「直连」排在表的第一行，也是一条可勾的线路（勾上就按勾选顺序参与）——
 *   它是兜底：<b>关卡片时如果一条都没勾，会自动把直连勾上</b>，不会留下空链。</p>
 *
 * <p>★ 卡里只有两个动作行（与证书卡的「导入证书文件」同一类东西）：
 *   「添加镜像…」在**同一张卡**里 {@code pushInput}，不换窗口；「测速」开始 / 取消测速。
 *   测速只测勾上的线路、按勾选顺序跑；结果写在各自那一行上（「测速 1.2 s」「测速 超时」），
 *   列表就地重建 —— 没有「选一条线路」二级弹窗，也没有另开一屏的结果页。卡级按钮只有「关闭」。</p>
 *
 * <p>★ 正常下载**不测速**：{@link Mirrors#downloadCandidates} 只是按链的顺序试；
 * 测速只有点「测速」那一行才跑（后台线程）。</p>
 *
 * <p>★ 测速本身**不落盘任何样本**（16 KB 读进内存就丢），只写一个
 * `app_hub/mirror-test.lock` 开始标记；正常结束/取消会自己删。进程被
 * `force-stop` 时这个标记会留下 —— 由 {@link UpdateCleanup#sweep} 在下次
 * 启动时清掉，不会让界面卡在「测速中」。</p>
 */
final class UpdateLineUi {

    /** 测速结果 / 结束语在内存里留多久（进程活着的范围内；被杀就没了）。 */
    private static final long LAST_TTL_MS = 30L * 60L * 1000L;

    private static volatile boolean sRunning;
    private static volatile boolean sStop;
    private static volatile List<MirrorTest.Result> sLast;
    private static volatile long sLastAt;
    /** 这一轮测速的一句话状态（进行中 / 已取消 / 拿不到文件 / 没有测通的线路）。 */
    private static volatile String sNote;
    private static volatile long sNoteAt;
    /** 现在开着的那张卡（关掉就置空；重开时顶替它）。 */
    private static volatile Ui sUi;

    private UpdateLineUi() {}

    /** 设置页那一行点下来。已经开着就只重画一次（不叠第二张卡）。 */
    static void show(final Activity a, final Runnable changed) {
        Ui cur = sUi;
        if (cur != null && cur.isAlive(a)) {
            cur.render();
            return;
        }
        if (System.currentTimeMillis() - Math.max(sLastAt, sNoteAt) > LAST_TTL_MS) {
            sLast = null;
            sLastAt = 0;
            sNote = null;
            sNoteAt = 0;
        }
        new Ui(a, changed).open();
    }

    /**
     * 旧配置迁移（只做一次，判据 = `update_chain` 这个键在不在）：
     * 把旧的单选值并进镜像表 + 转成链，然后落盘。
     */
    private static void migrate() {
        if (Config.get().hasUpdateChain()) return;
        String legacy = Config.get().updateMirror();
        Config.get().setUpdateMirrors(
                Mirrors.withSelected(Config.get().updateMirrors(), legacy));
        Config.get().setUpdateChain(Mirrors.chainOf(legacy));
    }

    // ── 一张正开着的卡 ─────────────────────────────────────────────────────

    private static final class Ui {
        final Activity a;
        final Runnable changed;
        LinearLayout body;
        CardStack card;
        /** 测速那一行的副标题（进度原地改它，不重建整页）；没这一行时为 null。 */
        TextView testSub;
        /** 「添加镜像…」的输入页正压在上面 —— 这期间别给底下的列表页量高。 */
        boolean inputOpen;

        Ui(Activity a, Runnable changed) {
            this.a = a;
            this.changed = changed;
        }

        boolean isAlive(Activity other) {
            return other == a && !Util.dead(a) && card != null && card.isShowing();
        }

        void open() {
            sUi = this;
            migrate();
            card = new CardStack(a);
            body = new LinearLayout(a);
            body.setOrientation(LinearLayout.VERTICAL);
            render();
            card.setOnDismiss(new Runnable() {
                @Override public void run() {
                    if (sUi == Ui.this) sUi = null;
                    ensureFallback();
                }
            });
            card.root(Trans.get(a, R.string.set_update_line_title),
                    CardStack.wrap(a, body),
                    new CardStack.Btn(Trans.get(a, R.string.close), new Runnable() {
                        @Override public void run() { card.dismiss(); }
                    }));
            card.show();
        }

        /**
         * 正文整段重建：开头一句说明 + 线路表（四个预设 / 用户新增的镜像 / 直连）
         * + 「添加镜像…」+「测速」。勾上的行带序号；测速过的那几条副标题写耗时。
         */
        void render() {
            body.removeAllViews();
            body.addView(Util.cardNote(a, Trans.get(a, R.string.update_line_intro)));
            List<String> chain = Config.get().updateChain();
            List<MirrorTest.Result> rs = sLast;
            MirrorTest.Result best = fastest(rs);

            List<CardTable.Entry> rows = new ArrayList<CardTable.Entry>();
            // 直连排第一行：它也是可勾的一行（勾上就按勾选顺序参与）；
            // 关卡片时若一条都没勾，会自动把它勾上（见 ensureFallback）。
            MirrorTest.Result dir = find(rs, "");
            rows.add(new CardTable.Entry(Mirrors.DIRECT, Trans.get(a, R.string.update_line_direct),
                    sub(true, dir, dir == best), true, Mirrors.orderOf(chain, Mirrors.DIRECT)));
            for (String p : Mirrors.PRESETS) {
                MirrorTest.Result r = find(rs, p);
                rows.add(new CardTable.Entry(p, p, sub(true, r, r == best),
                        true, Mirrors.orderOf(chain, p)));
            }
            for (String c : customs()) {
                MirrorTest.Result r = find(rs, c);
                rows.add(new CardTable.Entry(c, c, sub(false, r, r == best),
                        false, Mirrors.orderOf(chain, c)));
            }
            body.addView(CardTable.build(a, rows, true, new CardTable.Listener() {
                @Override public void onPick(String key) { toggle(key); }

                @Override public void onRemove(String key) { confirmRemove(key); }
            }));

            body.addView(Util.cardRow(a, Trans.get(a, R.string.update_line_custom),
                    Trans.get(a, R.string.update_line_custom_why), new View.OnClickListener() {
                        @Override public void onClick(View v) { openCustomInput(); }
                    }));

            testSub = addTestRow(testRowSub());
            if (card != null && card.isShowing() && !inputOpen) card.remeasure();
        }

        /** 一行的副标题：「内置 / 自定义」+（可选）测速结果。 */
        private String sub(boolean builtin, MirrorTest.Result r, boolean fastest) {
            StringBuilder s = new StringBuilder(Trans.get(a,
                    builtin ? R.string.card_builtin : R.string.card_custom));
            if (r != null) s.append(" · ").append(timeText(r, fastest));
            return s.toString();
        }

        /** 关卡片时的兜底：一条都没勾 ⇒ 自动把直连勾上（落盘 + 刷新设置页副标题）。 */
        private void ensureFallback() {
            if (!Config.get().updateChain().isEmpty()) return;
            Config.get().setUpdateChain(
                    java.util.Collections.singletonList(Mirrors.DIRECT));
            if (changed != null && !Util.dead(a)) changed.run();
        }

        /** 点一行 = 勾上（排到队尾）/ 取消（后面的序号顺延）。 */
        private void toggle(String prefix) {
            Config.get().setUpdateChain(
                    Mirrors.toggle(Config.get().updateChain(), prefix));
            if (changed != null) changed.run();
            render();
        }

        /** 添加镜像：同一张卡里 pushInput；加进来就勾上（排到队尾）。 */
        private void openCustomInput() {
            if (card == null || !card.isShowing()) return;
            inputOpen = true;
            card.pushInput(Trans.get(a, R.string.update_line_custom_title),
                    "", Trans.get(a, R.string.update_line_custom_hint),
                    Trans.get(a, R.string.policy_save), new CardStack.OnText() {
                        @Override public void run(String text) {
                            String n = Mirrors.normalize(text);
                            if (n == null || Mirrors.AUTO.equals(n) || Mirrors.DIRECT.equals(n)) {
                                Toast.makeText(a, Trans.get(a, R.string.update_line_custom_bad),
                                        Toast.LENGTH_SHORT).show();
                                return;
                            }
                            List<String> table = customs();
                            if (Mirrors.isPreset(n) || table.contains(n)) {
                                Toast.makeText(a, Trans.get(a, R.string.update_line_dup),
                                        Toast.LENGTH_SHORT).show();
                                return;
                            }
                            Config.get().setUpdateMirrors(Mirrors.addCustom(table, n));
                            Config.get().setUpdateChain(
                                    Mirrors.toggle(Config.get().updateChain(), n));
                            if (changed != null) changed.run();
                            render();
                            inputOpen = false;
                            card.pop();
                        }
                    });
        }

        private void confirmRemove(final String prefix) {
            new AlertDialog.Builder(a)
                    .setTitle(R.string.update_line_remove_title)
                    .setMessage(prefix)
                    // 破坏性动作放 neutral（最左），不坐正按钮（REF §29 第 28 条）。
                    .setNeutralButton(R.string.card_remove, new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) { remove(prefix); }
                    })
                    .setPositiveButton(R.string.cancel, null)
                    .show();
        }

        private void remove(String prefix) {
            Config.get().setUpdateMirrors(Mirrors.removeCustom(customs(), prefix));
            Config.get().setUpdateChain(
                    Mirrors.chainRemove(Config.get().updateChain(), prefix));
            if (changed != null) changed.run();
            render();
            Toast.makeText(a, R.string.card_removed_toast, Toast.LENGTH_SHORT).show();
        }

        private String timeText(MirrorTest.Result r, boolean fastest) {
            String s = Trans.get(a, R.string.update_line_tested_fmt, statusText(a, r));
            if (fastest) s = s + " · " + Trans.get(a, R.string.update_line_fastest);
            return s;
        }

        // ── 测速（也是列表里的一行，与「导入证书文件」那一行同一种东西）──────────────

        /** 加「测速 / 取消测速 / 重新测速」那一行，返回它的副标题（进度原地改它）。 */
        private TextView addTestRow(CharSequence sub) {
            View row = Util.cardRow(a, testRowTitle(), sub, new View.OnClickListener() {
                @Override public void onClick(View v) { onTestClick(); }
            });
            body.addView(row);
            // cardRow 的第二行就是副标题（这一行**总是**给副标题）—— 测速进度原地改它，
            // 不整页重建（一次测速要刷十几次，重建会把列表反复换掉）。
            if (row instanceof LinearLayout) {
                LinearLayout box = (LinearLayout) row;
                if (box.getChildCount() > 1) return (TextView) box.getChildAt(1);
            }
            return null;
        }

        private CharSequence testRowTitle() {
            if (sRunning) return Trans.get(a, R.string.update_line_cancel_test);
            if (sLast != null && !sLast.isEmpty()) return Trans.get(a, R.string.update_line_retest);
            return Trans.get(a, R.string.update_line_test);
        }

        private CharSequence testRowSub() {
            if (sNote != null) return sNote;      // 进行中 / 已取消 / 拿不到文件 / 全灭
            return Trans.get(a, R.string.update_line_test_why);
        }

        /** 点测速那一行：没在跑就开始，正在跑就是取消；一条都没勾就先提示。 */
        private void onTestClick() {
            if (sRunning) {
                sStop = true;
                sNote = Trans.get(a, R.string.update_line_canceling);
                sNoteAt = System.currentTimeMillis();
                setTestSub(sNote);
                return;
            }
            if (Config.get().updateChain().isEmpty()) {
                Toast.makeText(a, Trans.get(a, R.string.update_line_no_chain),
                        Toast.LENGTH_SHORT).show();
                return;
            }
            startTest();
        }

        private void startTest() {
            sRunning = true;
            sStop = false;
            sLast = null;
            sLastAt = 0;
            sNote = Trans.get(a, R.string.update_line_checking);
            sNoteAt = 0;
            render();          // 那一行变成「取消测速 / 正在获取测速文件…」

            final List<String> candidates = Mirrors.testCandidates(Config.get().updateChain());
            final Activity act = a;
            new Thread(new Runnable() {
                @Override public void run() {
                    final File lock = new File(Paths.privateDir(act.getApplicationContext()),
                            "mirror-test.lock");
                    List<MirrorTest.Result> results = null;
                    String failure = null;
                    try {
                        try {
                            Util.atomicWriteText(lock, String.valueOf(System.currentTimeMillis()));
                        } catch (Throwable ignored) {
                        }
                        String testUrl = latestApkUrl();
                        if (testUrl == null) {
                            failure = Trans.get(act, R.string.update_line_no_test_file);
                        } else {
                            results = MirrorTest.run(testUrl, candidates,
                                    new MirrorTest.Progress() {
                                        @Override public void onProgress(int done, int total,
                                                                         String prefix) {
                                            Ui ui = sUi;
                                            if (ui != null) ui.progress(done, total);
                                        }
                                    },
                                    new MirrorTest.Stop() {
                                        @Override public boolean isStopped() { return sStop; }
                                    });
                        }
                    } catch (Throwable t) {
                        // 原始异常只进日志；界面给一句人话（项目规矩：类名/原始异常不上第一层）。
                        android.util.Log.i("MDTLauncher", "mirror test failed: " + t);
                        failure = Trans.get(act, R.string.update_line_no_test_file);
                    } finally {
                        // 正常结束 / 取消都删；被杀时删不掉 —— 交给启动 sweep。
                        try { lock.delete(); } catch (Throwable ignored) { }
                    }
                    final List<MirrorTest.Result> fr = results;
                    final String ff = failure;
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() { settle(act, fr, ff); }
                    });
                }
            }, "mdt-mirror-test").start();
        }

        void progress(final int done, final int total) {
            a.runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (!sRunning) return;
                    sNote = Trans.get(a, R.string.update_line_testing_fmt, done, total);
                    Ui ui = sUi;
                    if (ui != null) ui.setTestSub(sNote);
                }
            });
        }

        private void setTestSub(CharSequence text) {
            if (testSub != null && testSub.getParent() != null) testSub.setText(text);
        }
    }

    // ── 收尾 / 纯逻辑 ──────────────────────────────────────────────────────

    /** 测速线程收尾（**必须在 UI 线程**）：先落静态状态，再让还开着的卡重画那一行/那几行。 */
    private static void settle(Activity a, List<MirrorTest.Result> results, String failure) {
        sRunning = false;
        boolean canceled = sStop;
        sStop = false;
        sLast = null;
        sLastAt = 0;
        if (canceled) {
            sNote = Trans.get(a, R.string.update_line_canceled);
        } else if (results == null || results.isEmpty()) {
            sNote = failure == null ? Trans.get(a, R.string.update_line_none) : failure;
        } else {
            // 失败的也留着：那一行会写「测速 超时 / HTTP 404」，比一句「都没通」更能说明问题。
            sLast = results;
            sLastAt = System.currentTimeMillis();
            sNote = anyOk(results) ? null : Trans.get(a, R.string.update_line_none);
        }
        sNoteAt = System.currentTimeMillis();
        Ui ui = sUi;
        if (ui != null && !Util.dead(ui.a) && ui.card != null && ui.card.isShowing()) {
            ui.render();
        }
    }

    /** 用户新增的镜像表（只读；迁移在 {@link #migrate()} 里做过一次）。 */
    private static List<String> customs() {
        return Config.get().updateMirrors();
    }

    private static boolean anyOk(List<MirrorTest.Result> rs) {
        for (MirrorTest.Result r : rs) {
            if (r.ok()) return true;
        }
        return false;
    }

    /** 测速结果里找某个前缀那条；空前缀 = 直连（与 {@link MirrorTest} 的口径一致）。 */
    private static MirrorTest.Result find(List<MirrorTest.Result> rs, String prefix) {
        if (rs == null) return null;
        String want = prefix == null ? "" : prefix;
        for (MirrorTest.Result r : rs) {
            if (want.equals(r.prefix == null ? "" : r.prefix)) return r;
        }
        return null;
    }

    /** 耗时最短的那条「测通了」的线路（同一批结果里的对象，界面用身份比）。 */
    private static MirrorTest.Result fastest(List<MirrorTest.Result> rs) {
        MirrorTest.Result best = null;
        if (rs == null) return null;
        for (MirrorTest.Result r : rs) {
            if (!r.ok()) continue;
            if (best == null || r.ms < best.ms) best = r;
        }
        return best;
    }

    /** 上屏名：具体域名不翻译（预设 / 自定义前缀本身就是名字）。 */
    static String label(Context c, String prefix) {
        if (prefix == null) return "";
        if (Mirrors.DIRECT.equals(prefix)) return Trans.get(c, R.string.update_line_direct);
        return prefix;
    }

    private static String statusText(Context c, MirrorTest.Result r) {
        switch (r.status) {
            case OK:
                // 16 KB 的样本里 TLS/首字节占大头，换算成 KB/s 会显得所有镜像都只有个位数。
                // 这里只报“读这一段用了多久”——排序仍是按速度（同样 16 KB 下等价于耗时）。
                return String.format(Locale.US, "%.1f s", r.ms / 1000.0);
            case TIMEOUT:
                return Trans.get(c, R.string.update_line_timeout);
            case HTTP:
                return Trans.get(c, R.string.update_line_http_fmt, r.httpCode);
            case SHORT:
                return Trans.get(c, R.string.update_line_short);
            case NET:
                return Trans.get(c, R.string.update_line_net);
            case CANCELED:
            default:
                return Trans.get(c, R.string.update_line_canceled);
        }
    }

    /** 测速的目标文件：最新一个带 `mdt-launcher.apk` 的 release 的 browser URL。 */
    private static String latestApkUrl() throws Exception {
        // 只用来拿一个地址：给短超时，别让“取消”在拿列表这一层卡住半分钟。
        String json = UpdateClient.fetchText(UpdateUi.releasesUrl(), 512 * 1024,
                "application/json", 5000, 10000);
        List<GitHubReleases.Release> list = GitHubReleases.parseStrict(json);
        if (list == null) return null;
        for (GitHubReleases.Release r : list) {
            GitHubReleases.Asset asset = GitHubReleases.asset(r, UpdateUi.APK_ASSET);
            if (asset != null && asset.browserUrl != null && !asset.browserUrl.isEmpty()) {
                return asset.browserUrl;
            }
        }
        return null;
    }
}
