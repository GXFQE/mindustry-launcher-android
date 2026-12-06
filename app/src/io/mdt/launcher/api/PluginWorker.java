package io.mdt.launcher.api;

/**
 * 插件在 {@code :game} 进程里的**常驻入口**（v53）。
 *
 * <p>与入口类（{@code createView} / {@code run}）分开：入口类只在主进程的界面里跑，
 * 而 worker 跟着游戏进程 —— 进程退出就什么都没了。宿主在 {@code :game} 的 Application
 * 起来之后、游戏 Activity 起来之前调 {@link #start(Env)}（后台线程）；同一插件只保留一个实例。
 *
 * <p>触发：插件 {@code data} 目录下存在 {@code room.toml} 时宿主才会启动它
 * （Phase 1 的约定；没有配置文件就不常驻，零成本）。
 *
 * <p>⚠️ 宿主与插件同进程、同 UID，这不是沙箱；worker 只拿到 {@link Env} 这几项能力。
 * 实现类必须 {@code public}、有 public 无参构造器。
 *
 * <p>★ 本文件的字符串字面量一律 ASCII（门禁 SRC-02）。
 */
public interface PluginWorker {

    /** 启动 worker；在后台线程调用，抛异常会被宿主吞掉并记日志。 */
    void start(Env env) throws Exception;

    /** 停止 worker；游戏退出时进程直接死，不一定会调到这里。 */
    void stop();

    /** worker 能看到的宿主能力。 */
    interface Env {
        /** 宿主 Application context（不是 Activity）。 */
        android.content.Context context();

        /** 插件自己的数据目录（与界面里 {@code PluginApi.dataDir()} 是同一个）。 */
        java.io.File dataDir();

        /**
         * 从**这个插件的 APK** 里解出并加载 {@code lib/<abi>/lib<name>.so}。
         *
         * @param name 不带 {@code lib} / {@code .so} 的库名
         * @return 成功 true；没有这个 ABI 的库 / 解包或加载失败 ⇒ false（不抛）
         */
        boolean loadNative(String name);

        /** 写 logcat（tag = MDTPluginWorker），带上插件 id。 */
        void log(String message);
    }
}
