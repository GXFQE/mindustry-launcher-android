# 文档总览

仓库文档的**唯一入口**。先按"你是谁"挑一条路，再看下面的地图。

## 从哪里开始

| 你是 | 从这里开始 |
|---|---|
| 使用者（只想用启动器） | [`README.zh.md`](../README.zh.md) / [`README.md`](../README.md)：是什么、怎么用、能做什么、不做什么 |
| 想改代码 / 提 PR | [`CONTRIBUTING.zh.md`](../CONTRIBUTING.zh.md) → [`FLOWS.md`](../FLOWS.md)（怎么动手）→ [`DEVELOPING.md`](DEVELOPING.md)（构建与约定） |
| 想懂某个机制为什么这样 | [`docs/plans/`](plans/)（设计与可行性）→ [`docs/flows/`](flows/)（实现与验收记录） |
| 准备发版 | [`RELEASING.md`](RELEASING.md)：版本号、清单、发布说明写法 |
| 写 / 改界面文案 | [`DEVELOPING.md`](DEVELOPING.md) 的「文案取值」+ [`glossary.md`](glossary.md)：一个概念只许一种叫法 |
| 遇到不认识的词 | [`glossary.md`](glossary.md) |

## 文档地图

| 文件 / 目录 | 写什么 | 状态 |
|---|---|---|
| [`DEVELOPING.md`](DEVELOPING.md) | 构建链、`dev_*` 直通口、文案取值、国际化门禁、模块边界、仓库布局、证据存放策略 | 现行 |
| [`conventions.md`](conventions.md) | 写作与格式约定：一段一行不手动折行、文档只写现状、单一入口、术语唯一、拆片判据 | 现行 |
| [`RELEASING.md`](RELEASING.md) | 版本号规则、发版前清单、发布说明写法规矩 | 现行 |
| [`PLUGIN-API.md`](PLUGIN-API.md)（门户）+ [`plugin-api/`](plugin-api/)（9 个分片） | 插件接口契约：接口版本、`plugin.json`、三种落点、逐版记录 | 现行 |
| [`glossary.md`](glossary.md) | 术语表：用户可见词 / 内部词 / 缩写 | 现行 |
| [`REFERENCES.md`](REFERENCES.md) | 外部参考的收录标准、与 Credits 的分工、加新条目的判据（不列清单） | 现行 |
| [`flows/`](flows/) + [`FLOWS.md`](../FLOWS.md) | **怎么动手**：一个功能一片（F 编号），改动面 → 步骤 → 验收 → 坑 | 现行（索引在仓库根） |
| [`backlog/`](backlog/) + [`BACKLOG.md`](../BACKLOG.md) | 功能池：是什么 / 为什么 / 已核实了什么 | 现行（索引在仓库根） |
| [`plans/`](plans/) | 设计与可行性：已定未做、实验记录、路线选择 | 每篇首行标 `状态：`（`已实现（→ docs/flows/）` / `进行中` / `设计稿` / `研究稿` / `待做`）；不再动的移进 [`plans/archive/`](plans/archive/) |
| [`crash-corpus/`](crash-corpus/) | 崩溃日志语料（已脱敏）：异常签名、ART 措辞、真机报告 | 只增不改 |
| [`history/`](history/) | 早期的实现与真机验证记录 | **停更**：停在 F21，此后看 `flows/` |

## 维护约定

1. **单一入口**：新增 / 移动 / 删除 `docs/` 下的文档，必须同时改本页 —— 没有登记的文档等于不存在。前三段（登记 / 链接 / `plans/` 状态）由 `tools/check-docs.py` 在构建里核，不用靠自觉。
2. **写现状，不写流水**：轮次过程与判据写本机 `.dsh/memory/next/NN`；文档里只留结论和一个指针（F 编号 / `REF §n`）。
3. **四类分区，按用途不按时间**：规范（`docs/` 根，单篇 ≤30 KB，超了就拆）· 怎么动手（`flows/`，一个 F 一片）· 设计研究（`plans/`，首行标 `状态：已实现（→ docs/flows/）/ 进行中 / 设计稿 / 研究稿 / 待做`，写完不再动的移进 `plans/archive/`）· 语料历史（`crash-corpus/` 只增；`history/` 停更）。
4. **术语唯一**：一个概念只有一种叫法，以 [`glossary.md`](glossary.md) 为准；界面上的词表（`glossary_*` 字符串）是它的精简版，改词两处一起改。

## 仓库根的几个入口文件

| 文件 | 写什么 |
|---|---|
| [`README.md`](../README.md) / [`README.zh.md`](../README.zh.md) | 给使用者：是什么、怎么用、能做什么、边界 |
| [`CONTRIBUTING.md`](../CONTRIBUTING.md) / [`CONTRIBUTING.zh.md`](../CONTRIBUTING.zh.md) | 提 PR / 翻译 / 插件的规则 |
| [`FLOWS.md`](../FLOWS.md) | 「怎么动手」的索引（正文在 `docs/flows/`） |
| [`BACKLOG.md`](../BACKLOG.md) | 功能池的索引（正文在 `docs/backlog/`） |
| [`FEATURE.md`](../FEATURE.md) | 与同期其他安卓启动器的横向对照（判据是源码） |
