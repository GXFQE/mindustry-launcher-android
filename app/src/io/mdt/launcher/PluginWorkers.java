package io.mdt.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.mdt.launcher.api.PluginWorker;

/**
 * {@code :game} 进程里的插件 worker 宿主（Phase 1）。
 *
 * <p>为什么住 {@code :game}：游戏 Host 与隧道要同生共死 —— 游戏进程退出 ⇒ worker 线程跟着死，
 * 不需要前台服务/通知，也不用动清单。主进程只负责写配置、发广播。
 *
 * <p>启动时机：{@code LauncherApp.onCreate} 里（仅 {@code :game} 进程）注册广播 +
 * 扫一遍 {@link Plugins#activeIds}；插件 {@code data/room.toml} 存在才启动。
 * worker 在**后台线程**加载（插件 dex 追加进基础 CL + native），绝不阻塞 Application。
 *
 * <p>状态写插件自己的 {@code data/worker-status.txt}（宿主行带 {@code [host]} 前缀），
 * 供主进程排查。异常一律吞掉只记 logcat。
 *
 * <p>★ 本文件的字符串字面量一律 ASCII（门禁 SRC-02）。
 */
final class PluginWorkers {

    /** 主进程 → {@code :game} 的私有广播（动态注册，不写清单）。 */
    static final String ACTION = "io.mdt.launcher.action.PLUGIN_WORKER";

    /** Phase 1 的启动条件：插件 data 目录里有这个文件才常驻。 */
    static final String TRIGGER = "room.toml";

    /** 宿主写的状态文件（与插件自己的诊断同住；宿主行以 {@link #HOST_PREFIX} 开头）。 */
    static final String STATUS = "worker-status.txt";
    static final String HOST_PREFIX = "[host] ";

    /** worker 能力从 v53 起；{@code plugin.json} 的 api 低于它的不跑。 */
    static final int API_WORKER = 53;

    private static final String TAG = "MDTPluginWorker";

    private static final Object LOCK = new Object();
    private static final Map<String, Worker> LIVE = new HashMap<String, Worker>();
    /** 已经注入 `:game` 基础 CL 的插件 APK 路径（同 id 同版本不重复注入）。 */
    private static final Map<String, String> INJECTED = new HashMap<String, String>();

    private static Context sApp;
    private static boolean sInstalled;

    private PluginWorkers() {}

    /**
     * 只在 {@code :game} 进程执行；主进程 / {@code :probe} 直接返回。
     * 失败只 log —— 这是 Application 启动路径。
     */
    static void install(Context c) {
        if (c == null) return;
        final Context app = c.getApplicationContext() == null ? c : c.getApplicationContext();
        String proc = Util.processName();
        if (!Data.isGameProcessName(app, proc)) {
            return;
        }
        synchronized (LOCK) {
            if (sInstalled) return;
            sInstalled = true;
            sApp = app;
        }
        try {
            register(app);
        } catch (Throwable t) {
            Log.w(TAG, "receiver register failed: " + t);
        }
        try {
            startPending(app);
        } catch (Throwable t) {
            Log.w(TAG, "startPending failed: " + t);
        }
    }

    private static void register(Context app) {
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                String id = intent.getStringExtra("id");
                if (id == null || id.trim().isEmpty()) return;
                String ver = intent.getStringExtra("ver");
                if (intent.getBooleanExtra("start", true)) {
                    startAsync(id.trim(), ver == null ? null : ver.trim());
                } else {
                    stopAsync(id.trim());
                }
            }
        };
        IntentFilter f = new IntentFilter(ACTION);
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            app.registerReceiver(r, f);
        }
        Log.i(TAG, "receiver registered, proc=" + Util.processName());
    }

    /** 进程刚起来时：所有生效中、且有触发文件的插件各起一个 worker。 */
    private static void startPending(Context app) {
        for (String id : Plugins.activeIds(app)) {
            String ver = Plugins.activeVersion(app, id);
            if (ver == null) continue;
            File apk = Plugins.apkOf(app, id, ver);
            if (!new File(dataDir(apk), TRIGGER).isFile()) continue;
            startAsync(id, ver);
        }
    }

    private static void startAsync(final String id, final String verHint) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    start(id, verHint);
                } catch (Throwable e) {
                    Log.w(TAG, id + ": start failed: " + e);
                }
            }
        }, "mdt-worker-" + id);
        t.setDaemon(true);
        t.start();
    }

    private static void stopAsync(final String id) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    stop(id);
                } catch (Throwable e) {
                    Log.w(TAG, id + ": stop failed: " + e);
                }
            }
        }, "mdt-worker-stop-" + id);
        t.setDaemon(true);
        t.start();
    }

    /** 启动一个插件 worker；重复 start 先停旧的（同一插件只保留一个实例）。 */
    private static void start(String id, String verHint) {
        synchronized (LOCK) {
            Worker old = LIVE.remove(id);
            if (old != null) stopQuietly(old);

            String ver = (verHint == null || verHint.isEmpty())
                    ? Plugins.activeVersion(sApp, id) : verHint;
            if (ver == null) {
                Log.w(TAG, id + ": not active, no version");
                return;
            }
            File apk = Plugins.apkOf(sApp, id, ver);
            File data = dataDir(apk);
            if (!new File(data, TRIGGER).isFile()) {
                Log.i(TAG, id + ": no " + TRIGGER + ", skip");
                return;
            }
            statusReset(data, HOST_PREFIX + "starting " + ver);
            try {
                if (!apk.isFile()) {
                    statusAppend(data, HOST_PREFIX + "failed: missing apk");
                    return;
                }
                int api = PluginMeta.apiOf(apk);
                if (api < API_WORKER) {
                    statusAppend(data, HOST_PREFIX + "failed: api " + api + " < " + API_WORKER);
                    return;
                }
                PluginMeta.Info meta = PluginMeta.read(sApp, apk);
                String name = meta.worker;
                if (name == null || name.isEmpty()) {
                    statusAppend(data, HOST_PREFIX + "failed: no worker");
                    return;
                }
                ClassLoader cl = loaderOf(id, apk);
                Object o = cl.loadClass(name).newInstance();
                if (!(o instanceof PluginWorker)) {
                    statusAppend(data, HOST_PREFIX + "failed: not PluginWorker");
                    return;
                }
                PluginWorker impl = (PluginWorker) o;
                Worker w = new Worker(id, ver, apk, data, impl);
                LIVE.put(id, w);
                Log.i(TAG, id + ": worker starting (" + name + ") ver=" + ver);
                try {
                    impl.start(new EnvImpl(id, ver, apk, data));
                    statusAppend(data, HOST_PREFIX + "started");
                    Log.i(TAG, id + ": worker started");
                } catch (Throwable t) {
                    LIVE.remove(id);
                    statusAppend(data, HOST_PREFIX + "failed: " + brief(t));
                    Log.w(TAG, id + ": worker start threw: " + Log.getStackTraceString(t));
                    try { impl.stop(); } catch (Throwable ignored) { }
                }
            } catch (Throwable t) {
                statusAppend(data, HOST_PREFIX + "failed: " + brief(t));
                Log.w(TAG, id + ": worker load failed: " + Log.getStackTraceString(t));
            }
        }
    }

    /** 停一个：没有在跑的就当空操作（广播可能晚到 / 重复）。 */
    private static void stop(String id) {
        synchronized (LOCK) {
            Worker w = LIVE.remove(id);
            if (w == null) {
                Log.i(TAG, id + ": not running, stop ignored");
                return;
            }
            stopQuietly(w);
            statusAppend(w.data, HOST_PREFIX + "stopped");
            Log.i(TAG, id + ": worker stopped");
        }
    }

    private static void stopQuietly(Worker w) {
        if (w == null) return;
        try {
            w.impl.stop();
        } catch (Throwable t) {
            Log.w(TAG, w.id + ": worker stop threw: " + t);
        }
    }

    /**
     * 插件 dex 注入 {@code :game} 进程的**基础 CL**（追加到末尾，不遮蔽宿主 / 游戏）。
     *
     * <p>⚠️ 不用独立的 {@code DexClassLoader}：{@code System.load} 把库绑在**调用类**的 CL 上，
     * 插件类在子 CL 里就找不到宿主 CL 加载的 native 方法（真机：{@code UnsatisfiedLinkError:
     * No implementation found}，而库本身已加载成功）。基础 CL 同一份 ⇒ 插件与宿主共享。
     *
     * <p>代价：同进程里插件类名全局唯一（同名类 = 先注入的那个赢）；换版本要重开进程。
     */
    private static ClassLoader loaderOf(String id, File apk) {
        String path = apk.getAbsolutePath();
        ClassLoader host = sApp.getClassLoader();
        if (path.equals(INJECTED.get(id))) return host;
        List<String> notes = new ArrayList<String>();
        try {
            Reflect.injectDex(host, apk, sApp.getCodeCacheDir(), -1, notes);
        } catch (Throwable t) {
            throw new IllegalStateException("dex inject failed: " + t);
        }
        INJECTED.put(id, path);
        Log.i(TAG, id + ": dex injected into :game CL " + notes);
        return host;
    }

    /** 插件自己的数据目录（与 {@link PluginHost} 的 dataDir 同一个：`<plugins>/<id>/data`）。 */
    private static File dataDir(File apk) {
        File home = apk == null ? null : apk.getParentFile();
        if (home == null) return new File(sApp.getFilesDir(), "plugin-data");
        return new File(home, "data");
    }

    private static void statusReset(File data, String line) {
        try {
            if (!data.isDirectory() && !data.mkdirs()) return;
            Util.atomicWriteText(new File(data, STATUS), line + "\n");
        } catch (Throwable t) {
            Log.w(TAG, "status reset failed: " + t);
        }
    }

    private static void statusAppend(File data, String line) {
        try {
            if (!data.isDirectory() && !data.mkdirs()) return;
            FileOutputStream os = new FileOutputStream(new File(data, STATUS), true);
            try {
                os.write((line + "\n").getBytes("UTF-8"));
            } finally {
                os.close();
            }
        } catch (Throwable t) {
            Log.w(TAG, "status append failed: " + t);
        }
    }

    private static String brief(Throwable t) {
        if (t == null) return "null";
        String m = t.getMessage();
        return t.getClass().getSimpleName() + (m == null || m.isEmpty() ? "" : ": " + m);
    }

    private static final class Worker {
        final String id, ver;
        final File apk, data;
        final PluginWorker impl;

        Worker(String id, String ver, File apk, File data, PluginWorker impl) {
            this.id = id;
            this.ver = ver;
            this.apk = apk;
            this.data = data;
            this.impl = impl;
        }
    }

    private static final class EnvImpl implements PluginWorker.Env {
        private final String id, ver;
        private final File apk, data;

        EnvImpl(String id, String ver, File apk, File data) {
            this.id = id;
            this.ver = ver;
            this.apk = apk;
            this.data = data;
        }

        @Override public Context context() {
            return sApp;
        }

        @Override public File dataDir() {
            if (!data.isDirectory()) data.mkdirs();
            return data;
        }

        @Override public boolean loadNative(String name) {
            return NativeLib.load(sApp, apk, id, ver, name);
        }

        @Override public void log(String message) {
            Log.i(TAG, id + ": " + (message == null ? "" : message));
        }
    }
}
