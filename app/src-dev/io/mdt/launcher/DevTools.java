package io.mdt.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * dev 直通口（`am start --es dev_xxx …` 那一整套）—— **开发工具，产品版不编进包**。
 *
 * <h3>为什么单独一个文件（2026-10-10）</h3>
 * 这一千多行只被 {@code MainActivity.checkDevIntent} 调用，而它只在 debuggable 构建里真的跑
 * （产品版点下去只会弹「开发直通口在产品版不可用」）⇒ 编进产品包纯属白占 dex。
 * 产品构建用 {@code app/src-release/io/mdt/launcher/DevTools.java}（空壳）顶替，
 * 见 {@code build.sh} 的 {@code [2/4] javac} 与 {@code docs/DEVELOPING.md} 的「dev 源集」。
 *
 * <h3>形状（为什么是"持有宿主"而不是"继承")</h3>
 * 这些方法用到的 15 个 helper（{@code alert}/{@code rescan}/{@code startVersion}…）**产品代码也在用**
 * ⇒ 不能连它们一起搬走。所以这里只持有 {@link MainActivity} 实例，把裸引用改成 {@code a.xxx}：
 * 方法体其余部分**逐字未动**，方法之间的互相调用也一行没改（它们仍是本类的实例方法）。
 *
 * 🔴 **两条纪律**：
 * ① 本类**只在 debuggable 构建里编译** ⇒ 改它的公开面（{@code check} 的签名）要**两种构建都过**；
 * ② 搬回去/搬进来新方法时，别忘了把宿主成员写成 {@code a.xxx}（裸名在这里编译不过，javac 会拦住）。
 */
final class DevTools {

    private final MainActivity a;

    private DevTools(MainActivity a) {
        this.a = a;
    }

    /** 唯一入口：MainActivity 的 onCreate / onNewIntent 各调一次。 */
    static void check(MainActivity a, Intent intent) {
        new DevTools(a).checkDevIntent(intent);
    }


    /**
     * 开发直通口：am start --es dev_xxx ... 直接驱动某条管线，
     * 供 adb 端到端验证（SAF 选择器 / 弹窗流程无法自动化）。
     * ★ 仅 debuggable 构建生效；发布形态（debuggable=false）里整段直接跳过。
     */
    private void checkDevIntent(Intent intent) {
        if (intent == null) return;
        boolean isDev = intent.hasExtra("dev_import_path")
                || intent.hasExtra("dev_msav_path")
                || intent.hasExtra("dev_m3_selftest")
                || intent.hasExtra("dev_saves")
                || intent.hasExtra("dev_launch_key")
                || intent.hasExtra("dev_health")
        || intent.hasExtra("dev_probetest")
                || intent.hasExtra("dev_new_slot")
                || intent.hasExtra("dev_assign_key")
                || intent.hasExtra("dev_settings")
                || intent.hasExtra("dev_setting_dump")
                || intent.hasExtra("dev_default_slot")
                || intent.hasExtra("dev_max_logs")
                || intent.hasExtra("dev_theme")
                || intent.hasExtra("dev_policy_set")
                || intent.hasExtra("dev_autobackup_test")
                || intent.hasExtra("dev_zip_list")
                || intent.hasExtra("dev_zip_import")
                || intent.hasExtra("dev_zip_confirm")
                || intent.hasExtra("dev_zip_export")
                || intent.hasExtra("dev_share_export")
                || intent.hasExtra("dev_cas_stats")
                || intent.hasExtra("dev_cas_gc")
                || intent.hasExtra("dev_cas_migrate")
        || intent.hasExtra("dev_casbench")
                // 第 415 轮：按条目 CAS（对象池）的 ingest / 物化 / ART 验收探针
                || intent.hasExtra("dev_casentry")
                // 目录 / symlink 能否当资产源（old 4.4b 的两个探针）
                || intent.hasExtra("dev_casentry_dir")
                || intent.hasExtra("dev_casentry_clean")
                || intent.hasExtra("dev_poolspike")
                || intent.hasExtra("dev_cas_ingest")
                || intent.hasExtra("dev_cas_info")
                || intent.hasExtra("dev_pkggc")
                || intent.hasExtra("dev_start")
                || intent.hasExtra("dev_pkg")
                || intent.hasExtra("dev_compat")
                || intent.hasExtra("dev_backup_restore")
                || intent.hasExtra("dev_logs_export")
                || intent.hasExtra("dev_mods_scan")
                || intent.hasExtra("dev_mods_toggle")
                || intent.hasExtra("dev_mods_import")
                || intent.hasExtra("dev_mods_copy")
                || intent.hasExtra("dev_maps_slot")
                || intent.hasExtra("dev_map_import")
                || intent.hasExtra("dev_maps_page")
                || intent.hasExtra("dev_mods_page")
                || intent.hasExtra("dev_bp_page")
                || intent.hasExtra("dev_saves_page")
                || intent.hasExtra("dev_about")
                || intent.hasExtra(BlueprintsActivity.EXTRA_DEV_IMPORT)
                || intent.hasExtra("dev_crash_analyze")
                || intent.hasExtra("dev_crash_corpus")
                || intent.hasExtra("dev_batch_export")
                || intent.hasExtra("dev_batch_import")
                || intent.hasExtra("dev_msch")
                || intent.hasExtra("dev_pluginprobe")
                || intent.hasExtra("dev_plugininstall")
                || intent.hasExtra("dev_pluginstatus")
                || intent.hasExtra("dev_pluginrestart")
                || intent.hasExtra("dev_pluginclear")
                || intent.hasExtra("dev_plugintrust")
                // 第 305 轮：更新器的 HTTP 探针（配合 PC 假服务 + adb reverse 验网络栈）
                || intent.hasExtra("dev_update_fetch")
                // 第 307 轮：更新器完整链路（拉清单 → 下载 → sha256 → 证书），不装包
                || intent.hasExtra("dev_update_run")
                // 第 308 轮：再往前一步 —— 过四道门后提交 PackageInstaller 会话
                || intent.hasExtra("dev_update_install")
                // 第 309 轮：界面链路（设置页那一行走的同一条路，只是把清单地址换成夹具）
                || intent.hasExtra("dev_update_ui")
                // 第 338 轮：插件自动更新（拉清单 → 比对内容哈希 → 下载 → 签名比对 → 装成待生效）
                //   用法：`--es dev_plugupdate 1` ⇒ 立刻跑一遍，报告写 hub/report-devtool.txt
                || intent.hasExtra("dev_plugupdate")
                // 第 345 轮：补丁机制 v1（导入 / 启用 / 停用 / 状态）—— 与界面共用同一批函数
                || intent.hasExtra("dev_patch_import")
                || intent.hasExtra("dev_patch_enable")
                || intent.hasExtra("dev_patch_disable")
                || intent.hasExtra("dev_patch_status")
                // 第 374 轮（v40）：页面钩子 / openPage 的真机验收口
                //   `--es dev_open_page maps|version|patches|resources|...`
                //   版本/补丁/资源页另给 `dev_open_key <版本 key>`，槽给 `dev_open_slot`
                || intent.hasExtra("dev_open_page");
        if (!isDev) return;
        if ((a.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
            Toast.makeText(a, R.string.dev_blocked_toast, Toast.LENGTH_SHORT).show();
            return;
        }

        // v40：直接开某一页（验 plugin_section 钩子 / openPage 映射；与插件接口同一个映射函数）
        String devOpen = intent.getStringExtra("dev_open_page");
        if (devOpen != null && !devOpen.isEmpty()) {
            String p = devOpen.trim();
            String slot = intent.getStringExtra("dev_open_slot");
            String key = intent.getStringExtra("dev_open_key");
            if (slot == null || slot.isEmpty()) {
                String cur = Data.currentSlot(a);          // 验收时省掉中文 extra
                slot = cur == null ? "" : cur;
            }
            Intent i = null;
            if ("version".equals(p) && key != null && !key.isEmpty()) {
                i = new Intent(a, VersionActivity.class);
                i.putExtra(VersionActivity.EXTRA_KEY, key);
                i.putExtra(VersionActivity.EXTRA_SLOT, slot);
            } else if ("patches".equals(p) && key != null && !key.isEmpty()) {
                i = new Intent(a, PatchesActivity.class);
                i.putExtra(PatchesActivity.EXTRA_KEY, key);
                i.putExtra(PatchesActivity.EXTRA_SLOT, slot);
            } else if ("resources".equals(p) && key != null && !key.isEmpty()) {
                String apk = "";
                String name = "";
                String ver = "";
                for (Versions.Entry e : Versions.scanAll(a)) {
                    if (e == null || !key.equals(e.key())) continue;
                    apk = e.apkPath == null ? "" : e.apkPath;
                    name = e.displayName(a);
                    ver = e.displayVersion();
                    break;
                }
                if (!apk.isEmpty()) {
                    i = new Intent(a, ResourcesActivity.class);
                    i.putExtra(ResourcesActivity.EXTRA_APK, apk);
                    i.putExtra(ResourcesActivity.EXTRA_NAME, name);
                    i.putExtra(ResourcesActivity.EXTRA_VERSION, ver);
                    i.putExtra(ResourcesActivity.EXTRA_SLOT, slot);
                }
            } else {
                i = PluginPages.intent(a, p, slot);
            }
            if (i != null) a.startActivity(i);
            return;
        }

        String devPath = intent.getStringExtra("dev_import_path");
        if (devPath != null && !devPath.isEmpty()) {
            File f = new File(devPath);
            a.startImport(Uri.fromFile(f), f.getName());
            return;
        }

        // F18：对任意 APK 只跑兼容性探测（不导入、不启动）—— 给"按能力探测"留可复查的证据
        String compatPath = intent.getStringExtra("dev_compat");
        if (compatPath != null && !compatPath.isEmpty()) {
            devCompat(compatPath);
            return;
        }

        String msavPath = intent.getStringExtra("dev_msav_path");
        if (msavPath != null && !msavPath.isEmpty()) {
            String slot = intent.getStringExtra("dev_msav_slot");
            a.runMsavPipeline(new File(msavPath), (slot == null || slot.isEmpty())
                    ? Data.currentSlot(a) : slot);
            return;
        }

        if (intent.hasExtra("dev_saves")) {
            a.startActivity(new Intent(a, SlotsActivity.class));
            return;
        }

        // F2：槽分配的自动化回归口（SAF/弹窗无法自动点，只能靠 extra 驱动）
        String newSlot = intent.getStringExtra("dev_new_slot");
        if (newSlot != null && !newSlot.isEmpty()) {
            String err = Data.createSlot(a, newSlot);
            a.alert(err == null ? Trans.get(a, R.string.dev_new_slot_ok_fmt, newSlot)
                              : Trans.get(a, R.string.dev_new_slot_fail), err == null ? newSlot : err);
            a.rescan();
            return;
        }
        String asKey = intent.getStringExtra("dev_assign_key");
        if (asKey != null && !asKey.isEmpty()) {
            String s = intent.getStringExtra("dev_assign_slot");
            if (s == null) s = "";
            Config.get().setSlotOf(asKey, s);
            a.rescan();
            a.alert(Trans.get(a, R.string.dev_assign_title),
                    Trans.get(a, R.string.dev_assign_fmt, asKey, s.isEmpty() ? Data.SLOT_DEFAULT : s));
            return;
        }

        // 走**与点击列表完全相同的路径**（含 slotFor 的配置解析），
        // 用于验证「版本 → 槽」分配真的生效，而不是只验证 GameSlot 能跑。
        String launchKey = intent.getStringExtra("dev_launch_key");
        if (launchKey != null && !launchKey.isEmpty()) {
            a.rescan();
            Versions.Entry hit = null;
            if (a.mEntries != null) {
                for (Versions.Entry e : a.mEntries) {
                    if (launchKey.equals(e.key())) { hit = e; break; }
                }
            }
            if (hit == null) {
                a.alert(Trans.get(a, R.string.dev_launch_miss_title),
                        Trans.get(a, R.string.dev_launch_miss_fmt, launchKey, a.keysOf()));
                return;
            }
            MainActivity.startVersion(a, hit, a.mConflict.get(Versions.rowKey(hit)), null, null);
            return;
        }

        if (intent.hasExtra("dev_m3_selftest")) {
            runSelftest();
            return;
        }

        // ★ 第 305 轮：更新器的 HTTP 探针 —— 只回答"这台设备 + 这条网络栈能不能拉到这个 URL"。
        //   配合 PC 上的假 GitHub 服务 + `adb reverse tcp:8080 tcp:8080`：
        //     am start -n io.mdt.launcher/.MainActivity --es dev_update_fetch http://127.0.0.1:8080/...
        //   结果同时写 `hub/report-update.txt`（真机没界面也能取证）与弹出。
        String updateUrl = intent.getStringExtra("dev_update_fetch");
        if (updateUrl != null && !updateUrl.isEmpty()) {
            devUpdateFetch(updateUrl);
            return;
        }

        // ★ 第 307 轮：整条链路（不装包）—— 拉清单 → 判 URL → 下载 → sha256 → 证书。
        //   失败时顺带报"目录里还剩几个文件"，用来钉"半截包不许留下"。
        String updateRun = intent.getStringExtra("dev_update_run");
        if (updateRun != null && !updateRun.isEmpty()) {
            devUpdateRun(updateRun);
            return;
        }

        // ★ 第 308 轮：下载 + 两道校验之后**提交安装会话**（四道门不过就不提交）。
        String updateInstall = intent.getStringExtra("dev_update_install");
        if (updateInstall != null && !updateInstall.isEmpty()) {
            devUpdateInstall(updateInstall);
            return;
        }

        // ★ 第 309 轮：**界面那条路**（设置页「检查更新」走的就是它，只是清单地址换成夹具）。
        //   与 `dev_update_run` 的区别：那个只写报告，这个真的弹卡片。
        String updateUi = intent.getStringExtra("dev_update_ui");
        if (updateUi != null && !updateUi.isEmpty()) {
            UpdateUi.setReleasesUrlForDev(updateUi);
            UpdateUi.checkManual(a);
            return;
        }

        if (intent.hasExtra("dev_health")) {
            boolean clean = "1".equals(intent.getStringExtra("dev_health"));
            a.runHealth(clean);
            return;
        }

        // 第 222 轮：探针隔离进程的可读性验证（`:probe` 读 `:game` 的 /proc）
        if (intent.hasExtra("dev_probetest")) {
            a.startService(new Intent(a, ProbeService.class));
            return;
        }

        // ── F3：设置页 / 设置项 ────────────────────────────────────────────
        if (intent.hasExtra("dev_settings")) {
            a.startActivity(new Intent(a, SettingsActivity.class));
            return;
        }
        String dumpTag = intent.getStringExtra("dev_setting_dump");
        if (dumpTag != null && !dumpTag.isEmpty()) {
            devDumpSettings(dumpTag);
            return;
        }
        String defSlot = intent.getStringExtra("dev_default_slot");
        if (defSlot != null) {
            Config.get().setDefaultSlot(defSlot);
            String back = Config.get().defaultSlot();
            a.rescan();
            a.alert("dev_default_slot",
                    "写入 \"" + defSlot + "\" → 读回 \"" + back + "\""
                    + "\n（空串 = 回落内置 default）");
            return;
        }
        String logsN = intent.getStringExtra("dev_max_logs");
        if (logsN != null && !logsN.isEmpty()) {
            Config.get().setMaxLogFiles(a.intExtra(intent, "dev_max_logs", Config.DEF_LOG_FILES));
            a.alert("dev_max_logs",
                    "写入 " + logsN + " → 读回 " + Config.get().maxLogFiles()
                    + "\n（非数字 / 越界会被 Config.intOf 退回默认并打 WARNING 点名键名）");
            return;
        }

        // ── F15：深浅色 ─────────────────────────────────────────────────────
        String themeArg = intent.getStringExtra("dev_theme");
        if (themeArg != null && !themeArg.isEmpty()) {
            Config.get().setThemeMode(a.themeFromArg(themeArg));
            int night = a.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            writeDevReport("dev_theme 写入 \"" + themeArg + "\" → 读回 mode="
                    + Config.get().themeMode() + "（0=跟随系统 1=浅色 2=深色）\n"
                    + "重建前 uiMode night = "
                    + (night == android.content.res.Configuration.UI_MODE_NIGHT_YES ? "YES" : "NO")
                    + "\n（本页随即 recreate()；重建后应换成对应配色 —— 判据取背景像素）");
            // ★★ 必须先把 extra 摘掉再 recreate —— `recreate()` 会**重放原来的 intent**，
            //    而 onCreate 里就会跑 checkDevIntent(a.getIntent()) ⇒ 不清的话重建后又读到
            //    dev_theme、又重建…**无限重建**（屏幕一直黑、uiautomator 报
            //    "could not get idle state"，看着像"主题把界面搞崩了"）。
            //    这是"用 dev 口驱动重建"的通病，以后任何 dev 口要 recreate 都得照做。
            //    （onNewIntent 那条路里 setIntent 存的就是同一个对象，所以清一次就够。）
            intent.removeExtra("dev_theme");
            a.recreate();
            return;
        }

        // ── F5：自动备份 ───────────────────────────────────────────────────
        String polSlot = intent.getStringExtra("dev_policy_set");
        if (polSlot != null && !polSlot.isEmpty()) {
            boolean en = !"0".equals(intent.getStringExtra("dev_policy_enabled"));
            Config.get().setBackupPolicy(polSlot, en,
                    a.intExtra(intent, "dev_policy_min", Config.DEF_BACKUP_MIN_MINUTES),
                    a.intExtra(intent, "dev_policy_max", Config.DEF_BACKUP_MAX));
            Config.BackupPolicy p = Config.get().backupPolicy(polSlot);
            a.alert("dev_policy_set", polSlot + "\nenabled=" + p.enabled
                    + " min=" + p.minMinutes + " max=" + p.maxBackups);
            return;
        }
        String abSlot = intent.getStringExtra("dev_autobackup_test");
        if (abSlot != null && !abSlot.isEmpty()) {
            devAutoBackupTest(abSlot);
            return;
        }

        // ── F6c：整槽 zip 导入（SAF 选择器无法自动点，只能靠 extra 驱动） ──
        String zipList = intent.getStringExtra("dev_zip_list");
        if (zipList != null && !zipList.isEmpty()) {
            devZipList(new File(zipList));
            return;
        }
        String zipImp = intent.getStringExtra("dev_zip_import");
        if (zipImp != null && !zipImp.isEmpty()) {
            // 模式：`dev_zip_mode` 优先；老的 `dev_zip_wipe 1` 等价于"覆盖"（见 devZipImport 注释）
            String modeStr = intent.getStringExtra("dev_zip_mode");
            int mode = SlotWrite.UPDATE;
            if (modeStr != null && !modeStr.trim().isEmpty()) {
                try {
                    mode = Integer.parseInt(modeStr.trim());
                } catch (NumberFormatException ignored) {
                    mode = SlotWrite.UPDATE;
                }
            } else if ("1".equals(intent.getStringExtra("dev_zip_wipe"))) {
                mode = SlotWrite.REPLACE;
            }
            devZipImport(new File(zipImp), intent.getStringExtra("dev_zip_slot"), mode);
            return;
        }
        String zipConfirm = intent.getStringExtra("dev_zip_confirm");
        if (zipConfirm != null && !zipConfirm.isEmpty()) {
            // 整槽导入的**确认框**（带三个模式选择器）——SAF 选包那一步换成路径，其余与界面同路。
            SlotIo.devReadZip(a, new File(zipConfirm), intent.getStringExtra("dev_zip_slot"),
                    new SlotOps.Host() {
                        @Override public void onSlotChanged() { a.rescan(); }
                    });
            return;
        }
        String zipExp = intent.getStringExtra("dev_zip_export");
        if (zipExp != null && !zipExp.isEmpty()) {
            devZipExport(intent.getStringExtra("dev_zip_slot"), new File(zipExp));
            return;
        }
        // ★ 第 141 轮：分享用整槽包（脱敏导出）—— 与上面那条**并排**，
        //   走的也是界面那条路（Data.contentRoots + Exporter.zipTo + SlotIo.shareXform）
        String shareExp = intent.getStringExtra("dev_share_export");
        if (shareExp != null && !shareExp.isEmpty()) {
            devShareExport(intent.getStringExtra("dev_share_slot"), new File(shareExp));
            return;
        }

        // ── F16：CAS 对象池 ────────────────────────────────────────────────
        String restSlot = intent.getStringExtra("dev_backup_restore");
        if (restSlot != null && !restSlot.isEmpty()) {
            devBackupRestore(restSlot);
            return;
        }
        if (intent.hasExtra("dev_cas_stats")) {
            devCasReport(false, false);
            return;
        }
        if (intent.hasExtra("dev_cas_gc")) {
            devCasReport(true, false);
            return;
        }
        if (intent.hasExtra("dev_cas_migrate")) {
            devCasReport(false, true);
            return;
        }
        if (intent.hasExtra("dev_casbench")) {
            devCasBench();
            return;
        }
        // 第 415 轮：按条目 CAS —— 逐条目 ingest / 物化 / ART 验收 / 7 包全量。
        // 用法：`--es dev_casentry 1`（保留池，便于外部 du 复核）
        //       `--es dev_casentry_clean 1`（只清掉上次留下的池）
        if (intent.hasExtra("dev_casentry_clean")) {
            devCasEntryClean();
            return;
        }
        if (intent.hasExtra("dev_casentry")) {
            devCasEntry(true);
            return;
        }
        // 目录 / symlink 能不能当资产源（旧计划 4.4b 一直挂着的两个探针）
        if (intent.hasExtra("dev_casentry_dir")) {
            devCasEntryDir();
            return;
        }
        // 同名 AndroidFi 替换 + 对象池：只用池造 classloader，APK 藏起来后真读资产。
        // 用法：`--es dev_poolspike 1`（需先把 override.dex 推到 app_hub/poolspike/）
        if (intent.hasExtra("dev_poolspike")) {
            devPoolSpike();
            return;
        }
        // 直接从 adb 起一个版本（GameSlot 不 exported，adb 点不进去）
        // 用法：`--es dev_start v1607.apk`（也接受 `import:v1607.apk` 全 key）
        if (intent.hasExtra("dev_start")) {
            devStart(intent.getStringExtra("dev_start"));
            return;
        }
        // 起已安装包（验证：池内容按同一 APK 构建时，走包名这条入口）。
        if (intent.hasExtra("dev_pkg")) {
            devStartPkg(intent.getStringExtra("dev_pkg"), intent.getStringExtra("dev_slot"));
            return;
        }
        // 按条目 CAS（P1）：把 import/ 下的包收进对象池并写清单。
        // 用法：`--es dev_cas_ingest 1`（全部）或 `--es dev_cas_ingest v1607.apk`（单个）；
        //       `--es dev_cas_ingest 1 --es cas_on 0` 只入库不开开关。
        if (intent.hasExtra("dev_cas_ingest")) {
            devCasIngest(intent.getStringExtra("dev_cas_ingest"), intent.getStringExtra("cas_on"));
            return;
        }
        if (intent.hasExtra("dev_cas_info")) {
            devCasInfo(intent.getBooleanExtra("cas_off", false));
            return;
        }
        if (intent.hasExtra("dev_pkggc")) {
            devPkgGc();
            return;
        }

        // ── F20：日志导出 ──────────────────────────────────────────────────
        String logsExp = intent.getStringExtra("dev_logs_export");
        if (logsExp != null && !logsExp.isEmpty()) {
            // ★ 第 142 轮：同一个口跑**脱敏那一档**（`--es dev_logs_scrub 1`）。
            //   走的是界面那条路（同一个 LogActivity.build + 同一个 CrashScrub），
            //   因为 SAF 没法自动化 —— 而"脱敏到底剥掉了什么"只能靠取回产物看。
            devLogsExport(new File(logsExp), intent.hasExtra("dev_logs_scrub"));
            return;
        }

        // ── F13：模组只读扫描 ──────────────────────────────────────────────
        // 用法：`--ez dev_mods_scan true`（当前槽）或 `--es dev_mods_scan <槽名>`（指定槽）。
        // ★ 两个形态共用这一个口：`--ez` 传的是 boolean，getStringExtra 拿到 null ⇒ 回落当前槽。
        // ★ 结果只落盘（`hub/report-devtool.txt`）—— 报告可能几百行，弹窗看不全。
        if (intent.hasExtra("dev_mods_scan")) {
            String raw = intent.getStringExtra("dev_mods_scan");
            final String use = (raw == null || raw.trim().isEmpty() || "true".equals(raw.trim()))
                    ? Data.currentSlot(a) : raw.trim();
            new Thread(new Runnable() {
                @Override public void run() {
                    String rep;
                    try {
                        rep = ModsActivity.report(a, use);
                    } catch (Throwable t) {
                        rep = "dev_mods_scan 失败：" + t;
                    }
                    reportDev(rep, "dev_mods_scan · 槽 " + use);
                }
            }, "dev-mods-scan").start();
            return;
        }

        // ── F13 第二阶段：启停（写 settings.bin）────────────────────────────
        // 用法：`--es dev_mods_toggle <槽名> --es dev_mods_name <内部名> [--ez dev_mods_on true|false]`
        // 不带 dev_mods_on ⇒ 取反当前值。结果写 `hub/report-devtool.txt`（含备份路径与自检结论）。
        String tgSlot = intent.getStringExtra("dev_mods_toggle");
        String tgName = intent.getStringExtra("dev_mods_name");
        if (tgSlot != null && !tgSlot.isEmpty() && tgName != null && !tgName.isEmpty()) {
            final String useSlot = "true".equals(tgSlot) ? Data.currentSlot(a) : tgSlot;
            final String useName = tgName;
            final Boolean want = intent.hasExtra("dev_mods_on")
                    ? Boolean.valueOf("true".equals(intent.getStringExtra("dev_mods_on"))
                            || intent.getBooleanExtra("dev_mods_on", false))
                    : null;
            new Thread(new Runnable() {
                @Override public void run() {
                    String rep;
                    try {
                        Mods.Scan s = Mods.scan(a, useSlot);
                        boolean on = want != null ? want.booleanValue() : !a.currentEnabled(s, useName);
                        SettingsBin.Result r = Mods.setEnabled(a, useSlot, useName, on);
                        rep = "槽 = " + useSlot + "  内部名 = " + useName
                                + "  目标 = " + (on ? "启用" : "关闭") + "\n\n" + r.report();
                    } catch (Throwable t) {
                        rep = "dev_mods_toggle 失败：" + t;
                    }
                    reportDev(rep, "dev_mods_toggle");
                }
            }, "dev-mods-toggle").start();
            return;
        }

        // ── F13 第三阶段：模组包导入 / 跨槽复制 ─────────────────────────────
        // 导入：`--es dev_mods_import <源zip绝对路径> [--es dev_mods_slot <槽>] [--ez dev_mods_overwrite true]`
        // 复制：`--es dev_mods_copy <源槽> --es dev_mods_copy_to <目标槽> [--ez dev_mods_overwrite true]`
        String imp = intent.getStringExtra("dev_mods_import");
        if (imp != null && !imp.isEmpty()) {
            final File src = new File(imp);
            String s0 = intent.getStringExtra("dev_mods_slot");
            final String useSlot = (s0 == null || s0.trim().isEmpty()
                    || "true".equals(s0.trim())) ? Data.currentSlot(a) : s0.trim();
            final boolean ow = intent.getBooleanExtra("dev_mods_overwrite", false)
                    || "true".equals(intent.getStringExtra("dev_mods_overwrite"));
            new Thread(new Runnable() {
                @Override public void run() {
                    String rep;
                    try {
                        File dir = new File(Data.dirOf(a, useSlot), "mods");
                        Mods.PackResult r = Mods.importPackage(a, dir, src, ow,
                                Mods.trashDirOf(a));
                        rep = "槽 = " + useSlot + "  源 = " + src.getAbsolutePath()
                                + "  覆盖 = " + ow + "\n\n" + r.report(a);
                        if (r.ok && r.meta != null) {
                            Mods.Target t = Mods.targetsFor(a, useSlot);
                            rep += "指向本槽的版本 = " + (t.any() ? t.label : "（无）")
                                    + "；模组要求 " + r.meta.minGameVersion + " ⇒ "
                                    // ⚠️ 没有版本指向本槽时**不能**说"可加载" ——
                                    // `isAtLeast(0,0,…)` 按游戏的边界恒为 true，
                                    // 但那种情况下游戏根本不会去加载它（界面上也是这么说的）。
                                    + (!t.any() ? "没有版本指向这个槽，装进去也不会被加载"
                                            : (Mods.isAtLeast(t.build, t.revision, r.meta.minGameVersion)
                                                    ? "可加载" : "不会加载")) + "\n";
                        }
                    } catch (Throwable t) {
                        rep = "dev_mods_import 失败：" + t;
                    }
                    reportDev(rep, "dev_mods_import");
                }
            }, "dev-mods-import").start();
            return;
        }
        String cp = intent.getStringExtra("dev_mods_copy");
        String cpTo = intent.getStringExtra("dev_mods_copy_to");
        if (cp != null && !cp.isEmpty() && cpTo != null && !cpTo.isEmpty()) {
            final String fromSlot = cp.trim();
            final String toSlot = cpTo.trim();
            final boolean ow2 = intent.getBooleanExtra("dev_mods_overwrite", false)
                    || "true".equals(intent.getStringExtra("dev_mods_overwrite"));
            new Thread(new Runnable() {
                @Override public void run() {
                    String rep;
                    try {
                        File from = new File(Data.dirOf(a, fromSlot), "mods");
                        File to = new File(Data.dirOf(a, toSlot), "mods");
                        Mods.PackResult r = SlotCopy.copyFiles(a,
                                SlotCopy.listKind(from, SlotCopy.MODS), to, ow2,
                                Mods.trashDirOf(a));
                        rep = "从 " + fromSlot + " 复制到 " + toSlot + "（覆盖 = " + ow2 + "）\n"
                                + from.getAbsolutePath() + "\n" + to.getAbsolutePath() + "\n\n"
                                + r.report(a);
                    } catch (Throwable t) {
                        rep = "dev_mods_copy 失败：" + t;
                    }
                    reportDev(rep, "dev_mods_copy");
                }
            }, "dev-mods-copy").start();
            return;
        }

        // ── 「存档视为地图」：直接打开某个槽的地图页 ──────────────────────────
        // ── 第 296 轮：直接打开「关于」页 ──────────────────────────────────────
        // 用法：`--es dev_about 1`
        // ★ 理由与 dev_maps_page 同一族：About 是设置页的子页面（且 exported=false），
        //   自动化点进去要穿"主界面 → 溢出菜单 → 设置 → 关于"三层；而这一页现在挂着
        //   开发者模式的彩蛋（连点版本摘要 7 次），验收必须**真点那一下**。
        if (intent.hasExtra("dev_about")) {
            a.startActivity(new Intent(a, AboutActivity.class));
            a.finish();
            return;
        }

        // 用法：`--es dev_maps_page <槽>`
        // ★ 为什么要它：地图页是槽页的子页面（点槽 → 地图），自动化点进去要穿两三层；
        //   而"本槽存档 → 地图"这条路的验收全靠那一页上的行（SAF 那条另有 dev_map_import）。
        String dmp = intent.getStringExtra("dev_maps_page");
        if (dmp != null && !dmp.trim().isEmpty()) {
            Intent mi = new Intent(a, MapsActivity.class);
            mi.putExtra(MapsActivity.EXTRA_SLOT, dmp.trim());
            a.startActivity(mi);
            a.finish();
            return;
        }

        // ── F13/F23：直接打开某个槽的模组页 ────────────────────────────────────
        // 用法：`--es dev_mods_page <槽>`（空 = 当前槽）
        // ★ 为什么要它：模组页那张摘要卡上有 F23 的「上次崩溃：……」一行，而"进这个槽的模组页"
        //   在界面上要三步导航（主界面 → 槽 → 模组）；自动化验收需要一条直路
        //   （与 dev_maps_page / dev_bp_page / dev_saves_page 同一族）。
        String dmpg = intent.getStringExtra("dev_mods_page");
        if (dmpg != null && !dmpg.trim().isEmpty()) {
            Intent mmi = new Intent(a, ModsActivity.class);
            mmi.putExtra(ModsActivity.EXTRA_SLOT, dmpg.trim());
            a.startActivity(mmi);
            a.finish();
            return;
        }

        // ── 蓝图（F22）：直接打开某个槽的蓝图页 ──────────────────────────────
        // 用法：`--es dev_bp_page <槽>`
        // ★ 理由与 dev_maps_page 一样：蓝图页是槽页的子页面（点槽 → 蓝图），
        //   自动化点进去要穿两层；而真机验收（列表 / 缺件段 / 技术细节）都发生在那两页上。
        String dbp = intent.getStringExtra("dev_bp_page");
        if (dbp != null && !dbp.trim().isEmpty()) {
            Intent bi = new Intent(a, BlueprintsActivity.class);
            bi.putExtra(BlueprintsActivity.EXTRA_SLOT, dbp.trim());
            // ★ 顺带把"选文件换成路径"那条也转过去（与 dev_map_import 同一个用法）：
            //   SAF 选择器自动化不了，而"选到一份 .msch 之后"的路（验 → 同名先问 → 落位 → 刷新）
            //   必须能真机验。⇒ 后面的路与界面**逐字相同**，只是把"选文件"换成了路径。
            String bpImp = intent.getStringExtra(BlueprintsActivity.EXTRA_DEV_IMPORT);
            if (bpImp != null && !bpImp.trim().isEmpty()) {
                bi.putExtra(BlueprintsActivity.EXTRA_DEV_IMPORT, bpImp.trim());
            }
            a.startActivity(bi);
            a.finish();
            return;
        }

        // ── 存档列表页（第 116 轮加）：直接打开某个槽的存档页 ────────────────────
        // 用法：`--es dev_saves_page <槽>`
        // ★ 理由与 dev_maps_page / dev_bp_page 一样：存档页也是槽页的子页面，
        //   而"缩略图有没有出来 / 点一行的大图对不对"只能在这一页上验收。
        String dsp = intent.getStringExtra("dev_saves_page");
        if (dsp != null && !dsp.trim().isEmpty()) {
            Intent si = new Intent(a, SavesActivity.class);
            si.putExtra(SavesActivity.EXTRA_SLOT, dsp.trim());
            a.startActivity(si);
            a.finish();
            return;
        }

        // ── 第 127 轮：批量导入 / 导出的 dev 口（SAF 选择器自动化不了）───────────────
        // 用法：`--es dev_batch_export <槽> --es dev_batch_kind <maps|saves|blueprints|mods>
        //        --es dev_batch_path <目标 zip 的绝对路径>`
        //       `--es dev_batch_import <槽> --es dev_batch_kind <...>
        //        --es dev_batch_path <一个文件 或 一个目录 的绝对路径>`
        // ★ 走的是与界面**同一份**实现：导出 = Exporter.zipSources、导入 = BatchIo.importSync
        //   （它与界面那条 runImport 共用 plan + applyAll），只是把"用 SAF 选文件"换成路径。
        // ⚠️ 路径必须落在应用够得着的地方（`Android/data/io.mdt.launcher/…`）——
        //   targetSdk 36 下直接读 `/sdcard/Download` 会 EACCES（REF §85.12）。
        String bExp = intent.getStringExtra("dev_batch_export");
        String bImp = intent.getStringExtra("dev_batch_import");
        boolean isExp = bExp != null && !bExp.trim().isEmpty();
        boolean isImp = bImp != null && !bImp.trim().isEmpty();
        if (isExp || isImp) {
            String path = intent.getStringExtra("dev_batch_path");
            String slot = isImp ? bImp.trim() : bExp.trim();
            if ("true".equals(slot)) slot = Data.currentSlot(a);
            if (path == null || path.trim().isEmpty()) {
                reportDev("dev_batch: 缺少 dev_batch_path\n", "dev_batch");
                return;
            }
            devBatch(slot, BatchIo.kindOfKey(intent.getStringExtra("dev_batch_kind")),
                    new File(path.trim()), isExp);
            return;
        }

        // ── 「存档视为地图」：把"选文件"换成路径，直接进地图页那条导入路 ────────────        // 用法：`--es dev_map_import /sdcard/xxx.msav [--es dev_map_slot <槽>]`
        // ★ 为什么要它：SAF 选择器**自动化不了**（第 104 轮 dev_zip_confirm 同一条理由），
        //   而"选到一份存档之后"的那条路（命名框 → 改写 → 落位 → 结果框）必须能真机验。
        //   ⇒ 后面的路与界面**逐字相同**，只是把"选包"换成了路径。
        String dmImp = intent.getStringExtra("dev_map_import");
        if (dmImp != null && !dmImp.isEmpty()) {
            String useSlot = intent.getStringExtra("dev_map_slot");
            if (useSlot == null || useSlot.trim().isEmpty()) useSlot = Data.currentSlot(a);
            Intent mi = new Intent(a, MapsActivity.class);
            mi.putExtra(MapsActivity.EXTRA_SLOT, useSlot.trim());
            mi.putExtra(MapsActivity.EXTRA_DEV_IMPORT, dmImp.trim());
            a.startActivity(mi);
            a.finish();
            return;
        }

        // ── F10：地图清点（本槽 / 游戏自带 / 模组自带）─────────────────────────
        // 用法：`--es dev_maps_slot <槽名>`（空/true = 当前槽）→ `hub/report-devtool.txt`
        // ★ 为什么要这个口：界面入口在"槽操作菜单"里，自动化点开菜单很脆
        //   （2026-10-03 就卡在这一步）⇒ 数据这条链用 dev 口验，界面另验。
        String dms = intent.getStringExtra("dev_maps_slot");
        if (dms != null && !dms.isEmpty()) {
            final String useSlot = ("true".equals(dms.trim()) || dms.trim().isEmpty())
                    ? Data.currentSlot(a) : dms.trim();
            new Thread(new Runnable() {
                @Override public void run() {
                    String rep;
                    try {
                        Mods.Target t = Mods.targetsFor(a, useSlot);
                        java.util.List<Maps.Item> items = Maps.scan(a, useSlot, t.apkPath);
                        StringBuilder sb = new StringBuilder();
                        sb.append("槽 = ").append(useSlot).append('\n');
                        sb.append("目标游戏 = ").append(t.label.isEmpty() ? "（没指到版本）" : t.label).append('\n');
                        sb.append("游戏 APK = ")
                          .append(t.apkPath == null || t.apkPath.isEmpty() ? "（没有）" : t.apkPath).append('\n');
                        sb.append("本槽 ").append(Maps.count(items, Maps.FROM_SLOT))
                          .append(" · 游戏自带 ").append(Maps.count(items, Maps.FROM_GAME))
                          .append(" · 模组自带 ").append(Maps.count(items, Maps.FROM_MOD))
                          .append("（共 ").append(items.size()).append("）\n\n");
                        for (Maps.Item it : items) {
                            sb.append("· [").append(it.sourceLabel(a)).append("] ")
                              .append(it.name())
                              .append("  |  ").append(it.line(a))
                              .append("  |  ").append(it.where).append('\n');
                        }
                        rep = sb.toString();
                    } catch (Throwable t2) {
                        rep = "dev_maps_slot 失败：" + t2;
                    }
                    reportDev(rep, "dev_maps_slot · 槽 " + useSlot);
                }
            }, "dev-maps").start();
            return;
        }

        // ── F23：崩溃分析（把当前槽每一份崩溃报告的结论 + 证据 + 耗时落到报告）──────
        // 用法：`--es dev_crash_analyze 1`（或槽名）→ `hub/report-devtool.txt`
        // ★ 为什么要这个口：归因的判据要在**真机上的真报告**上过一遍（ART 的异常措辞
        //   与桌面 HotSpot 未必同款），而结论文案的排版与 dex 扫描的耗时也只有真机量得准。
        String can = intent.getStringExtra("dev_crash_analyze");
        if (can != null && !can.isEmpty()) {
            final String useSlot = ("true".equals(can.trim()) || can.trim().isEmpty())
                    ? Data.currentSlot(a) : can.trim();
            new Thread(new Runnable() {
                @Override public void run() {
                    String rep;
                    try {
                        rep = CrashAnalysis.devReport(a, useSlot);
                    } catch (Throwable t) {
                        rep = "dev_crash_analyze 失败：" + t;
                    }
                    reportDev(rep, "dev_crash_analyze · 槽 " + useSlot);
                }
            }, "dev-crash-analyze").start();
            return;
        }
        // ── F23：崩溃分析 · 全量语料回归（把一整个目录的语料逐份跑一遍）───────────────
        // 用法：`--es dev_crash_corpus /sdcard/mdt-corpus [--es dev_crash_corpus_slot <槽>]`
        // ★ 为什么要这个口：语料库会长（40 条签名 + 六十多份报告），只靠自检里那几份夹具
        //   覆盖不到全量；这一遍专门看"解析不抛 / 该点名的不许认不出 / 不该点名的不许点名"。
        String corpus = intent.getStringExtra("dev_crash_corpus");
        if (corpus != null && !corpus.isEmpty()) {
            final String dir = corpus.trim();
            String s0 = intent.getStringExtra("dev_crash_corpus_slot");
            final String useSlot = (s0 == null || s0.trim().isEmpty()) ? Data.currentSlot(a) : s0.trim();
            new Thread(new Runnable() {
                @Override public void run() {
                    String rep;
                    try {
                        rep = CrashAnalysis.corpusReport(a, dir, useSlot);
                    } catch (Throwable t) {
                        rep = "dev_crash_corpus 失败：" + t;
                    }
                    reportDev(rep, "dev_crash_corpus · " + dir + " · 槽 " + useSlot);
                }
            }, "dev-crash-corpus").start();
            return;
        }
        // ── 蓝图（.msch）解析：拿真文件跑一遍，把**逐格配置 + 缺哪些方块**落到报告 ────
        // ── S0 插件化（**dev 侧实验**；产品版整块不带 —— 与 SelfTest 同一条裁剪规矩）──────────
        // 用法：`--es dev_pluginprobe <目录>` ⇒ 跑 S0 实验，报告写 `hub/report-plugin.txt`
        // ★ 插件**页**已搬回产品侧（`PluginsActivity`，第 132 轮）⇒ 这里不再有 `dev_plugins`
        //   （那个口当年只是"用插件渲染一页"的演示；现在顶栏那个入口才是正文）。
        String plugProbe = intent.getStringExtra("dev_pluginprobe");
        if (plugProbe != null && !plugProbe.isEmpty()) {
            PluginProbeDev.runExperimentAsync(a, new File(plugProbe));
        }

        // ── S0.5 插件「退出重开生效」那套机制（登记 + 早注入 + 安全阀 + 重开）──────────────
        // 用法：`--es dev_plugininstall <hub 里的 apk> [--es dev_pluginid <id>] [--es dev_pluginver <ver>]
        //         [--es dev_pluginnow true]`
        //       `--es dev_pluginstatus 1` ⇒ 现在到底谁在生效（宿主 CL 里那两个同名类的 tag）
        //       `--es dev_pluginrestart 1` ⇒ 挂闹钟 + 自杀（验"自动拉回"）
        //       `--es dev_pluginguard 1` ⇒ 伪造"上次没走完" ⇒ 下次启动必须不注入 + 自动停用
        //       `--es dev_pluginclear 1` ⇒ 清登记与报告（不动已装的 APK）
        // ★ 为什么这些口必须存在：判据全在**开机的头几百毫秒**里（注入发生在
        //   `LauncherApp.attachBaseContext`），界面还来不及画 ⇒ 只能靠"重开之后自己上报"。
        String pInstall = intent.getStringExtra("dev_plugininstall");
        if (pInstall != null && !pInstall.isEmpty()) {
            String rep = PluginProbeDev.install(a, pInstall, intent.getStringExtra("dev_pluginid"),
                    intent.getStringExtra("dev_pluginver"),
                    "true".equals(String.valueOf(intent.getStringExtra("dev_pluginnow"))));
            reportDev(rep, "dev_plugininstall");
            return;
        }
        String pStatus = intent.getStringExtra("dev_pluginstatus");
        if (pStatus != null && !pStatus.isEmpty()) {
            reportDev(PluginProbeDev.status(a), "dev_pluginstatus");
            return;
        }
        String pRestart = intent.getStringExtra("dev_pluginrestart");
        if (pRestart != null && !pRestart.isEmpty()) {
            int r = PluginProbeDev.restartNow(a);
            // 挂不上就**如实说**（不许静默：用户会以为已经重启了）；
            // 而"刚重开过"（恢复重放）要**静默** —— 那是系统把我们自己的 Intent 又送了一遍
            if (r == Restart.FAILED) {
                reportDev("restart alarm could not be scheduled - exit and reopen by hand\n",
                        "dev_pluginrestart failed");
            }
            return;
        }
        String pClear = intent.getStringExtra("dev_pluginclear");
        if (pClear != null && !pClear.isEmpty()) {
            reportDev(PluginProbeDev.clear(a), "dev_pluginclear");
            return;
        }
        // ── 第 133 轮：信任模型（官方 / 第三方）──────────────────────────────────
        // 用法：`--es dev_plugintrust <目录>` ⇒ 逐个 APK 打签名指纹 + 判定，报告写
        //       `hub/report-plugin-trust.txt`（目录里要**两侧样本都有**，否则看不出判据有没有分辨力）
        String pTrust = intent.getStringExtra("dev_plugintrust");
        if (pTrust != null && !pTrust.isEmpty()) {
            reportDev(PluginProbeDev.trustReport(a, new File(pTrust)), "dev_plugintrust");
            return;
        }

        // ── 第 338 轮：插件自动更新 ───────────────────────────────────────────
        // 用法：`--es dev_plugupdate 1` ⇒ 立刻跑一遍（不看 24 h 去重，也不看"自动"开关的
        //       "要不要跑"——它模拟的是"检查"，装不装仍按 autoOn 判）。
        // 报告：`hub/report-devtool.txt`（每行一个插件的结论 + summary 那行）。
        String pUpdate = intent.getStringExtra("dev_plugupdate");
        if (pUpdate != null && !pUpdate.isEmpty()) {
            final String upId = intent.getStringExtra("dev_plugupdate_id");
            final String upUrl = intent.getStringExtra("dev_plugupdate_url");
            new Thread(new Runnable() {
                @Override public void run() {
                    final PluginUpdates.Summary sum = PluginUpdates.checkAll(a, upId, upUrl);
                    a.runOnUiThread(new Runnable() {
                        @Override public void run() { reportDev(sum.report, "dev_plugupdate"); }
                    });
                }
            }, "dev-plugupdate").start();
            return;
        }

        // ── 第 345 轮：补丁机制 v1 ────────────────────────────────────────────
        // 用法：
        //   --es dev_patch_import /sdcard/.../x.mdp          导入一个补丁包（与界面同一个 importPackage）
        //   --es dev_patch_enable  "vkey|slot|id@version"    启用（与界面同一个 enable）；
        //     也可 "--es dev_patch_enable "vkey|id@version" --es dev_patch_slot <槽>"
        //     （设备 shell 会把 `|` 当管道，中文槽名在命令行里容易被拆坏）
        //   --es dev_patch_disable "vkey|slot|id@version"    停用
        //     ★ 第 353 轮：启用状态按**启动项（实例）**存 ⇒ 要带槽；
        //       只写两段 "vkey|id@version" 时自动落到这个版本的**主行**（向后兼容 dev 用法）。
        //   --es dev_patch_status 1                          打印补丁库 / 启用表 / 启动报告
        // 报告：hub/report-devtool.txt
        // ★ 这三个口**不另写一套**：判据全在 Patches —— 界面与 dev 口走同一条实现（"同一件事两条路"纪律）。
        final String pImp = intent.getStringExtra("dev_patch_import");
        if (pImp != null && !pImp.isEmpty()) {
            final File f = new File(pImp);
            new Thread(new Runnable() {
                @Override public void run() {
                    StringBuilder sb = new StringBuilder();
                    sb.append("file  = ").append(f.getAbsolutePath()).append('\n');
                    sb.append("exists= ").append(f.isFile()).append('\n');
                    sb.append("bytes = ").append(f.length()).append('\n');
                    try {
                        Patches.Record r = Patches.importPackage(a, f);
                        sb.append("result= ok\n");
                        sb.append("ref   = ").append(r.ref()).append('\n');
                        sb.append("targets = ").append(r.targets.size()).append('\n');
                        for (Patches.TargetFile t : r.targets) {
                            sb.append("  target ").append(t.spec.apkSha256)
                              .append(" carrier=").append(t.apkFile() == null ? "MISSING"
                                      : (t.apkFile().length() + " B"))
                              .append(" assets=in-apk").append('\n');
                        }
                    } catch (PatchException e) {
                        sb.append("result= fail\n");
                        sb.append("code  = ").append(e.code).append('\n');
                        sb.append("detail= ").append(e.detail).append('\n');
                        sb.append("reason= ").append(PatchText.reason(a, e)).append('\n');
                    } catch (Throwable t) {
                        sb.append("result= crash ").append(t).append('\n');
                    }
                    reportDev(sb.toString(), "dev_patch_import");
                }
            }, "dev-patch-import").start();
            return;
        }

        final String pEnable = intent.getStringExtra("dev_patch_enable");
        final String pDisable = intent.getStringExtra("dev_patch_disable");
        if ((pEnable != null && !pEnable.isEmpty()) || (pDisable != null && !pDisable.isEmpty())) {
            final boolean enable = pEnable != null && !pEnable.isEmpty();
            final String arg = enable ? pEnable : pDisable;
            new Thread(new Runnable() {
                @Override public void run() {
                    StringBuilder sb = new StringBuilder();
                    sb.append("action= ").append(enable ? "enable" : "disable").append('\n');
                    sb.append("arg   = ").append(arg).append('\n');
                    // ★ 槽也可以单独用 --es dev_patch_slot 给（设备 shell 里 `|` 会被当成管道，
                    //   而槽名可能是中文 ⇒ 三段式参数在 adb 命令行上很容易被拆坏）。
                    final String slotExtra = intent.getStringExtra("dev_patch_slot");
                    final String keyExtra = intent.getStringExtra("dev_patch_key");
                    final String refExtra = intent.getStringExtra("dev_patch_ref");
                    String vkey, ref;
                    String slot = (slotExtra == null || slotExtra.isEmpty()) ? null : slotExtra;
                    if (keyExtra != null && !keyExtra.isEmpty()
                            && refExtra != null && !refExtra.isEmpty()) {
                        // ★ 完全避开 `|`：设备 shell 会把管道符当命令分隔，中文/带空格的槽名极容易被拆坏
                        vkey = keyExtra;
                        ref = refExtra;
                    } else {
                        String[] parts = arg.split("\\|", 3);
                        if (parts.length == 3) {
                            vkey = parts[0];
                            if (slot == null) slot = parts[1];
                            ref = parts[2];
                        } else if (parts.length == 2) {
                            vkey = parts[0]; ref = parts[1];
                        } else {
                            sb.append("result= fail (want vkey|slot|id@version)\n");
                            reportDev(sb.toString(), "dev_patch_toggle");
                            return;
                        }
                    }
                    if (vkey.isEmpty() || ref.isEmpty()) {
                        sb.append("result= fail (empty vkey / ref)\n");
                        reportDev(sb.toString(), "dev_patch_toggle");
                        return;
                    }
                    // 没给槽 ⇒ 落到这个版本的**主行**（老用法）；找不到就用槽分配链
                    if (slot == null || slot.isEmpty()) {
                        String main = null;
                        for (Versions.Entry e : Versions.scanAll(a)) {
                            if (e != null && e.key().equals(vkey) && e.boundSlot == null) {
                                main = Versions.slotFor(e); break;
                            }
                        }
                        if (main == null) {
                            main = Config.get().slotOf(vkey);
                            if (main.isEmpty()) main = Config.get().defaultSlot();
                            if (main.isEmpty()) main = Data.SLOT_DEFAULT;
                        }
                        slot = main;
                    }
                    final String ikey = Versions.instanceKey(vkey, slot);
                    sb.append("ikey  = ").append(ikey.replace('\u0000', '@')).append('\n');
                    Patches.Record r = Patches.findByRef(a, ref);
                    sb.append("record= ").append(r == null ? "(missing)" : r.ref()).append('\n');
                    if (r == null) {
                        sb.append("result= fail ").append(PatchException.C_RECORD_GONE).append('\n');
                        reportDev(sb.toString(), "dev_patch_toggle");
                        return;
                    }
                    try {
                        if (enable) {
                            String sha = "";
                            Versions.Entry entry = null;
                            for (Versions.Entry e : Versions.scanAll(a)) {
                                if (e.key().equals(vkey) && Versions.slotFor(e).equals(slot)) { entry = e; break; }
                            }
                            sb.append("entry = ").append(entry == null ? "(missing)" : entry.apkPath).append('\n');
                            if (entry != null && entry.apkPath != null) {
                                sha = Patches.sha256Of(new File(entry.apkPath));
                            }
                            sb.append("apkSha= ").append(sha).append('\n');
                            sb.append("match = ").append(r.applicable(sha)).append('\n');
                            Patches.enable(a, ikey, r, sha);
                        } else {
                            Patches.disable(a, ikey, r);
                        }
                        sb.append("result= ok\n");
                    } catch (PatchException e) {
                        sb.append("result= fail\n");
                        sb.append("code  = ").append(e.code).append('\n');
                        sb.append("detail= ").append(e.detail).append('\n');
                        sb.append("reason= ").append(PatchText.reason(a, e)).append('\n');
                    } catch (Throwable t) {
                        sb.append("result= crash ").append(t).append('\n');
                    }
                    reportDev(sb.toString(), "dev_patch_toggle");
                }
            }, "dev-patch-toggle").start();
            return;
        }

        if (intent.hasExtra("dev_patch_status")) {
            new Thread(new Runnable() {
                @Override public void run() {
                    StringBuilder sb = new StringBuilder();
                    sb.append("store = ").append(Patches.storeDir(a).getAbsolutePath()).append('\n');
                    List<Patches.Record> recs = Patches.scan(a);
                    sb.append("records = ").append(recs.size()).append('\n');
                    for (Patches.Record r : recs) {
                        sb.append("  ").append(r.ref())
                          .append(" name=").append(r.label())
                          .append(" filesOk=").append(r.filesOk)
                          .append(" targets=").append(r.targets.size()).append('\n');
                        for (Patches.TargetFile t : r.targets) {
                            int cc = -1;
                            try { cc = t.classes().size(); } catch (Throwable ignored) { }
                            File carrier = t.dexFile();
                            sb.append("    sha=").append(t.spec.apkSha256)
                              .append(" carrier=")
                              .append(carrier == null ? "MISSING" : carrier.length())
                              .append(" dexes=").append(t.dexCount())
                              .append(" classes=").append(cc)
                              .append(" assets=in-apk")
                              .append('\n');
                        }
                    }
                    sb.append("enabled:\n");
                    for (String ikey : Config.get().patchRefVkeys()) {
                        sb.append("  ").append(ikey.replace('\u0000', '@')).append(" = ")
                          .append(Config.get().patchRefs(ikey)).append('\n');
                    }
                    sb.append("launchProblems:\n");
                    for (Patches.Problem p : Patches.launchProblems(a)) {
                        sb.append("  ").append(p.line()).append("  (").append(PatchText.problem(a, p))
                          .append(")\n");
                    }
                    sb.append("warned = ").append(Patches.warned(a)).append('\n');
                    reportDev(sb.toString(), "dev_patch_status");
                }
            }, "dev-patch-status").start();
            return;
        }

        // 用法：`--es dev_msch /sdcard/xxx.msch [--es dev_msch_slot <槽>]`
        // ★ 为什么要这个口：① 判据在 PC 上（`_lab/msch/` 拿游戏自己的读取器当神谕），
        //   设备这边要看的是**同一份内核在真机上跑真文件**；② 界面入口还没有，
        //   而"缺哪些方块"正是蓝图体检的价值所在（认不出的方块游戏**静默当空气**）。
        String mschPath = intent.getStringExtra("dev_msch");
        if (mschPath != null && !mschPath.isEmpty()) {
            devMsch(mschPath, intent.getStringExtra("dev_msch_slot"));
            return;
        }
    }


    /** 蓝图解析的 dev 口：解析报告 + 缺方块体检（判据 = 本槽已启用模组的**内容表**） */
    private void devMsch(final String path, final String slotArg) {
        final String useSlot = (slotArg == null || slotArg.trim().isEmpty() || "true".equals(slotArg.trim()))
                ? Data.currentSlot(a) : slotArg.trim();
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                long t0 = System.currentTimeMillis();
                try {
                    File f = new File(path);
                    sb.append("文件 = ").append(f.getAbsolutePath()).append("  ")
                      .append(f.length()).append(" 字节\n");
                    sb.append("槽 = ").append(useSlot).append("\n\n");
                    Msch m = Msch.read(f);
                    if (!m.ok) {
                        sb.append("❌ 读不出来（码 ").append(m.errCode).append("）：")
                          .append(m.error).append('\n');
                        sb.append("界面文案 = ").append(MschText.reason(a, m)).append('\n');
                    } else {
                        sb.append(m.report()).append('\n');
                        sb.append("名 = ").append(m.displayName()).append('\n');
                        sb.append("标签 = ").append(m.tags.keySet()).append('\n');
                        sb.append("分类 = ").append(m.labels)
                          .append(m.labelsBad ? "（解析失败，游戏同样忽略）" : "").append('\n');
                        sb.append("字典 = ").append(m.dict).append('\n');

                        // 缺方块体检：判据 = **本槽已启用模组**（+原版）的内容表
                        MapStats.Table tab = MapStatsMods.contentFor(a, useSlot).table;
                        java.util.LinkedHashMap<String, Integer> miss = new java.util.LinkedHashMap<>();
                        java.util.LinkedHashMap<String, Integer> used = new java.util.LinkedHashMap<>();
                        for (Msch.Tile t : m.tiles) {
                            String n = t.block == null ? "(空)" : t.block;
                            used.put(n, (used.containsKey(n) ? used.get(n) : 0) + 1);
                            if (tab == null || tab.row(n) == null) {
                                miss.put(n, (miss.containsKey(n) ? miss.get(n) : 0) + 1);
                            }
                        }
                        sb.append("方块种类 = ").append(used.size()).append("（内容表 ")
                          .append(tab == null ? "读不出来" : tab.size() + " 条").append("）\n");
                        sb.append("用到 = ").append(a.brief(used)).append('\n');
                        sb.append(miss.isEmpty() ? "缺方块 = 没有（这份蓝图在本槽能完整还原）\n"
                                                 : "缺方块 = " + a.brief(miss) + "   ← 游戏会**静默当空气**\n");

                        // 逐格配置（最多 60 行，够看出形状）
                        int n = 0;
                        for (Msch.Tile t : m.tiles) {
                            if (n++ >= 60) {
                                sb.append("… 还有 ").append(m.tiles.size() - 60).append(" 格\n");
                                break;
                            }
                            sb.append("  ").append(t.block).append(" @").append(t.x).append(',')
                              .append(t.y).append(" rot=").append(t.rotation).append("  ")
                              .append(a.cfgText(m, t.config)).append('\n');
                        }
                    }
                    sb.append("\n用时 ").append(System.currentTimeMillis() - t0).append(" ms\n");
                } catch (Throwable t) {
                    sb.append("dev_msch 失败：").append(t).append('\n');
                }
                reportDev(sb.toString(), "dev_msch · " + new File(path).getName());
            }
        }, "dev-msch").start();
    }


    /** F21 的 dev 口：跑一遍统计并把**逐项数字 + 真机耗时**落到 `hub/report-devtool.txt` */


    /**
     * F16：把某个槽**最新的一份**快照恢复回去（跳过界面直接驱动 {@link Backup#restore}）。
     * 用法：`--es dev_backup_restore &lt;槽名&gt; [--es dev_restore_pick &lt;序号 0=最新&gt;]`
     *
     * ★ 为什么单开一个口：`dev_m3_selftest` 只在几十字节的假数据上验过恢复，而
     *   "大文件 + 流式还原"正是这次改造回归风险最高的地方（旧实现 `copyRecursive`
     *   直接写目标；新的走 `tmp + rename` 且边写边算 sha256）。
     *   真机判据与 F6/F6c 一致：**md5 逐字节比对**。
     */
    private void devBackupRestore(final String slot) {
        final int pick = a.intExtra(a.getIntent(), "dev_restore_pick", 0);
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                try {
                    List<Backup.Snapshot> list = Backup.list(a, slot);
                    sb.append("dev_backup_restore 槽=\"").append(slot)
                      .append("\" 快照数=").append(list.size()).append('\n');
                    if (list.isEmpty()) {
                        sb.append("⚠ 没有快照\n");
                    } else {
                        int i = Math.max(0, Math.min(pick, list.size() - 1));
                        Backup.Snapshot ss = list.get(i);
                        sb.append("选中 v").append(ss.version).append(" 快照：")
                          .append(ss.title()).append("  ").append(ss.count)
                          .append(" 个文件 ").append(Util.formatSize(ss.bytes)).append('\n');
                        Backup.RestoreResult rr;
                        // ★ 第 178 轮（杀后台 P1）：与界面共用 pre-op + 恢复的同一入口
                        SlotOps.Restored rs = SlotOps.restoreSlot(a, slot, ss, SlotWrite.UPDATE);
                        rr = rs.result;
                        sb.append("pre-op: ")
                          .append(rs.preOp == null ? "无（空槽/失败，恢复照常）"
                                  : rs.preOp.title())
                          .append('\n');
                        sb.append(rr.ok ? "OK" : "FAILED").append('\n')
                          .append(rr.report).append('\n');
                    }
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                reportDev(sb.toString(), "dev_backup_restore");
            }
        }, "dev-backup-restore").start();
    }


    /**
     * F16：CAS 对象池的「体检 / 回收 / 旧格式迁移」三合一入口。
     * 用法：`--ez dev_cas_stats true` / `--ez dev_cas_gc true` / `--ez dev_cas_migrate true`
     * （`--es` 也行，本口只判 hasExtra）
     *
     * ★ 全在后台线程：扫池（3 万对象）+ 遍历旧格式 `files/`（几百 MB）都是 I/O 密集，
     *   放主线程会 ANR。报告走 {@link #reportDev}，同样落 `hub/report-devtool.txt`。
     * ★ 先报**统计**再执行动作 —— 这样一份报告里就能看到"动作前 vs 动作后"的差别。
     */
    private void devCasReport(final boolean doGc, final boolean doMigrate) {
        final long t0 = System.currentTimeMillis();
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                try {
                    sb.append("casBase = ")
                      .append(Backup.casBaseDir(a).getAbsolutePath()).append('\n');
                    sb.append("hasLegacy = ").append(Backup.hasLegacy(a)).append('\n');

                    long t1 = System.currentTimeMillis();
                    Backup.PoolStats st = Backup.poolStats(a);
                    sb.append("— 统计（").append(System.currentTimeMillis() - t1).append(" ms） —\n");
                    sb.append("快照 ").append(st.snapshots).append(" 份（其中旧格式 ")
                      .append(st.legacySnapshots).append("）\n");
                    sb.append("逻辑总量 ").append(Util.formatSize(st.logical)).append('\n');
                    sb.append("对象池 ").append(st.objects).append(" 个对象 / ")
                      .append(Util.formatSize(st.actual)).append('\n');
                    sb.append("孤儿 ").append(st.orphans).append(" 个 / ")
                      .append(Util.formatSize(st.orphanBytes)).append('\n');
                    sb.append("旧格式实际占用 ").append(Util.formatSize(st.legacyBytes)).append('\n');
                    sb.append("节省率 ").append(String.format(java.util.Locale.US, "%.1f%%",
                            st.saved() * 100)).append('\n');

                    if (doMigrate) {
                        long t2 = System.currentTimeMillis();
                        String rep = Backup.migrateLegacy(a);
                        sb.append("— 迁移（").append(System.currentTimeMillis() - t2).append(" ms） —\n");
                        sb.append(rep == null ? "无旧格式快照\n" : rep);
                    }
                    if (doGc) {
                        long t3 = System.currentTimeMillis();
                        int n = Backup.gcNow(a);
                        sb.append("— GC（").append(System.currentTimeMillis() - t3).append(" ms） —\n");
                        sb.append("删除孤儿对象 ").append(n).append(" 个\n");
                    }
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                sb.append("总耗时 ").append(System.currentTimeMillis() - t0).append(" ms\n");
                reportDev(sb.toString(), "dev_cas");
            }
        }, "dev-cas").start();
    }


    /**
     * 第 412 轮探针：**CAS 存游戏本体的效果与速率**（`--es dev_casbench 1`）。
     *
     * <p>只测不建：读现有 `app_hub/import/*.apk`，池用内部存储的临时目录，跑完删净。
     * 输出走 {@link #reportDev}（`hub/report-devtool.txt`），不进任何产品路径。
     */
    private void devCasBench() {
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                try {
                    CasBench.run(a, sb);
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                reportDev(sb.toString(), "dev_casbench");
            }
        }, "dev-casbench").start();
    }


    /**
     * 第 415 轮探针：**按条目 CAS**（对象池）的 ingest / 物化 / ART 验收（`--es dev_casentry 1`）。
     *
     * <p>只测不建：读现有 `app_hub/import/*.apk`，池用内部存储的临时目录
     * `app_hub/casentry/`，跑完保留（便于外部 `du` 复核块开销），不复用任何产品路径。
     * 输出走 {@link #reportDev}（`hub/report-devtool.txt`）。
     */
    private void devCasEntry(final boolean keep) {
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                try {
                    CasEntryBench.run(a, sb, keep);
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                reportDev(sb.toString(), "dev_casentry");
            }
        }, "dev-casentry").start();
    }

    /** 清掉 {@link #devCasEntry} 留下的池（对象是只读的，先 setWritable 再删） */
    private void devCasEntryClean() {
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                try {
                    File base = new File(Paths.privateDir(a), "casentry");
                    long before = 0;
                    try { before = new File(base, "objects").exists()
                            ? dirBytes(new File(base, "objects")) : 0; } catch (Throwable ignored) { }
                    boolean had = base.exists();
                    CasEntryBench.deleteTree(base);
                    sb.append("dev_casentry_clean：").append(had ? "删了 " + before + " B" : "本来就没有")
                      .append(base.exists() ? "（仍有残留！）" : "（已净）").append('\n');
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                reportDev(sb.toString(), "dev_casentry_clean");
            }
        }, "dev-casentry-clean").start();
    }

    private static long dirBytes(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long n = 0;
        File[] fs = f.listFiles();
        if (fs != null) for (File c : fs) n += dirBytes(c);
        return n;
    }

    /**
     * 目录 / symlink 能不能当资产源（`--es dev_casentry_dir 1`）。
     *
     * <p>这是「能不能不物化」的分水岭：若 `addAssetPath` 吃目录，对象池本身就能直接喂 ART，
     * 那 83 MB 物化包和版本少时的倒亏都不存在了。旧计划 4.4b 登记了这两个探针但一直没测。
     */
    private void devCasEntryDir() {
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                try {
                    CasEntryBench.dirRedirect(a, sb);
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                reportDev(sb.toString(), "dev_casentry_dir");
            }
        }, "dev-casentry-dir").start();
    }

    /**
     * 按条目 CAS（P1）：把 `import/` 下的包收进对象池并写清单。
     *
     * <p>用法：`--es dev_cas_ingest 1`（全部）或 `--es dev_cas_ingest v1607.apk`；
     * 默认会把开关打开（`--es cas_on 0` 只入库不开）。</p>
     */
    private void devCasIngest(final String which, final String casOn) {
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                sb.append("== dev_cas_ingest ==\n");
                try {
                    boolean on = casOn == null || !"0".equals(casOn.trim());
                    if (on) {
                        Config.get().setCasGameEnabled(true);
                    }
                    sb.append("cas_game = ").append(Config.get().casGameEnabled()).append('\n');
                    File ov = OverrideDex.ensure(a);
                    sb.append("override.dex = ").append(ov == null ? "(missing)" : ov.length() + " B")
                            .append('\n');
                    if (ov == null) {
                        sb.append("FAILED: override.dex 不在 assets 里\n");
                        reportDev(sb.toString(), "dev_cas_ingest");
                        return;
                    }
                    File dir = Importer.importDir(a);
                    File[] apks = dir.listFiles();
                    if (apks == null) apks = new File[0];
                    int done = 0;
                    for (File f : apks) {
                        if (f == null || !f.isFile() || !f.getName().endsWith(".apk")) continue;
                        if (which != null && !"1".equals(which.trim())
                                && !f.getName().equals(which.trim())) continue;
                        PkgIngest.Stats st = new PkgIngest.Stats();
                        try {
                            PkgManifest m = PkgIngest.ingest(a, f, "import:" + f.getName(),
                                    f.getName().replace(".apk", ""), null, Util.md5(f), st);
                            sb.append("- ").append(f.getName()).append(": ").append(st)
                                    .append('\n');
                            if (m != null) sb.append("  manifest -> ").append(m.describe()).append('\n');
                            done++;
                        } catch (Throwable t) {
                            sb.append("- ").append(f.getName()).append(": FAILED ").append(t).append('\n');
                        }
                    }
                    long[] pool = Pkgs.get(a).stats();
                    sb.append("pool: ").append(pool[0]).append(" obj / ")
                            .append(String.format(java.util.Locale.US, "%.1f MB", pool[1] / 1048576.0)).append('\n');
                    sb.append("done: ").append(done).append(" package(s)\n");
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                reportDev(sb.toString(), "dev_cas_ingest");
            }
        }, "dev-cas-ingest").start();
    }

    /** 看清单与池的状态，可选把开关关掉（`--ez cas_off true`）。 */
    private void devCasInfo(boolean casOff) {
        StringBuilder sb = new StringBuilder();
        sb.append("== dev_cas_info ==\n");
        if (casOff) {
            Config.get().setCasGameEnabled(false);
        }
        sb.append("cas_game = ").append(Config.get().casGameEnabled()).append('\n');
        File ov = OverrideDex.ensure(a);
        sb.append("override.dex = ").append(ov == null ? "(missing)" : ov.length() + " B").append('\n');
        long[] pool = Pkgs.get(a).stats();
        sb.append("pool = ").append(pool[0]).append(" obj / ")
                .append(String.format(java.util.Locale.US, "%.1f MB", pool[1] / 1048576.0)).append('\n');
        for (PkgManifest m : PkgIngest.all(a)) {
            sb.append("- ").append(m.vkey).append("  ").append(m.describe())
                    .append("  arc=").append(m.arc == null ? "-" : m.arc.reason).append('\n');
        }
        reportDev(sb.toString(), "dev_cas_info");
    }

    /** 手动跑一次游戏包池的孤儿回收（`--es dev_pkggc 1`），报告回收前后与释放量。 */
    private void devPkgGc() {
        StringBuilder sb = new StringBuilder();
        sb.append("== dev_pkggc ==\n");
        long[] before = Pkgs.get(a).stats();
        sb.append("before = ").append(before[0]).append(" obj / ").append(before[1]).append(" B\n");
        int live = 0;
        for (PkgManifest m : PkgIngest.all(a)) {
            live += m.entries.size();
        }
        sb.append("live entries = ").append(live).append('\n');
        long freed = PkgAdmin.collect(a);
        long[] after = Pkgs.get(a).stats();
        sb.append("freed = ").append(freed).append(" B\n");
        sb.append("after = ").append(after[0]).append(" obj / ").append(after[1]).append(" B\n");
        reportDev(sb.toString(), "dev_pkggc");
    }

    /**
     * 同名 AndroidFi 替换 + 对象池（`--es dev_poolspike 1`）。
     *
     * <p>这是「能不能完全不物化」的最后一道验证：把 APK 藏起来后，只用对象池 +
     * override.dex 造 classloader，看资产是否还能逐字节读出来。
     * 前提：override.dex 已放在 `app_hub/poolspike/override.dex`。
     */
    private void devPoolSpike() {
        String apkName = a.getIntent().getStringExtra("poolspike_apk");
        if (apkName == null || apkName.isEmpty()) apkName = "v160.apk";
        final String name = apkName;
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                sb.append("== dev_poolspike ==\n");
                try {
                    PoolSpike.run(a, sb, name);
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                reportDev(sb.toString(), "dev_poolspike");
            }
        }, "dev-poolspike").start();
    }


    /**
     * 从 adb 直接起一个版本（`GameSlot` 不 exported，adb 起不来）：
     * `--es dev_start v1607.apk`，也接受 `import:v1607.apk` 全 key。
     */
    private void devStart(String key) {
        String k = key == null ? "" : key.trim();
        if (k.isEmpty()) {
            reportDev("dev_start: 缺版本 key", "dev_start");
            return;
        }
        if (k.indexOf(':') < 0) k = "import:" + k;
        Versions.Entry hit = null;
        try {
            for (Versions.Entry e : Versions.scanAll(a)) {
                if (k.equals(e.key())) {
                    hit = e;
                    break;
                }
            }
        } catch (Throwable t) {
            reportDev("dev_start 扫描失败: " + t, "dev_start");
            return;
        }
        if (hit == null) {
            StringBuilder sb = new StringBuilder("dev_start: 找不到 ").append(k).append("\n可选：\n");
            try {
                for (Versions.Entry e : Versions.scanAll(a)) sb.append("  ").append(e.key()).append('\n');
            } catch (Throwable ignored) {
            }
            reportDev(sb.toString(), "dev_start");
            return;
        }
        final Versions.Entry e = hit;
        a.runOnUiThread(new Runnable() {
            @Override public void run() {
                MainActivity.startVersion(a, e, null, null, null);
            }
        });
    }


    /**
     * 起一个**已安装**的版本（`dev_start` 只认 `import:` 键，已装版本用这个）。
     * 用法：`--es dev_pkg com.github.tinylake.mindustryX [--es dev_slot guard]`。
     * 直接起 GameSlot（不 exported，同 UID 内部 startActivity），绕开实例的槽归档门 ——
     * 只为验证，槽用独立名字，别碰用户槽。
     */
    private void devStartPkg(String pkg, String slotArg) {
        String k = pkg == null ? "" : pkg.trim();
        if (k.isEmpty()) {
            reportDev("dev_pkg: 缺包名", "dev_pkg");
            return;
        }
        String slot = slotArg == null || slotArg.trim().isEmpty() ? "guard" : slotArg.trim();
        Intent i = new Intent(a, GameSlot.class);
        i.putExtra("pkg", k);
        i.putExtra("slot", slot);
        a.startActivity(i);
        reportDev("dev_pkg: " + k + " slot=" + slot, "dev_pkg");
    }


    /**
     * F6c：把「导出整槽」跑一遍写到**设备上的绝对路径**（跳过 SAF 选择器）。
     * 走的是与界面完全相同的 {@link Data#contentRoots} + {@link Exporter#zipTo}，
     * 目的只有一个：把"这次到底打包了哪些条目"变成可自动取证的产物。
     * 用法：`--es dev_zip_export <绝对路径.zip> [--es dev_zip_slot <槽>]`
     * ⚠️ 路径必须落在应用自己够得着的地方（`Android/data/io.mdt.launcher/…`）——
     *   targetSdk 36 下直接写 `/sdcard/Download` 会 EACCES。
     */
    private void devZipExport(final String slotArg, final File dest) {
        final String slot = (slotArg == null || slotArg.isEmpty())
                ? Data.currentSlot(a) : slotArg;
        new Thread(new Runnable() {
            @Override public void run() {
                final StringBuilder sb = new StringBuilder();
                sb.append("dev_zip_export 槽=\"").append(slot).append("\" -> ")
                  .append(dest.getAbsolutePath()).append('\n');
                try {
                    List<File> roots = Data.contentRoots(a, slot);
                    sb.append("roots(").append(roots.size()).append(") = ");
                    for (File f : roots) sb.append(f.getName()).append(f.isDirectory() ? "/ " : " ");
                    sb.append('\n');
                    if (dest.exists() && !dest.delete()) {
                        sb.append("⚠ 旧文件删不掉，会接着写\n");
                    }
                    Exporter.Result r = Exporter.zipTo(a, Uri.fromFile(dest),
                            Data.dirOf(a, slot), roots);
                    sb.append("zip: files=").append(r.files).append(" raw=").append(r.rawBytes)
                      .append(" out=").append(r.outBytes).append('\n');
                    sb.append("落盘大小=").append(dest.length()).append('\n');
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                reportDev(sb.toString(), "dev_zip_export");
            }
        }, "dev-zip-export").start();
    }


    /**
     * 第 141 轮：把「导出分享包」跑一遍写到**设备上的绝对路径**（跳过 SAF 选择器）。
     *
     * <p>与 {@link #devZipExport} 并排、只差一个 {@link SlotIo#shareXform}，目的同样是
     * 把"这次到底打包了哪些条目、`settings.bin` 被剥成了什么样"变成可自动取证的产物
     * （SAF 的"选一个保存位置"在 adb 下驱动不了）。
     * 用法：`--es dev_share_export <绝对路径.zip> [--es dev_share_slot <槽>]`
     */
    private void devShareExport(final String slotArg, final File dest) {
        final String slot = (slotArg == null || slotArg.isEmpty())
                ? Data.currentSlot(a) : slotArg;
        new Thread(new Runnable() {
            @Override public void run() {
                final StringBuilder sb = new StringBuilder();
                sb.append("dev_share_export 槽=\"").append(slot).append("\" -> ")
                  .append(dest.getAbsolutePath()).append('\n');
                try {
                    List<File> roots = Data.contentRoots(a, slot);
                    sb.append("roots(").append(roots.size()).append(") = ");
                    for (File f : roots) sb.append(f.getName()).append(f.isDirectory() ? "/ " : " ");
                    sb.append('\n');
                    SharePack.Plan plan = SharePack.plan(Data.dirOf(a, slot));
                    sb.append("plan: ok=").append(plan.ok())
                      .append(" hasSettings=").append(plan.hasSettings)
                      .append(" removed=").append(plan.removedKeys)
                      .append("(serverIds=").append(plan.serverIds).append(')')
                      .append(" dropped=").append(plan.dropped)
                      .append(" settingsBytes=").append(plan.settings == null ? "原样" : plan.settings.length)
                      .append('\n');
                    if (!plan.ok()) {
                        // 🔴 与界面**同一个决定**：读不出来就不打包（`SlotIo.shareSlot` 在
                        //    plan 失败时弹 `share_slot_err_settings` 并**不**启动 SAF）。
                        //    这里要是照打不误，两条路就会给出两种行为 —— 而 dev 口正是
                        //    用来证明"界面那条路会怎么做"的（第 88.11 那条教训）。
                        sb.append("plan FAILED: ").append(plan.failReason).append('\n');
                        sb.append("REFUSED: 与界面同路 —— 读不出来就不导出\n");
                        reportDev(sb.toString(), "dev_share_export");
                        return;
                    }
                    if (dest.exists() && !dest.delete()) {
                        sb.append("⚠ 旧文件删不掉，会接着写\n");
                    }
                    Exporter.Result r = Exporter.zipTo(a, Uri.fromFile(dest),
                            Data.dirOf(a, slot), roots, SlotIo.shareXform(plan));
                    sb.append("zip: files=").append(r.files).append(" raw=").append(r.rawBytes)
                      .append(" out=").append(r.outBytes).append('\n');
                    sb.append("落盘大小=").append(dest.length()).append('\n');
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                reportDev(sb.toString(), "dev_share_export");
            }
        }, "dev-share-export").start();
    }


    /**
     * 第 127 轮：**批量导入 / 导出**跑一遍（跳过 SAF 选择器，直接对设备绝对路径干活）。
     *
     * <p>★ 为什么必须有它：SAF 的"选多个文件 / 选一个保存位置"在 adb 下无法驱动，
     * 而这一轮的两个承诺（"多份打成一个 zip"、"整包 zip 能解开逐份导回来"）
     * 只能靠**往返**取证：导出 → 看 zip → 导入到另一个槽 → 比 md5。
     * 走的实现与界面完全相同（{@link Exporter#zipSources} / {@link BatchIo#importSync}）。
     *
     * @param export true = 导出到 {@code path}（一个 zip）；false = 把 {@code path}
     *               （**一个文件** 或 **一个目录**里的全部文件）当成待导入的一批
     */
    private void devBatch(final String slot, final int kind, final File path, final boolean export) {
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                sb.append(export ? "dev_batch_export" : "dev_batch_import")
                  .append(" 槽=\"").append(slot).append("\" kind=").append(BatchIo.keyOf(kind))
                  .append(" 路径=").append(path.getAbsolutePath()).append('\n');
                try {
                    if (export) {
                        if (path.exists() && !path.delete()) sb.append("⚠ 旧文件删不掉，会接着写\n");
                        List<Exporter.Src> srcs = a.collectSrcs(a, slot, kind);
                        sb.append("扫到条目 ").append(srcs.size()).append(" 个\n");
                        Exporter.Result r = Exporter.zipSources(a,
                                Uri.fromFile(path), srcs);
                        sb.append("zip: files=").append(r.files).append(" raw=").append(r.rawBytes)
                          .append(" out=").append(r.outBytes).append('\n');
                        sb.append("落盘大小=").append(path.length()).append('\n');
                    } else {
                        List<File> fs = new ArrayList<>();
                        if (path.isFile()) {
                            fs.add(path);
                        } else {
                            File[] kids = path.listFiles();
                            if (kids != null) {
                                java.util.Arrays.sort(kids);
                                for (File f : kids) if (f.isFile()) fs.add(f);
                            }
                        }
                        List<BatchIo.Doc> docs = BatchIo.docsFromFiles(fs);
                        sb.append("待导入 ").append(docs.size()).append(" 个\n");
                        BatchIo.Report rep = BatchIo.importSync(a, slot, docs, kind, true);
                        sb.append(rep.text(a));
                    }
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                reportDev(sb.toString(), export ? "dev_batch_export" : "dev_batch_import");
            }
        }, "dev-batch").start();
    }


    /**
     * F6c：**只看包**（= {@link SlotZip#inspect}），不解包。
     * 用法：`--es dev_zip_list /sdcard/xxx.zip`
     * ★ 存在的意义：解包会改盘，而"这个包到底被认成什么格式"必须能单独验 ——
     *   否则判错了只能靠事后翻存档列表反推。
     */
    private void devZipList(final File src) {
        new Thread(new Runnable() {
            @Override public void run() {
                final StringBuilder sb = new StringBuilder();
                sb.append("dev_zip_list ").append(src.getAbsolutePath()).append('\n');
                try {
                    File tmp = SlotZip.stage(a, Uri.fromFile(src));
                    try {
                        SlotZip.Info inf = SlotZip.inspect(a, tmp);
                        sb.append("files=").append(inf.files)
                          .append(" dirs=").append(inf.dirs)
                          .append(" bytes=").append(inf.bytes)
                          .append(" sizeKnown=").append(inf.sizeKnown).append('\n');
                        sb.append("nativeFormat=").append(inf.nativeFormat)
                          .append(" hasSaves=").append(inf.hasSaves)
                          .append(" known=").append(inf.known)
                          .append(" skipped=").append(inf.skipped).append('\n');
                        sb.append("strip=\"").append(inf.strip).append("\"\n");
                        sb.append("tops=").append(inf.tops).append('\n');
                    } finally {
                        SlotZip.unstage(tmp);
                    }
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                reportDev(sb.toString(), "dev_zip_list");
            }
        }, "dev-zip-list").start();
    }


    /**
     * F6c：直接解包（跳过 SAF 选包），走与界面**完全相同**的
     * {@link SlotZip#stage} → {@link SlotZip#inspect} → {@link SlotZip#extract} 三步。
     *
     * 用法：`--es dev_zip_import /sdcard/xxx.zip [--es dev_zip_slot <槽>] [--es dev_zip_mode <0|1|2>]`
     *   mode：0 = 更新（默认，只覆盖同名）/ 1 = 补齐（同名保留槽里的）/ 2 = 覆盖（先清空）。
     *   ⚠️ 旧的 `--es dev_zip_wipe 1` 仍认，等价于 mode=2（2026-10-05 第 104 轮把
     *      "要不要清空"扩成了三个模式，老脚本不该因此失效）。
     */
    private void devZipImport(final File src, final String slotArg, final int modeArg) {
        final String slot = (slotArg == null || slotArg.isEmpty())
                ? Data.currentSlot(a) : slotArg;
        final int mode = SlotWrite.sane(modeArg);
        new Thread(new Runnable() {
            @Override public void run() {
                final StringBuilder sb = new StringBuilder();
                sb.append("dev_zip_import ").append(src.getAbsolutePath())
                  .append(" -> 槽 \"").append(slot).append("\"  mode=").append(mode).append('\n');
                try {
                    File tmp = SlotZip.stage(a, Uri.fromFile(src));
                    try {
                        SlotZip.Info inf = SlotZip.inspect(a, tmp);
                        sb.append("inspect: files=").append(inf.files)
                          .append(" native=").append(inf.nativeFormat)
                          .append(" strip=\"").append(inf.strip).append("\"\n");
                        // ★ 第 178 轮（杀后台 P1）：与界面走**同一个**上层入口
                        //   （pre-op 快照 + 解包 + 中断标记），不再只驱动数据层。
                        SlotZip.Imported im = SlotZip.importSlot(a, tmp, inf, slot, mode);
                        SlotZip.Result r = im.result;
                        sb.append("pre-op: ")
                          .append(im.preOp == null ? "无（空槽/失败，导入照常）"
                                  : im.preOp.title())
                          .append('\n');
                        sb.append("extract: files=").append(r.files)
                          .append(" bytes=").append(r.bytes)
                          .append(" skipped=").append(r.skipped)
                          .append(" kept=").append(r.kept)
                          .append(" wiped=").append(r.wiped).append('\n');
                        sb.append("槽目录=").append(Data.dirOf(a, slot)).append('\n');
                    } finally {
                        SlotZip.unstage(tmp);
                    }
                } catch (Throwable t) {
                    sb.append("FAILED: ").append(t).append('\n');
                }
                reportDev(sb.toString(), "dev_zip_import");
            }
        }, "dev-zip-import").start();
    }


    /**
     * dev_compat：对任意 APK 跑一次 F18 兼容性探测并落盘（**不导入、不启动**）。
     *
     * ★ 为什么值得单独开一个口：判据是"**按能力**探测"而不是版本号 ⇒ 必须能对着**任意样本**
     *   取证（归档包里 30 个包、用户随时补进来的新包，还得能对照新旧两版）。
     *   弹窗截图没法自动化，报告可以 —— 落 `hub/report-devtool.txt`。
     */
    private void devCompat(final String path) {
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                sb.append("=== dev_compat ").append(new java.util.Date()).append(" ===\n");
                sb.append("APK  = ").append(path).append('\n');
                File f = new File(path);
                sb.append("存在 = ").append(f.exists())
                        .append("   大小 = ").append(f.length()).append(" B\n\n");
                boolean ok = false;
                try {
                    Compat.Probe p = Compat.probe(f);
                    sb.append(Compat.describe(p));
                    ok = p.runnable();
                    if (!ok) {
                        sb.append("\n拒绝文案 = ")
                                .append(Compat.rejectReason(a, p).replace('\n', ' '))
                                .append('\n');
                    }
                } catch (Throwable t) {
                    sb.append("探测异常: ").append(t).append('\n');
                }
                reportDev(sb.toString(), ok ? "dev_compat: 可进管线" : "dev_compat: 拒绝");
            }
        }, "dev-compat").start();
    }


    /**
     * dev_logs_export：把"全部日志"导出成**一个文件**并落盘（F20）。
     *
     * 用法：`--es dev_logs_export &lt;绝对路径.txt&gt;`
     *      ＋（可选）`--es dev_logs_scrub 1` ⇒ 跑**脱敏那一档**（第 142 轮）
     *
     * ★ 为什么必须有这个口：导出本身走 SAF 选择器（系统界面），**没法自动化点** ——
     *   而"导出的内容对不对"恰恰是唯一值得验的东西（漏一段不会崩、不会报错）。
     *   这个口走与 {@link LogActivity#compose} **同一个**拼装函数，只是把落点
     *   换成 adb 给的路径 ⇒ 取回来逐段比对即可。
     * ⚠️ 落点用 {@link Util#atomicWriteText}（先写 .tmp 再改名）：避免 adb 在
     *   写一半时把文件取走、拿到半截内容后误判成"导出有 bug"。
     */
    private void devLogsExport(final File dst, final boolean scrub) {
        new Thread(new Runnable() {
            @Override public void run() {
                String rep;
                try {
                    LogActivity.Snap s = LogActivity.readAll(a);
                    LogActivity.Composed c = LogActivity.build(a, s,
                            LogActivity.exportHeader(a, scrub), null, scrub);
                    String text = c.text;
                    Util.atomicWriteText(dst, text);
                    rep = "dev_logs_export ok" + (scrub ? "（脱敏档）" : "（原件）") + "\n"
                            + "目标 = " + dst.getAbsolutePath() + "\n"
                            + "正文 = " + text.length() + " 字符 / " + text.getBytes("UTF-8").length + " B\n"
                            + "落盘 = " + dst.length() + " B\n"
                            + "隐去 = " + c.hits + " 处\n"
                            + (scrub ? "已知敏感值 = " + LogActivity.readSecrets(a).size() + " 条\n" : "")
                            + (LogActivity.hasAnyLog(s) ? "" : "⚠️ 三个源一个都不存在（导出的是空壳）\n");
                } catch (Throwable t) {
                    rep = "dev_logs_export failed: " + t;
                }
                final String f = rep;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() { reportDev(f, "dev_logs_export"); }
                });
            }
        }, "dev-logs-export").start();
    }


    /** 开发口的统一收尾：写 hub/report-devtool.txt + 弹出来（用户看不到 logcat） */
    private void reportDev(final String text, final String title) {
        android.util.Log.i("MDTLauncher", title + ": " + text.replace("\n", " | "));
        String path = "(写报告失败)";
        try {
            File out = new File(Data.hubDir(a), "report-devtool.txt");
            Util.atomicWriteText(out, text);
            path = out.getAbsolutePath();
        } catch (Throwable t) {
            android.util.Log.w("MDTLauncher", "report write failed: " + t);
        }
        final String fp = path;
        a.runOnUiThread(new Runnable() {
            @Override public void run() {
                a.alert(title, text + "\n" + fp);
                a.rescan();
            }
        });
    }


    /**
     * F15：**只落盘、不弹窗**的 dev 报告。
     *
     * ★ 为什么不能复用 {@link #reportDev}：给"调用后紧接着 recreate()"的口用 ——
     *   弹窗属于旧 Activity，重建时被销毁（白弹一次），更要命的是遮罩会**叠起来**：
     *   本轮实测连调三次 `dev_theme`，三层 AlertDialog 的 dim 相乘把整屏压成纯黑，
     *   `screencap` 出来一片 #000000、`uiautomator dump` 直接报 could not get idle state，
     *   看起来像"主题把界面搞崩了"，实际只是遮罩叠层（**差点误判成缺陷**）。
     */
    private void writeDevReport(String text) {
        android.util.Log.i("MDTLauncher", "dev report: " + text.replace("\n", " | "));
        try {
            File out = new File(Data.hubDir(a), "report-devtool.txt");
            Util.atomicWriteText(out, text);
        } catch (Throwable t) {
            android.util.Log.w("MDTLauncher", "report write failed: " + t);
        }
    }


    /**
     * F3：把设置与各槽策略写进 hub/report-settings.txt。
     * ★ 本 ROM 会滤掉应用自己的 main logcat ⇒ 运行期证据一律落文件（本工程固定纪律）。
     */
    private void devDumpSettings(String tag) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("[").append(tag).append("]\n");
            sb.append("default_slot=").append(Config.get().defaultSlot()).append('\n');
            sb.append("max_log_files=").append(Config.get().maxLogFiles()).append('\n');
            // F15：主题（0=跟随系统 1=浅色 2=深色）+ 本次实例实际的 night 位
            sb.append("theme_mode=").append(Config.get().themeMode()).append('\n');
            // 第 364 轮（多开）：记账改成"一槽一局"，报告里逐局列出来
            List<Config.Session> sessions = Config.get().sessions();
            sb.append("sessions=").append(sessions.size()).append('\n');
            for (Config.Session ss : sessions) {
                sb.append("  session[").append(ss.slot).append("] key=")
                  .append(ss.key).append(" at=").append(ss.at).append('\n');
            }
            List<Data.Slot> slots = Data.allSlots(a);
            sb.append("slots=").append(slots.size()).append('\n');
            for (Data.Slot s : slots) {
                Config.BackupPolicy p = Config.get().backupPolicy(s.name);
                sb.append("  policy[").append(s.name).append("] enabled=").append(p.enabled)
                  .append(" min=").append(p.minMinutes)
                  .append(" max=").append(p.maxBackups).append('\n');
            }
            File dir = Data.hubDir(a);
            File out = new File(dir, "report-settings.txt");
            Util.atomicWriteText(out, sb.toString());
            a.alert("dev_setting_dump", out.getAbsolutePath() + "\n\n" + sb);
        } catch (Throwable t) {
            a.alert("dev_setting_dump failed", String.valueOf(t));
        }
    }


    /**
     * F5 的自动化回归：伪造"一局刚结束"的账 + 检查点 → 触发结算 → 读回结果。
     *
     * <p>用法：`--es dev_autobackup_test &lt;槽名&gt; [--es dev_ab_min &lt;门槛分钟&gt;]`
     * 默认把门槛设成 0 ⇒ 判定(≈2 分 20 秒) >= 0 恒成立 ⇒ 必定走到快照那一步。
     * （真实门槛 20 分钟没法在自动化里等，所以这里改的是门槛而不是时钟。）
     *
     * <p>★ 2026-11-17：结算改成"读检查点、没有就跳过" ⇒ 这条回归**必须同时造检查点**，
     * 否则它测的只是"跳过"那条路。检查点的 `at` 往前挪 (min+2) 分钟，模拟"玩够了"。
     */
    private void devAutoBackupTest(final String slot) {
        final int min = a.intExtra(a.getIntent(), "dev_ab_min", 0);
        Config.get().setBackupPolicy(slot, true, min,
                Config.get().backupPolicy(slot).maxBackups);
        final long now = System.currentTimeMillis();
        final long at = now - (min + 2L) * 60000L;
        // 只替换这一槽的账，别的槽的待结算局原样保留（sessionRestore 是整体覆盖）
        java.util.List<Config.Session> keep = new java.util.ArrayList<Config.Session>();
        for (Config.Session s : Config.get().sessions()) {
            if (s != null && !slot.equals(s.slot)) keep.add(s);
        }
        keep.add(new Config.Session(slot, "dev:autobackup", at));
        Config.get().sessionRestore(keep);
        SessionTime.write(a, android.os.Process.myPid(), Util.processName(),
                "dev:autobackup", slot, at, now, now - at);
        final int before = Backup.list(a, slot).size();
        AutoBackup.settle(a);            // 游戏没跑 ⇒ 内部判 :game 已死成立

        new Thread(new Runnable() {
            @Override public void run() {
                // ★ 2026-11-17：不能只 awaitIdle 一次 —— settle 里的备份线程可能**还没开始**
                //   beginWork，awaitIdle 会立刻返回（dev 口曾因此报「备份数=0」而快照其实成了）。
                //   ⇒ 轮询到"备份数真涨了"或超时。
                int count = before;
                long end = System.currentTimeMillis() + 15000;
                while (System.currentTimeMillis() < end) {
                    AutoBackup.awaitIdle(2000);
                    count = Backup.list(a, slot).size();
                    if (count > before) break;
                    try {
                        Thread.sleep(200);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                final StringBuilder sb = new StringBuilder();
                sb.append("dev_autobackup_test slot=").append(slot)
                  .append(" min=").append(min).append('\n');
                List<Config.Session> left = Config.get().sessions();
                sb.append("结算后 sessions=").append(left.size())
                  .append("  （这个槽应为空 = 已清账；别的槽的局不该被它带走）\n");
                for (Config.Session ss : left) {
                    sb.append("  · ").append(ss.slot).append("  at=").append(ss.at).append('\n');
                }
                List<Backup.Snapshot> list = Backup.list(a, slot);
                sb.append("现在备份数=").append(count)
                  .append("（结算前 ").append(before).append("）\n");
                for (Backup.Snapshot ss : list) {
                    sb.append("  · ").append(ss.title()).append("  ")
                      .append(ss.count).append(" 个文件 ")
                      .append(Util.formatSize(ss.bytes)).append('\n');
                }
                try {
                    Util.atomicWriteText(
                            new File(Data.hubDir(a), "report-devtool.txt"),
                            sb.toString());
                } catch (Throwable t) {
                    sb.append("写报告失败: ").append(t);
                }
                a.runOnUiThread(new Runnable() {
                    @Override public void run() { a.alert("dev_autobackup_test", sb.toString()); }
                });
            }
        }).start();
    }


    /**
     * 第 307 轮：更新器的**完整链路**（第 4 轮的安装不在这里）。
     *
     * <p>判据全在报告里：`step = ok` + `apkBytes` 是成功；失败时 `step` 指出卡在哪
     * （network / parse / url / size / sha / sign / io），`leftovers` 必须为 0
     * —— 半截包留在目录里是最容易被忽略的那种"看起来成功了"。
     */
    private void devUpdateRun(final String manifestUrl) {
        new Thread(new Runnable() {
            @Override public void run() {
                UpdateFetcher.Outcome o = UpdateFetcher.run(a, manifestUrl);
                StringBuilder sb = new StringBuilder();
                sb.append("manifest = ").append(manifestUrl).append('\n');
                sb.append("step   = ").append(o.step).append('\n');
                sb.append("ms     = ").append(o.ms).append('\n');
                if (o.detail != null) sb.append("detail = ").append(o.detail).append('\n');
                if (o.manifest != null && o.manifest.ok()) {
                    sb.append("versionCode = ").append(o.manifest.versionCode).append('\n');
                    sb.append("size        = ").append(o.manifest.size).append('\n');
                    sb.append("sha256      = ").append(o.manifest.sha256).append('\n');
                    sb.append("url         = ").append(o.manifest.url).append('\n');
                }
                if (o.apk != null) {
                    sb.append("apk      = ").append(o.apk.getAbsolutePath()).append('\n');
                    sb.append("apkBytes = ").append(o.apk.length()).append('\n');
                }
                File dir = UpdateFetcher.dir(a);
                sb.append("dir      = ").append(dir.getAbsolutePath()).append('\n');
                File[] left = dir.listFiles();
                sb.append("leftovers = ").append(left == null ? 0 : left.length).append('\n');
                if (left != null) {
                    for (File f : left) sb.append("  - ").append(f.getName()).append('\n');
                }
                final String text = sb.toString();
                try {
                    Util.atomicWriteText(new File(Data.hubDir(a), "report-update.txt"), text);
                } catch (Throwable ignored) {
                }
                a.runOnUiThread(new Runnable() {
                    @Override public void run() { a.alert("dev_update_run", text); }
                });
            }
        }, "mdt-dev-update-run").start();
    }

    /**
     * 第 308 轮：下载 → 四道门 → **提交安装会话**。
     *
     * <p>**这个口不会自己装着**：提交之后系统会弹确认界面，用户点了才真的装。
     * 进程在这期间可能被杀 ⇒ "已提交"必须先落盘（`report-install-submit.txt`），
     * 最终结果由 {@link InstallResultReceiver} 写 `report-install.txt`。
     *
     * <p>判据：`precheck = ok` + `submit = ok` ⇒ 会话已交出去；
     * `result = not submitted` ⇒ 四道门里有一道没过（哪一道看 `precheck`）。
     */
    private void devUpdateInstall(final String manifestUrl) {
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                sb.append("manifest = ").append(manifestUrl).append('\n');

                UpdateFetcher.Outcome o = UpdateFetcher.run(a, manifestUrl);
                sb.append("fetch    = ").append(o.step).append('\n');
                if (o.detail != null) sb.append("fetchDetail = ").append(o.detail).append('\n');
                if (o.apk == null) {
                    sb.append("result   = aborted (fetch failed)\n");
                    writeInstallSubmit(sb.toString());
                    return;
                }

                UpdateInstall.Precheck p = UpdateInstall.precheck(a, o.apk);
                sb.append("precheck = ").append(p.ok ? "ok" : p.why).append('\n');
                if (p.detail != null) sb.append("precheckDetail = ").append(p.detail).append('\n');
                sb.append("apkVersionCode = ").append(p.versionCode).append('\n');
                sb.append("curVersionCode = ").append(UpdateInstall.currentVersionCode(a)).append('\n');
                sb.append("apkBytes       = ").append(o.apk.length()).append('\n');

                if (!p.ok) {
                    sb.append("result   = not submitted\n");
                    writeInstallSubmit(sb.toString());
                    return;
                }

                // ★ 先落盘再说：提交之后进程随时可能被杀
                sb.append("result   = submitting\n");
                writeInstallSubmit(sb.toString());
                try {
                    UpdateInstall.submit(a, o.apk);
                    sb.append("submit   = ok (waiting for system confirm)\n");
                } catch (Throwable t) {
                    sb.append("submit   = FAIL ").append(t).append('\n');
                }
                writeInstallSubmit(sb.toString());
            }
        }, "mdt-dev-update-install").start();
    }

    /** 提交侧的报告（与 receiver 那份 `report-install.txt` 分开写，免得互相覆盖）。 */
    private void writeInstallSubmit(String text) {
        try {
            Util.atomicWriteText(new File(Data.hubDir(a), "report-install-submit.txt"), text);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 第 305 轮：更新器 HTTP 探针。
     *
     * <p>它存在的理由：网络那一层**不能用"手机能不能上外网"来验**（不可复现、还依赖代理）。
     * 做法与桌面版当年一致 —— 在 PC 上起一个假服务，用 `adb reverse` 把它映射到手机的
     * `127.0.0.1:<port>`，让手机真的走一遍 Android 网络栈（含**明文策略**）。
     *
     * <p>判据落在 `hub/report-update.txt`：`ok = true` + 字节数 + 耗时是成功；
     * `ok = false` 后面跟异常原文（那是"原始诊断"那一层，可以带类名）。
     */
    private void devUpdateFetch(final String url) {
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder sb = new StringBuilder();
                sb.append("url   = ").append(url).append('\n');
                long t0 = System.currentTimeMillis();
                try {
                    String body = UpdateClient.fetchText(url, UpdateManifest.MAX_BYTES);
                    sb.append("ok    = true\n");
                    sb.append("chars = ").append(body.length()).append('\n');
                    sb.append("ms    = ").append(System.currentTimeMillis() - t0).append('\n');
                    sb.append("--- body (first 2000) ---\n");
                    sb.append(body.length() > 2000 ? body.substring(0, 2000) : body).append('\n');
                } catch (Throwable t) {
                    sb.append("ok    = false\n");
                    sb.append("ms    = ").append(System.currentTimeMillis() - t0).append('\n');
                    sb.append("error = ").append(t).append('\n');
                }
                final String text = sb.toString();
                try {
                    Util.atomicWriteText(new File(Data.hubDir(a), "report-update.txt"), text);
                } catch (Throwable ignored) {
                }
                a.runOnUiThread(new Runnable() {
                    @Override public void run() { a.alert("dev_update_fetch", text); }
                });
            }
        }, "mdt-dev-update").start();
    }

    private void runSelftest() {
        final ProgressDialog pd = ProgressDialog.show(a, Trans.get(a, R.string.selftest_title),
                Trans.get(a, R.string.selftest_running), true, false);
        new Thread(new Runnable() {
            @Override public void run() {
                final String r = SelfTest.runM3(a);
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        pd.dismiss();
                        // ★ F17c：结论同时放进**标题** —— AlertDialog 的标题不随正文滚动，
                        //   于是"过没过"在任何滚动位置都可见（一张截图即可判读）。
                        a.alert(Trans.get(a, R.string.selftest_result) + " · " + SelfTest.summaryOf(r), r);
                        a.rescan();
                    }
                });
            }
        }).start();
    }
}
