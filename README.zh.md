[English](README.md) · 简体中文

# Mindustry 管理器

同时安装多个 Mindustry 版本，每个版本的存档 / 地图 / 蓝图 / 模组 / 设置各自独立。游戏 APK 原样加载（官方或 MindustryX 等社区构建均可），不重打包、不重签名、不改包名；一次只能运行一个游戏。

> **找桌面版？** 那是另一个项目 → [Mindustry 启动器（Windows）](https://github.com/GXFQE/mindustry-launcher)。
>
> **当前状态：** [v1.0.0-rc2](https://github.com/GXFQE/mindustry-launcher-android/releases) 是候选版，不是稳定版。APK 在 Releases（标着 Pre-release），自己构建见 [构建](docs/DEVELOPING.md#构建)。下面的功能描述以仓库源码为准，可能比候选版 APK 新一点。

## 解决什么问题

官方安卓版只有一个包名、一份数据目录：装第二个版本会覆盖第一个，所有版本共用同一份存档。**槽**就是一套独立的数据目录，给每个版本分配不同的槽，进度才互不干扰；两个版本也可以共用同一个槽，这时存档会互相覆盖 —— 列表行和启动前都会提示。

## 怎么用

1. **自备游戏 APK。** 本仓库不包含游戏本体，官方 GitHub Release 只发桌面 / 服务器 jar，不提供 APK。用你已有的官方安装包、[MindustryX](https://github.com/TinyLake/MindustryX) 等社区构建，或 [GXFQE/MindustryAPK](https://github.com/GXFQE/MindustryAPK) 的预编译稳定版（按 release tag 编、用该仓库自己的证书签名，不是官方签名；请当普通 APK 导入，不要覆盖安装官方版）。魔改过的包不一定能加载。
2. **安装管理器。** 从 [Releases](https://github.com/GXFQE/mindustry-launcher-android/releases) 下载标着 Pre-release 的 APK，或自己构建。要求 Android 8.0（API 26）及以上。
3. **添加游戏。** 选「导入 APK」（复制一份到应用私有目录）或「添加包名」（扫描手机上已装的版本），分配一个槽，点该启动项即可开玩。「继续上次」回到上次用的启动项（版本 + 槽）。

在文件管理器或聊天里打开 `.msav` / `.msch` / 模组 zip 或 `.jar` / 整槽 zip / 游戏 APK / 补丁包，都会交给管理器处理。界面跟随系统语言（简体中文 / 英文），「设置 → 语言」可以覆盖；在「设置 → 翻译文件」导入 `.properties` 后，它优先于内置语言。

## 能做什么

- **版本与槽。** 扫描或导入游戏 APK，一个版本可绑多个槽，启动项可拖动排序，不常玩的槽可以归档；打开「游戏包去重」后，多个版本相同的文件只存一份。
- **存档 / 地图 / 蓝图。** 搜索、排序、预览、批量导入导出；删掉的东西先进中转站（可恢复的暂存区，普通条目默认 20 份、整槽 / 整版本各 3 份，可在设置里改），能放回去。逐槽自动备份按内容共用：3 个槽各 20 份备份，9.1 GB 数据只占 448 MB。整槽 zip 支持三种合并方式；分享包会剥掉账号、服务器记录、日志、崩溃报告等只对本人有用的文件。
- **模组与崩溃分析。** 批量启停模组、查看加载失败的原因；内置 `mods-health` 插件检查依赖、重名、黑名单、版本门槛与内容冲突。崩溃分析在证据足够时点名最可能的模组，证据不足时明确说「认不出」；报告可带结论导出，也能先脱敏。
- **内置插件。** `mapstats`（地图资源统计，可导出 JSON / JSONL）、`mods-health`、`usagestats`（游玩时长）随本体发放，可停用；其它插件以 APK 安装，能往多数页面加行 / 卡片 / 动作、读取槽 / 内容 / 设置 / 日志，并按 `plugin.json` 里的地址自更新（按 sha256 比较）。插件崩了会重试 / 回滚 / 隔离，不会拖死管理器。
- **游戏补丁。** 补丁包按基座 APK 的 sha256 精确匹配，启动时注入；普通补丁替换类或素材，整端补丁（`role: "game"`）还会替换 native 并独占该启动项。原 APK 不动。
- **另外还有。** 导入时验签名（只记日志 / 先问 / 拒绝三档，内置官方与 MindustryX 的受信任证书）、存储占用分项、日志导出（原样或脱敏）、主题与屏幕方向、应用内自更新，以及应用内的词表。

> 延伸阅读：
>
> - 与同期其它启动器的源码级对照（数据截至 2026-11-11）→ [FEATURE.md](FEATURE.md)
> - 插件契约 → [docs/PLUGIN-API.md](docs/PLUGIN-API.md)
> - 其余文档（构建、设计、术语）入口 → [docs/README.md](docs/README.md)
> - 提 PR / 翻译 / 插件的规则 → [CONTRIBUTING.zh.md](CONTRIBUTING.zh.md)（[English](CONTRIBUTING.md)）

## 边界

还没做：插件商店，以及插件读取运行中的游戏进程内数据（计算好的统计已经能显示在宿主页面，例如游玩时长）。不打算做：应用内下载地图 / 蓝图 / 模组 / 论坛内容、内置补丁生成器、内置文件管理器、插件沙箱，以及上架 Google Play（把别的 APK 当插件加载不符合其政策）。插件与管理器同进程，只装信得过的。

## 致谢

基于 [Mindustry](https://github.com/Anuken/Mindustry)（GPL-3.0）、[arc](https://github.com/Anuken/Arc) 与 [libGDX](https://libgdx.com/)（Apache-2.0）、[Material Design Icons](https://github.com/google/material-design-icons)（Apache-2.0）、[MindustryX](https://github.com/TinyLake/MindustryX)（GPL-3.0，是受支持的构建，也用作行为对照，未打包其代码）。`Hjson.java` 是 arc `Jval` 的手工移植（Apache-2.0，只取 HJSON 读取分支与 plain 写出）；由游戏数据生成的表（`BlockTable` / `ClassRotateTable` / `MschConfigTable`）遵循 Mindustry 的许可，生成器与生成时的版本记在源码注释里。

管理器 APK 本身不打包游戏本体：游戏 APK 由用户自备，或来自 [GXFQE/MindustryAPK](https://github.com/GXFQE/MindustryAPK)（以 GPL-3.0 分发编译产物）。外部参考的收录规则与沿革见 [docs/REFERENCES.md](docs/REFERENCES.md)。

---

以 [GPL-3.0](LICENSE) 发布。Copyright (C) 2026 GXFQE。
