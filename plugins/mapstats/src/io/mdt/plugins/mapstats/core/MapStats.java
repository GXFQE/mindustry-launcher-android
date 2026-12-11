package io.mdt.plugins.mapstats.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 地图「资源统计」的**纯 Java 核心**（F21，第 83 轮）：算出一张地图里
 * **地矿 / 墙矿 / 可采地板 / 加成地板**各占多少格，并把"被拆不掉的墙压住的格子"从"拿得到"里剔出去。
 *
 * <h3>判据链（每一环都有实测，见 REF §61 / §95）</h3>
 * <pre>
 *   ① 瓦片      MsavTiles（F10 已有，386/386 逐格与游戏一致）
 *   ② 定义表    「有效内容定义表」= 原版表 ⨁ 模组 content JSON ⨁ 地图自带数据补丁
 *   ③ 计数      按 content id **预计算标志** + int[] 计数（循环里不许出现字符串/HashMap：
 *                实测朴素写法 15.31 ms/张，这样写 1.64 ms/张，见 §61.5）
 *   ④ 遮挡      露天 / 可拆（计入）/ **永久（排除）** / 未知   ← **地矿 / 地板**用这一套
 *   ⑤ 译名      该槽版本 APK 的 bundle（UTF-8）；矿照 OreBlock 口径 = 物品名
 * </pre>
 *
 * <h3>★ 什么叫「永久遮挡」（这一条是用户当场纠正过的口径）</h3>
 * 墙**拆不掉** ⇒ 下面的矿**永久拿不到**，必须排除；建筑与**可拆**道具能拆 ⇒ 计入。
 * <pre>
 *   永久遮挡 = 方块层不是 air，且 synthetic/destructible/breakable/alwaysReplace/unitMoveBreakable **全 0**
 *   露天     = 方块层是 air（或该 id 就是 air）
 *   可拆遮挡 = 上面五个标志里**有任意一个**
 * </pre>
 * 旁证（读游戏字节码）：`Drill.canMine(Tile)` 第一句就是 `if(tile.block().isStatic()) return false`；
 * `Tile.drop()` 在墙下**仍返回矿的物品**（物品在、拿不到）⇒ "有矿但采不到"必须自己剔。
 * ⚠️ 编辑器里能删墙，但那是**改地图**，不算"游戏内可得资源"。
 *
 * <h3>★★ 墙矿（2026-10-16 用户定口径 + 2026-10-16 对齐游戏字节码）</h3>
 * 判据**照抄游戏** `mindustry.world.Tile#wallDrop()`（v160.4 字节码逐字核过，
 * 墙钻一族 `BeamDrill` 数矿读的就是它）：
 * <pre>
 *   if(block.solid){
 *       if(block.itemDrop != null)                       return block.itemDrop;   // ① 方块自己就是墙矿
 *       else if(overlay.wallOre &amp;&amp; !block.synthetic())   return overlay.itemDrop; // ② 矿层那支墙矿
 *       else                                             return null;             // ③ 都不是
 *   }
 *   return null;
 * </pre>
 * 落成我们的四条（**一格只算一次**、`①压②`）：
 * <ol>
 *   <li><b>方块自带掉落</b>（`solid` + `itemDrop` 非空 + 不是矿）⇒ 墙矿，
 *       行名用**方块自己的名字**（`graphitic-wall` ⇒「石墨墙」；模组注册的同类方块一样接得住）；</li>
 *   <li><b>矿层 `wallOre`</b> 且方块**实心、不是 synthetic** ⇒ 墙矿，
 *       行名照 `OreBlock` 口径 = 掉落物名 + 「（墙）」；</li>
 *   <li>矿层 `wallOre` 但方块是 air / 建筑 / 玩家墙（synthetic）/ 认不出 ⇒ 按**地矿**算
 *       —— 这就是用户 2026-10-16 说的「墙矿放在非墙体上会被视为地矿（反过来不行）」；</li>
 *   <li>同一格两条都命中（矿层 `ore-wall-x` + 方块层 `graphitic-wall`）⇒ **按底下的墙算**
 *       —— 游戏 `wallDrop()` 里 `block.itemDrop` **优先**（①压②），我们跟着走；
 *       而上面那层墙矿记为**"按底下的墙算"（{@link Row#priority}）**：
 *       ★★ 2026-10-16 用户：「如果墙矿位置下面的墙本身属于类似石墨墙的这种墙，
 *       **按底下的墙计**（上面的墙矿视为遮挡）」。
 *       🔴 同一天用户又纠正了措辞：**这是优先级问题，不是"被墙压住"** ⇒
 *       界面 / 报告 / 文档里**不许**写成「压在…底下 / 被墙盖住 / 遮挡」，只说**"按底下的墙算"**。
 *       ⚠️ 这与 {@link #wallHost} 那条"一格只算一次"不冲突：**每层各算一次**，
 *       而且两处的**含义不同**（方块层 = 那格的资源；矿层 = 这一格的矿按优先级让给了底下那面墙）。</li>
 * </ol>
 *
 * <p><b>墙矿「拿不拿得到」</b>（这一支**不用**上面的露天/可拆/永久，那套是说"矿被什么压着"的）：
 * <pre>
 *   能挖     = 上下左右有一个空位（摆得下墙钻）**或**宿主方块自己**可拆**（拆掉就成了假墙矿 ⇒ 地钻能采）
 *   被墙遮挡 = 四邻全是墙 / 出界，且宿主拆不掉
 * </pre>
 * ⚠️ **越界算"有墙"**（用户 2026-10-16 明确：「越界肯定算有墙啊」）—— 地图外没有空位可摆机器。
 * ★ 方块层那支（石墨墙）**不**进"挡住资源的方块"名单：它自己就是那格的资源，不是障碍物。
 *
 * <h3>★★ 优先级链：**方块 &gt; 矿层 &gt; 地板**（游戏 `Tile.wallDrop()` / `Tile.drop()` 的两段字节码，2026-10-16）</h3>
 * 一格只有**一种**东西能被钻头采到，游戏的两段字节码把顺序写死了：
 * <pre>
 *   wallDrop():  if(block.solid &amp;&amp; block.itemDrop != null) return block.itemDrop;   // ① 方块
 *                else if(overlay.wallOre &amp;&amp; !block.synthetic) return overlay.itemDrop; // ② 矿层（墙矿）
 *   drop():      if(overlay != air &amp;&amp; overlay.itemDrop != null) return overlay.itemDrop; // ② 矿层
 *                else                                          return floor.itemDrop;   // ③ 地板
 * </pre>
 * ⇒ 两条**同族**的"优先级"（都记进 {@link Row#priority}，都只说"按谁算"，**不**说"被压住"）：
 * <ol>
 *   <li><b>方块 &gt; 矿层</b>：方块层自己就是墙矿 ⇒ 按底下的墙算（矿层那行多记一格）；</li>
 *   <li><b>矿层 &gt; 地板</b>：可采地板上面有矿 ⇒ **按上面的矿算**（地板那行多记一格，
 *       用户 2026-10-16：「可采地板上面有地矿按照地矿计算」「这个也算做优先级问题」）。
 *       ⚠️ 加成地板**不受影响**：属性（含水/含油/高温…）是泵一类读**地板**，与钻头采什么无关。</li>
 * </ol>
 *
 * <h3>★★ 可建造（一般建筑）的格数（2026-10-17 用户点单）</h3>
 * 用户原话：「**再加一个可建造建筑的格数**（这里建筑按照一般建筑计算，即不能放在墙体 / 部分液体上，
 * 地图原有的建筑可拆掉）」。判据照游戏 `mindustry.world.Build#validPlaceIgnoreUnits`
 * （160.4 / 160.7 字节码逐句核过），逐格两条：
 * <pre>
 *   地板   !floor.isDeep()（深液体：单位会沉） && floor.placeableOn
 *   方块   air || block.synthetic()（= 游戏 hasBuilding()，即"这是座建筑"、能拆）
 *              || block.alwaysReplace（石头一类：游戏允许直接压上去）
 * </pre>
 * ⇒ 结果分六桶（空地 / 拆掉后能建 / 墙 / 深液体 / 地板不让建 / 认不出），见 {@link Buildable}；
 * **六个桶加起来 == 总格数**（自检有元断言）。⚠️ 浅水**能**建（水泵就摆水里），别把 `liquidDrop`
 * 当"液体上不能建"的判据 —— 只有 `drownTime > 0` 的深液体才挡。
 *
 * <h3>为什么这些表要 PC 侧导、不能端上现推</h3>
 * `type:` 没写的字段取的是**类默认值**（不是 false），而"裸 new 一个类拿默认值"需要
 * 游戏运行时环境：实测裸 new 时名字必须唯一（否则 content 注册表报
 * `Two content objects defined with the same name`，13/25 个类拿不到值）。
 * ⇒ 原版表与"类默认值表"都由 PC 侧的 `_lab/msav/f21/GenTable.java` 生成、嵌进
 * {@link MapStatsTable}（zlib + Base64 的文本表）。VE 的松树（`type: StaticTree, breakable: true`
 * **能拆**）与原版 `pine`（同一个类、四个标志全 0、**不能拆**）就是这条的试金石。
 *
 * <h3>本类刻意不碰 Android</h3>
 * 连 JSON 都是自带的极小读取器（见 {@link Json}），这样它能在 PC 上单独编译，
 * 拿 460 个语料与 F21 的既有产物逐格对照（`_lab/msav/f21/StatsCheck.java`；
 * 2026-10-16 的逐情况审计台 = `_lab/msav/f21/audit-20261016/`）。
 *
 * 🔴 本类**只读**：不 mkdirs、不落盘、不改任何东西。
 */
public final class MapStats {

    /** 定义表的来源（技术细节层显示用） */
    public static final String SRC_VANILLA = "原版";
    public static final String SRC_MOD = "模组";
    public static final String SRC_PATCH = "地图补丁";

    /**
     * 一行内容**从哪来**的稳定码（2026-10-17 加，导出用）。
     *
     * <p>🔴 为什么不能拿 {@link #SRC_VANILLA} 那几个常量当判据：它们是**文案值**
     * （`"原版"` / `"模组"` / `"地图补丁"`，还带 `模组（新）`/`模组（改）` 这种后缀）——
     * 门禁 `SRC-01` 明令不许把"值为文案的常量"当判断依据（文案一改判据就静默失效）。
     * ⇒ 判据用这里的枚举码，{@code source} 只留给人看。</p>
     */
    public static final int ORIGIN_VANILLA = 0;
    public static final int ORIGIN_MOD = 1;
    public static final int ORIGIN_PATCH = 2;
    /** 认不出（模组里用了我们没解析到的类型） */
    public static final int ORIGIN_UNKNOWN = 3;

    // ══ 一、一张定义表的行 ═══════════════════════════════════════════════════

    /**
     * 一个方块的内容定义（列与 `_lab/msav/f21/GenTable.java` 导出的 18 列一一对应）。
     * 🔴 列序**不能改**：改了就得重新生成 {@link MapStatsTable}。
     */
    public static final class Def {
        public String name = "";
        public boolean isFloor, isOverlay, isOre, isStatic, synthetic, solid, wallOre;
        public boolean playerUnmineable, breakable, destructible, alwaysReplace, unitMoveBreakable;
        /**
         * ★ 地板**单位会沉下去**（游戏 `Floor.isDeep()` = `drownTime > 0`）⇒ 一般建筑放不上去。
         *
         * <p>2026-10-17 为「可建造格数」加的一列。原版 6 种：`deep-water` / `deep-tainted-water` /
         * `tar` / `molten-slag` / `arkycite-floor` / `pooled-cryofluid`（浅水不算！浅水能建）。</p>
         */
        public boolean deep;

        /**
         * ★ 地板**允许在上面放东西**（游戏字段 `Block.placeableOn`）。原版只有 `space` / `empty`
         * 是 false（那两张图/空图专用）。
         *
         * 🔴 默认值必须是 **true**：表里没有这一列的老行 = "能放"。
         * 与 {@link #deep}（缺列时 false）**方向相反**，别照着 `on()` 的习惯想当然。
         */
        public boolean placeableOn = true;

        /**
         * 方块的**边长**（游戏 `Block.size`；1 = 单格）。★ 2026-10-17 为"模组星球的核心多大"加。
         *
         * <p>🔴 默认 **0 = 不知道**（JSON 没写这个字段算不出来）：模组方块的 size 也可能写在
         * 类/脚本里（VE 是 `extend(CoreBlock, …)` 之后 `b.size = 3`）⇒ 读不到就不猜 ——
         * 用户 2026-10-17：「**不用非要兼容 VE 那个破问题了（毕竟代码模组是什么都能搞出来）**」。</p>
         */
        public int size;

        /**
         * ★ 这是**核心**，而且**必须放在核心区里**才成立（游戏 `CoreBlock.requiresCoreZone`）。
         *
         * <p>用户 2026-10-17：「**如果该核心不限制必须放在核心区上也要忽略**」—— `requiresCoreZone=false`
         * 的核心随便摆，不该拿它来算"核心区里能摆几个"。**只采信 JSON 自己写的值**，
         * 不按"type 有没有先被读到"分岔（那会因 JSON 书写顺序而变）。</p>
         */
        public boolean coreZoneOnly;

        /** 这行是**核心方块**：只认 JSON 里 `type` 写明 CoreBlock 的（看不见定义的一律不猜） */
        public boolean isCore;

        /**
         * 这条内容在**哪些星球页**出现（游戏 UnlockableContent.shownPlanets，JSON 里就是
         * "shownPlanets": ["cyclant","phoon"]；逗号包住便于 contains）。
         * **空 = 所有星球都有**（游戏 isOnPlanet 的判据，javap -c 核过）。
         */
        public String shownPlanets = "";
        public String itemDrop = "", liquidDrop = "", attributes = "";
        public float speed = 1f, damage = 0f;
        /** 这行从哪来（{@link #SRC_VANILLA} 等；技术细节层显示） */
        public String source = SRC_VANILLA;
        /** 这行从哪来（**判据用这个码**，见 {@link MapStats#ORIGIN_VANILLA} —— 别拿上面那句文案当判据） */
        public int origin = ORIGIN_VANILLA;
        /**
         * 这行的**模组内容前缀**（原版行为空）。
         *
         * 🔴 为什么要留着它：模组 JSON 里写的内容引用是**短名**（VE 的矿写 `itemDrop: aluminium`），
         *   而游戏解析引用时是**先试 `<模组名>-<名字>`、再试原样**
         *   （`ContentParser$2` 字节码：`prefix = currentMod.name + "-"` → `getByName(type, prefix+name)`
         *   → 查不到才 `getByName(type, name)`）。⇒ 显示名字时必须照同一条顺序来，
         *   否则模组的物品译文（`item.ve-aluminium.name = 铝`）永远用不上（实测 28/43 个模组矿中招）。
         */
        public String prefix = "";

        /**
         * 名字**直接写在内容 JSON 里**（`"localizedName": "石英"`）—— 优先级**高于** bundle。
         *
         * 🔴 为什么必须有它（用户 2026-10-04 指出"有些游戏里有翻译的"）：
         *   有的模组**根本不带 `bundles/`**，而是把中文写在每个内容文件里
         *   （实测 `frost-industry-mod.zip`：整包没有 `.properties`，
         *   但 `content/items/quartz.hjson` 里是 `{"name":"quartz","localizedName":"石英",…}`）
         *   ⇒ 只认 bundle 的话，这些名字全是 `Quartz` 这种可读化形式。
         *   游戏侧：`ContentParser` 解析 JSON 时把它赋给 `UnlockableContent.localizedName`
         *   （构造器先按 bundle 取名，JSON 再覆盖；v160.4 字节码已核）。
         */
        public String localizedName = "";

        /**
         * 内容 JSON 里**原样写的 `name:`**（`{"name": "Miasma", …}`）—— 游戏拿它当显示名。
         *
         * 🔴 为什么必须单独记：游戏解析内容时会把 JSON 的 `name` **注入 bundle**
         *   （`ContentParser.readBundle`：`block.&lt;模组&gt;-&lt;文件名&gt;.name` = 这个值，
         *   顺手 `cont.localizedName = …`）⇒ 游戏里显示的是 `Miasma`，
         *   而模组的 `bundle.properties` 里**没有这个键**。只查 bundle 就会把内部名可读化成
         *   「Exoprosopa Miasma Pool」（实测 exoprosopa 的 4 种环境地板全中招）。
         */
        public String jsonName = "";

        /**
         * 这个方块**能不能清掉** —— 决定它挡住的资源算不算"永久拿不到"。
         * 判据 = 五个标志里**有任意一个**为真（见类注释；与 F21 产物 `f21-occlusion-*.txt` 同一口径）。
         */
        public boolean removable() {
            return synthetic || destructible || breakable || alwaysReplace || unitMoveBreakable;
        }

        public boolean isAir() {
            return "air".equals(name);
        }

        /**
         * 是不是"**加成**地板"（给玩家东西的地板）。
         *
         * <p>判据 = 至少一项**收益**：① **`liquidDrop` 非空**（上面能上泵抽液体 —— 泵读的是**地板**）② 某个属性值
         * **&gt; 0**（水 / 油 / 热 / 孢子 / 蒸汽 / 光 / 沙）③ 移速 **&gt; 1**（加速地板，原版没有，模组可能有）
         * ④ 伤害 **&lt; 0**（回血地板）。</p>
         *
         * <p>🔴 2026-10-17 用户两句话定下这一条：先「**我们只统计加成地板，不要统计减成地板**」，
         * 我按"有属性 / 移速≠1 / 伤害≠0"砍掉一批，用户立刻纠正「**这不对吧，液体可以用泵抽啊**」——
         * 深水 / 水（`shallow-water`）/ 浅滩 / 石油 / 冷冻液 / 芳油虽然**让单位变慢**，但它们是
         * **能抽的液体地板**（`liquidDrop` = 水 / 油 / 冷冻液 / 矿渣 / 芳油），收益是真的 ⇒ **必须算加成**。</p>
         *
         * <p>现在真正被排除的只有**属性全为负、又没有液体可抽**的石头：玄武岩 `water=-0.25`、
         * 红石 / 黄石 / 碳石 / 铁石 / 铁陨石坑 / 高密红石 / 风化岩 / 流纹岩 / 粗糙流纹岩 / 流纹岩坑 / 焦土
         * （`water=-1.0` 这类）—— 它们既不产东西、又挂着负属性，才是"减成"。</p>
         *
         * <p>⚠️ **两样都有的仍算加成**：盐碱地 `water=-0.3;oil=0.3;`、热岩 `heat=0.5;water=-0.5;`、
         * 熔渣 `heat=0.85` —— 判据是"**有没有收益**"，不是"负值数量"。</p>
         */
        public boolean bonus() {
            return !liquidDrop.isEmpty() || speed > 1f || damage < 0f || hasPositiveAttr();
        }

        /** 属性串（`water=-0.3;oil=0.3;`）里有没有**正值** */
        private boolean hasPositiveAttr() {
            if (attributes == null || attributes.isEmpty()) return false;
            for (String kv : attributes.split(";")) {
                int eq = kv.indexOf('=');
                if (eq <= 0) continue;
                try {
                    if (Float.parseFloat(kv.substring(eq + 1).trim()) > 0f) return true;
                } catch (NumberFormatException ignored) {
                    // 认不出的值当 0 处理（不因此把地板算成加成）
                }
            }
            return false;
        }

        Def copy() {
            Def d = new Def();
            d.name = name;
            d.isFloor = isFloor;
            d.isOverlay = isOverlay;
            d.isOre = isOre;
            d.isStatic = isStatic;
            d.synthetic = synthetic;
            d.solid = solid;
            d.wallOre = wallOre;
            d.playerUnmineable = playerUnmineable;
            d.breakable = breakable;
            d.destructible = destructible;
            d.alwaysReplace = alwaysReplace;
            d.unitMoveBreakable = unitMoveBreakable;
            d.placeableOn = placeableOn;
            d.deep = deep;
            d.itemDrop = itemDrop;
            d.liquidDrop = liquidDrop;
            d.attributes = attributes;
            d.speed = speed;
            d.damage = damage;
            d.source = source;
            d.origin = origin;
            d.prefix = prefix;
            d.localizedName = localizedName;
            return d;
        }

        /** 18 列 + 2026-10-17 加的两列（name 在 c[0]）—— 与表文件**逐字对应**，自检拿它做往返 */
        static Def of(String[] c) {
            Def d = new Def();
            d.name = c[0];
            d.isFloor = on(c, 1);
            d.isOverlay = on(c, 2);
            d.isOre = on(c, 3);
            d.isStatic = on(c, 4);
            d.synthetic = on(c, 5);
            d.solid = on(c, 6);
            d.wallOre = on(c, 7);
            d.itemDrop = col(c, 8);
            d.playerUnmineable = on(c, 9);
            d.speed = f(col(c, 10), 1f);
            d.damage = f(col(c, 11), 0f);
            d.liquidDrop = col(c, 12);
            d.attributes = col(c, 13);
            d.breakable = on(c, 14);
            d.destructible = on(c, 15);
            d.alwaysReplace = on(c, 16);
            d.unitMoveBreakable = on(c, 17);
            // ⚠️ 这两列是后加的：老表（18 列）读进来时 placeableOn 必须落 **true**（能放），
            //    deep 落 false —— 与字段声明的默认值一致
            d.placeableOn = c.length > 18 ? on(c, 18) : true;
            d.deep = on(c, 19);
            return d;
        }

        String[] cols() {
            return new String[]{name, b(isFloor), b(isOverlay), b(isOre), b(isStatic), b(synthetic),
                    b(solid), b(wallOre), itemDrop, b(playerUnmineable), String.valueOf(speed),
                    String.valueOf(damage), liquidDrop, attributes, b(breakable), b(destructible),
                    b(alwaysReplace), b(unitMoveBreakable), b(placeableOn), b(deep), source};
        }

        private static boolean on(String[] c, int i) {
            return i < c.length && "1".equals(c[i]);
        }

        private static String col(String[] c, int i) {
            return i < c.length ? c[i] : "";
        }

        private static String b(boolean v) {
            return v ? "1" : "0";
        }

        private static float f(String s, float def) {
            try {
                return Float.parseFloat(s.trim());
            } catch (Throwable t) {
                return def;
            }
        }
    }

    /** 一张「有效内容定义表」：名字 → 定义 */
    public static final class Table {
        final Map<String, Def> byName = new HashMap<>();

        /**
         * 有效内容表行数（声明里的 `content.rows`）。
         *
         * <p>★ 插件侧加的唯一一处**公开口子**：宿主里是包内字段 `byName`，而插件页在别的包里。
         * 语义与宿主 {@code StatsExporter.metaOf} 读 `table.byName.size()` 逐字一致。</p>
         */
        public int rowCount() {
            return byName.size();
        }
        /**
         * **物品**的名字（来自模组的 `content/items/**`）—— 键 = 注册名，值 = JSON 里写的中文名。
         *
         * ★ 为什么不建行：地图的 content 区只列**方块**，物品只用来给矿/掉落物取名字。
         * ★ 同一件物品会记**两个键**（`name:` 里写的那个、以及 `<模组前缀>-<文件名>`）——
         *   模组把名字写死在 JSON 里时，游戏注册的是哪个名字我们**不猜**，两个都认。
         */
        public final Map<String, String> itemNames = new LinkedHashMap<>();
        /** 从内容 JSON 里读到几个"自带名字"（块 + 物品）—— 技术细节层用 */
        public int jsonNames;
        /**
         * 这张表是怎么拼出来的（**技术细节层显示给用户看的「依据」**）。
         *
         * ⚠️ 存的是 {@link Note}（**码 + 数字**），不是拼好的句子 —— 理由见 {@link Note}。
         */
        public final List<Note> notes = new ArrayList<>();

        public int size() {
            return byName.size();
        }

        public Def row(String name) {
            return name == null ? null : byName.get(name);
        }

        public void put(Def d) {
            byName.put(d.name, d);
        }

        /** 用**另一个名字**也指向同一行（模组把 `name:` 写死在 JSON 里时两种写法都可能出现） */
        public void alias(String name, Def d) {
            if (name == null || name.isEmpty() || byName.containsKey(name)) return;
            byName.put(name, d);
        }

        /** 记一条物品名（供矿/掉落物取名字用） */
        void putItem(String name, String localized) {
            if (name == null || name.isEmpty() || localized == null || localized.isEmpty()) return;
            itemNames.put(name, localized);
        }
    }

    /** 原版表（进程内只解一次；⚠️ 调用方要改表请先 {@link #copyOf}，别动这份） */
    private static Table VANILLA;

    /** 方块类默认值表（模组 content JSON 里没写的字段取它） */
    private static Map<String, Def> TYPES;

    public static synchronized Table vanilla() {
        if (VANILLA == null) {
            Table t = new Table();
            loadRows(t, MapStatsTable.VANILLA_B64, SRC_VANILLA);
            t.notes.add(new Note(Note.VANILLA_TABLE, t.size()));
            VANILLA = t;
        }
        return VANILLA;
    }

    /** 深拷贝一份（补丁/模组都会**改行**，绝不能改到上面那份共享的原版表） */
    public static Table copyOf(Table base) {
        Table t = new Table();
        for (Map.Entry<String, Def> e : base.byName.entrySet()) t.byName.put(e.getKey(), e.getValue().copy());
        t.itemNames.putAll(base.itemNames);
        t.jsonNames = base.jsonNames;
        t.notes.addAll(base.notes);
        return t;
    }

    private static synchronized Map<String, Def> types() {
        if (TYPES == null) {
            Table t = new Table();
            loadRows(t, MapStatsTable.TYPES_B64, SRC_VANILLA);
            TYPES = t.byName;
        }
        return TYPES;
    }

    private static void loadRows(Table t, String b64, String source) {
        for (String line : inflate(b64).split("\n")) {
            if (line.isEmpty() || line.charAt(0) == '#') continue;
            String[] c = line.split("\t", -1);
            if (c.length < 18) continue;
            Def d = Def.of(c);
            d.source = source;
            d.origin = ORIGIN_VANILLA;
            t.byName.put(d.name, d);
        }
    }

    /** 解 Base64(zlib(UTF-8 文本)) —— 生成侧用 `Deflater` 默认格式，这边 `InflaterInputStream` 对得上 */
    static String inflate(String b64) {
        try {
            byte[] raw = Base64.getDecoder().decode(b64);
            InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(raw));
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, raw.length * 6));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }

    // ══ 二、译名（名字从哪来） ═══════════════════════════════════════════════

    /**
     * 「技术细节」里那几句**依据**（{@link Table#notes} 的元素）。
     *
     * <h3>为什么只存「码 + 数字」，不存拼好的句子</h3>
     * <pre>
     *   ① 这些句子会**原样出现在给用户看的「技术细节」里**，必须跟着界面语言走
     *      （2026-10-04 用户报的"还有没翻译的"就是它们）；
     *   ② 而本类**刻意不碰 Android**（PC 可编、可喂断言）⇒ 不能 getString；
     *   ③ 🔴 更不能在**构建表的时候**就把句子拼好存进去：原版表是 {@link #VANILLA}
     *      **静态缓存**的 ⇒ 句子会被"第一次用到的那门语言"钉死，用户切语言后还是旧语言。
     * </pre>
     * ⇒ 分工：**本类只回答"哪一句 + 数字"，句子在 `MapDetailActivity` 里按界面语言取。**
     */
    public static final class Note {
        /** 原版方块表 N 条 */
        public static final int VANILLA_TABLE = 1;
        /** 地图自带补丁：M 条、改了 N 处（`n` = 应用数，`n2` = 条目数） */
        public static final int PATCH_CHANGED = 2;
        /** 名字写在内容文件里的有 N 条（这些模组不带译文文件） */
        public static final int JSON_NAMES = 3;
        /** 模组里有 N 处内容用了我们认不出的类型（只算进「认不出」那一桶） */
        public static final int UNKNOWN_TYPE = 4;

        public final int code;
        /** 主数字 */
        public final int n;
        /** 第二个数字（目前只有 {@link #PATCH_CHANGED} 用；不用时为 0） */
        public final int n2;

        public Note(int code, int n) {
            this(code, n, 0);
        }

        public Note(int code, int n, int n2) {
            this.code = code;
            this.n = n;
            this.n2 = n2;
        }
    }

    /** 名字来源。做成接口是为了：**核心保持纯 Java**（PC 可编、可单独喂断言），
     * 而"从哪个 APK 读 bundle、读哪一门语言的 bundle、属性词用哪几个字"留在外面
     * （{@link BundleNames} 是产品侧实现；PC 验收台与自检有自己的精简实现）。
     */
    public interface Names {
        String block(String internal);

        String item(String internal);

        /**
         * 矿墙的**整名**（`base` = 已经解析好的矿名）。
         *
         * ★ 为什么要收 `base` 而不是只给一个"后缀"（2026-10-04 改）：
         *   原来是 `label = base + wallSuffix()`，而中文的 `wallore` 是「（墙）」——
         *   中文能直接拼，**英文不行**（英文要 `Thorium (wall)`，那个前导空格
         *   一旦写进资源就会被 aapt2 剥掉 ⇒ 变成 `Thorium(wall)`）。
         *   ⇒ 与工程里那条硬规矩一致：**整句 + `%1$s`，不拼前缀/尾巴**。
         */
        String wallName(String base);

        /** 属性词（`water` → 「含水」）；认不出就返回原键 */
        String attr(String key);

        /**
         * **液体**的显示名（`water` → 「水」/“Water”）—— 加成地板那行「可抽 X」用它。
         *
         * <p>⚠️ 与 {@link #attr} 分开：属性是"这块地板的属性"，液体是"上泵能抽到什么"，
         * 两回事（热岩 `heat=0.5` 有属性但没有液体可抽；深水没有属性但能抽水）。
         * 取不到就返回空串，调用方退回内部名。</p>
         */
        String liquid(String internal);
    }

    /** 没有译名时的兜底：内部名 → 可读（`dark-metal` → `Dark Metal`） */
    public static String pretty(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String p : s.split("-")) {
            if (p.isEmpty()) continue;
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1)).append(' ');
        }
        return sb.toString().trim();
    }

    // ══ 三、模组 content JSON（有 type ⇒ 新内容；无 type ⇒ 覆盖同一行） ═════════

    /** 一个模组包（zip/jar 或目录形态） */
    public static final class Pack {
        /** zip/jar 形态的包；目录形态时为 null */
        public File pkg;
        /** 目录形态的根（已下潜一层） */
        public File dir;
        /** zip 形态的根前缀（已下潜一层，`""` 或 `"X/"`） */
        public String rootPrefix = "";
        /**
         * 内容前缀 = **游戏注册用的那个名字**（`mindustry/mod/Mods.java:1253`：
         * `meta.name.toLowerCase(Locale.ROOT).replace(" ", "-")`，再经
         * `ContentLoader.transformName()` 拼成 `&lt;前缀&gt;-&lt;文件名&gt;`）。
         *
         * 🔴 **这里踩过一次**（第 111 轮）：原来照"原样的 name"当前缀，
         *   于是 meta 里 `name: BpCase` 的模组被我们叫 `BpCase-wall2`，而游戏注册的是
         *   `bpcase-wall2` ⇒ 查表（**大小写敏感的精确匹配**）落空 ⇒ 含该模组方块的蓝图
         *   被**误报"本槽没有"**（地图那条路则误报"认不出的格子"）。
         *   判据 = 真机对照实验：两个只差大小写的模组，全小写那个当时就是对的。
         */
        public String prefix = "";
        /** 小写化的内部名（与 {@link #prefix} 同值；保留是为了兼容覆盖查找那条老路） */
        public String internal = "";
        /**
         * meta 里**原样**的 name（可能带大写/空格）—— 只当**别名**用。
         *
         * ★ 为什么还要留它：确实有模组在**自己的 JSON 里**引用"显示名-文件名"那种写法
         *   （见 {@link #applyModContent} 里 frost-industry 那条注释）⇒ 两种写法都认，
         *   但**主名只认游戏那一个**，否则统计与去重都会跟游戏对不上。
         */
        public String alt = "";
        /** 显示名（技术细节层） */
        public String label = "";
        /**
         * 这个包带了**代码或脚本**（`classes.dex` / `java: true` / `scripts/`）。
         *
         * 🔴 为什么要记它：内容表**只读 `content/blocks/**` 的 JSON** ⇒ 一个把方块写在代码/脚本里、
         *   又没带方块 JSON 的模组，它的方块**我们根本看不见**。含这种方块的蓝图会被我们误报"缺件"
         *   （真机实例：`原版瘤液拓展` —— 0 个方块 JSON、方块全在 `scripts/**` + dex 里，
         *   它自带的 8 份蓝图里有 4 份被我们标成"本槽没有"，见 REF §77.5）。
         */
        public boolean hasCode;
        /** 这个包里出现过 `content/blocks/**` 的 JSON（方块至少有一部分我们看得见） */
        public boolean hasBlockJson;
        /**
         * 游戏说 `hidden` 的模组**不加载 Java 内容**（`mindustry/mod/Mods.java:838`
         * 「hidden mods can't load content」，那一遍直接 `continue`）⇒
         * 它的"看不见的方块"在游戏里**本来就不存在**，不能当误报来源（否则会把对的报法说成可能错）。
         */
        public boolean hidden;
        /**
         * `mod.hjson` 里写的 `dependencies`（原样；比对时按**内部名**大小写无关地看）。
         *
         * <p>只用来定"**谁先读**"—— 游戏按依赖顺序加载（`Mods.orderedMods()` →
         * `buildFiles()` 逐份 `PropertiesUtils.load`，后加载的覆盖先加载的），
         * 照文件名排序会让汉化包与本体同名键的胜负反掉（实测 exoprosopa 的
         * `liquid.exoprosopa-02b-04-miasma.name`：本体 `Miasma`、汉化包「瘴液」）。</p>
         */
        public final List<String> deps = new ArrayList<String>();
        /** 这个包的 bundle 里读到几条（0 = 它没带译文）—— 技术细节层用 */
        public int bundleKeys;
    }

    /**
     * 模组 bundle 的**两层**（见 {@link Bundles}）：`bundle_zh_CN.properties` → 语言层、
     * `bundle.properties` → 基础层，**目录名是 `bundles` 或 `*-bundles`**。
     *
     * ⚠️ 允许带一层包裹前缀（`蓝钢-欢迎您/bundles/…`、`TnmSpiroct-…/bundles/…` 都实测见过）。
     * 🔴 必须按 **UTF-8** 读（`Properties.load(InputStream)` 是 ISO-8859-1 ⇒ 全篇乱码）。
     */
    private static final String BUNDLE_BASE_FILE = "bundle.properties";

    /**
     * "想要哪门语言的译文"（游戏约定 = `"bundle" + Locale.toString()`，见 {@link Bundles}）。
     *
     * ★ 2026-10-04（P4）：原来是**写死的** `bundle_zh_CN.properties`
     *   ⇒ 界面切成英文之后矿物/物品/方块名**还是中文**（用户报的第一条）。
     *   改成跟著界面语言之后又出了第二条（用户报的"换中文不管用"）：
     *   启动器的应用内语言是 `zh`，而 `Locale.forLanguageTag("zh")` **没有地区** ⇒
     *   精确匹配 `bundle_zh.properties` **一个都不中**（游戏与模组发的是 `bundle_zh_CN.properties`）
     *   ⇒ 整层落空、掉回基础包（英文）。系统语言是 `zh_SG` 之类的同理。
     *   ⇒ 所以必须**按语言前缀兜底**，见 {@link #bundleRank}。
     */
    public static final class BundleLang {
        /** 精确标签（`zh_CN`；应用内语言往往只有 `zh` ⇒ 空地区） */
        public final String tag;
        /** 语言（`zh`）—— 精确匹配不中时按它兜底 */
        public final String lang;

        public BundleLang(String tag, String lang) {
            this.tag = tag == null ? "" : tag;
            this.lang = lang == null ? "" : lang;
        }
    }

    /**
     * `zh_CN` / `en` / `pt_BR` 这种后缀 ⇒ {@link BundleLang}。空串 = 不要语言包（只用基础层）。
     */
    public static BundleLang bundleLang(String suffix) {
        if (suffix == null || suffix.isEmpty()) return new BundleLang("", "");
        int u = suffix.indexOf('_');
        return new BundleLang(suffix, u > 0 ? suffix.substring(0, u) : suffix);
    }

    /**
     * 这个 zip 条目/文件名属于哪一层、匹配得多好（**分数越高越该用**）：
     * <pre>
     *   0  = 不是 bundle 文件
     *   2  = 基础包（bundle.properties）
     *   10 = 同语言的**某个地区**版本（bundle_zh_CN 之于 want=zh）← 兜底，避免掉回英文
     *   20 = 语言精确、地区没写（bundle_zh 之于 want=zh）或 want 本来就没地区
     *   30 = 语言 + 地区**都精确**（bundle_zh_CN 之于 want=zh_CN）
     * </pre>
     * ⚠️ 打分而不是"能匹配就用"：同一门语言可能同时存在 `bundle_zh_CN` 与 `bundle_zh_TW`，
     *   两份都读会**互相覆盖**（后读的赢）⇒ 必须只取分数最高的那一份。
     */
    static int bundleRank(String path, BundleLang want) {
        if (path == null || want == null || want.lang.isEmpty()) return 0;
        int slash = path.lastIndexOf('/');
        String file = (slash >= 0 ? path.substring(slash + 1) : path).toLowerCase(Locale.ROOT);
        if (file.equals(BUNDLE_BASE_FILE)) return 2;
        String head = "bundle_" + want.lang.toLowerCase(Locale.ROOT);
        if (!file.startsWith(head) || !file.endsWith(".properties")) return 0;
        String mid = file.substring(head.length(), file.length() - ".properties".length());
        if (mid.isEmpty()) return 20;                        // bundle_zh.properties
        if (!mid.startsWith("_")) return 0;                  // bundle_zho… 这种不算
        // want.tag 里"地区"那一段（`zh_CN` ⇒ `_CN`）；want 只有语言时它是空的
        int t = want.tag.indexOf('_');
        String wantRegion = t > 0 ? want.tag.substring(t) : "";
        if (!wantRegion.isEmpty() && mid.equalsIgnoreCase(wantRegion)) return 30;
        return 10;                                           // 同语言、别的地区 ⇒ 兜底用它
    }

    /**
     * 模组译文的两层（{@link #readBundles} 的产物）。
     *
     * ★ 为什么是**两层**而不是一张合并表：游戏 `Mods` 里是对 `Core.bundle` 的
     *   **每一层各加载一次**（v160.4 字节码）：
     * <pre>
     *   for(I18NBundle b = Core.bundle; b != null; b = b.getParent()){
     *       for(Fi f : bundles.get("bundle" + b.getLocale()))
     *           PropertiesUtils.load(b.getProperties(), f.reader());
     *   }
     * </pre>
     *   ⇒ 模组的 `bundle_zh_CN.properties` 写进**语言层**（与版本 APK 的语言包**同一个 map**）、
     *   模组的 `bundle.properties` 写进**基础层**；查找 = 语言层 → 基础层，
     *   而**每一层里模组都后写** ⇒ 模组覆盖版本 APK 的同层键。
     */
    public static final class Bundles {
        /** 语言层（`bundle_zh_CN.properties`） */
        public final Map<String, String> locale = new LinkedHashMap<>();
        /** 基础层（`bundle.properties`） */
        public final Map<String, String> base = new LinkedHashMap<>();

        public int keys() {
            return locale.size() + base.size();
        }
    }

    /**
     * ★★ **真修（REF §77.5④）：从 bundle 里挑出"这个名字的方块确实存在"的证据。**
     *
     * <p>为什么需要它：有的模组把方块写在**代码 / 脚本**里（`new Block("ash")`，游戏再按
     * `transformName` 加成 `vne-ash`）⇒ 我们那张内容表**看不见它**，于是含它方块的蓝图被
     * **误报**「有 N 种方块本槽没有」（真机实测：`原版瘤液拓展` 自带 8 份蓝图，4 份被误报，
     * 缺的那个就是 `vne-ash`）。而同一份包里就有 `block.vne-ash.name = 星尘` ——
     * 它本来就是"这个模组注册了哪些方块"的**权威清单**。
     *
     * <p>⚠️ 用法有两条硬约束（见 §77.5④）：
     * <ol>
     *   <li>**只当"这个名字存在"的证据**，给蓝图那侧的一句话用；
     *       **绝不**在内容表里造行 —— 地图统计那边必须保持"认不出的格子"
     *       （我们不知道它的属性，拿零标志当方块会污染统计）；</li>
     *   <li>调用方**只应把"我们看不见内容的那些包"**的 bundle 传进来
     *       （判据与 {@code MapStats.overlayMods} 里那个 `opaque` 相同：
     *       `hasCode && !hasBlockJson && !hidden`）—— 因为误报只可能由它们造成；
     *       有方块 JSON 的包若留着一个**过期的键**，拿它当证据就会把真缺件说成不缺（漏报）。</li>
     * </ol>
     *
     * <p>键形如 `block.<内部名>.name` / `.description` / `.alwaysUnlocked` …
     * （`<内部名>` 里不出现点号）⇒ 取"存在"时看前缀、取显示名时用 `.name`。
     * 语言层后写 ⇒ 返回值里同名以**语言层**为准（与 {@link Bundles} 的查找顺序一致）。
     *
     * @return 内部名 → 显示名（**没有 `.name` 键时值是空串**，调用方自己退回 `blockLabel`）
     */
    public static Map<String, String> bundleBlockNames(Bundles b) {
        Map<String, String> out = new LinkedHashMap<>();
        if (b == null) return out;
        collectBlockKeys(b.base, out);
        collectBlockKeys(b.locale, out);      // 语言层后写 ⇒ 显示名以它为准
        return out;
    }

    private static void collectBlockKeys(Map<String, String> from, Map<String, String> out) {
        if (from == null) return;
        for (Map.Entry<String, String> e : from.entrySet()) {
            String k = e.getKey();
            if (k == null || !k.startsWith("block.")) continue;
            int dot = k.indexOf('.', 6);
            if (dot < 0) continue;
            String name = k.substring(6, dot);
            if (name.isEmpty()) continue;
            if (!k.endsWith(".name")) {
                // 只声明了别的字段（description / alwaysUnlocked …）⇒ 也算"这个名字存在"
                if (!out.containsKey(name)) out.put(name, "");
                continue;
            }
            String v = e.getValue();
            out.put(name, v == null ? "" : v.trim());
        }
    }

    /**
     * 从 zip 里读**所有** bundle 文件，按文件名分到两层。
     *
     * 🔴 为什么要"所有"而不是只找 `bundles/bundle_zh_CN.properties`（第 84 轮实测踩到）：
     *   模组可以把译文放在**任意 `*-bundles` 目录**里，由它自己的代码加载 ——
     *   实测 `Neon-vN14.zip` 有 **两个** bundle：`bundles/bundle_zh_CN.properties`（它自己的 UI 键）
     *   与 **`fst-bundles/bundle_zh_CN.properties`**（2754 条，含 `item.tungsten.name = 钨`
     *   这些**原版内容名**）；它的 `classes.dex` 里就有 `/fst-bundles/` 这个字符串
     *   ⇒ 游戏运行时那些名字是有的，我们只读标准目录就会显示成 `Ore Tungsten`。
     *   ⚠️ 这条是"用户说游戏里有翻译、我们这里没有"的直接原因。
     */
    private static void readZipBundles(ZipFile zf, MapStats.Pack p, MapStats.Bundles out,
                                       BundleLang want) {
        List<String> base = new ArrayList<>();
        // 目录 → 该目录里分数最高的那份语言包
        // ★ 为什么**按目录**取最好的一份，而不是"整个包取最高分"：
        //   · 同一个目录里可能同时有 `bundle_zh_CN` 与 `bundle_zh_TW`——两份都读会**互相覆盖**
        //     （2026-10-04 实测踩到：中文界面显示成繁体「釷/鈹/鎢」）；
        //   · 而**不同目录**的两份都必须读 —— `Neon-vN14.zip` 就是 `bundles/` 与 `fst-bundles/`
        //     各一份、后者有 2754 条原版内容名（见本方法上面的长注释）。
        Map<String, String> bestInDir = new java.util.LinkedHashMap<>();
        Map<String, Integer> rankInDir = new java.util.HashMap<>();
        Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            String n = en.nextElement().getName();
            if (!inBundleDir(n)) continue;           // 父目录必须是 bundles / *-bundles
            int r = bundleRank(n, want);
            if (r == 2) {
                base.add(n);
                continue;
            }
            if (r < 10) continue;
            String dir = bundleDirOf(n);
            Integer cur = rankInDir.get(dir);
            String curName = bestInDir.get(dir);
            // 同分时按文件名定序取一个（`bundle_zh_CN` < `bundle_zh_TW` ⇒ 简体优先）——
            //   必须是**确定**的，不能靠遍历顺序（zip 条目顺序不保证）
            if (cur == null || r > cur || (r == cur && curName != null && n.compareTo(curName) < 0)) {
                rankInDir.put(dir, r);
                bestInDir.put(dir, n);
            }
        }
        Collections.sort(base);
        List<String> loc = new ArrayList<>(bestInDir.values());
        Collections.sort(loc);             // 顺序固定（后读的覆盖先读的）
        loadAll(zf, base, out.base, p);
        loadAll(zf, loc, out.locale, p);
    }

    /** 目录形态：在包根下找一层 `*bundles/` 目录 */
    private static void readDirBundles(File root, MapStats.Pack p, MapStats.Bundles out,
                                       BundleLang want) {
        File[] fs = root.listFiles();
        if (fs == null) return;
        for (File d : fs) {
            if (d == null || !d.isDirectory() || !isBundleDir(d.getName().toLowerCase(Locale.ROOT))) continue;
            File[] inner = d.listFiles();
            if (inner == null) continue;
            // 目录形态走**真实文件名**（大小写必须保持）⇒ 这里不能小写化
            String best = null;
            int bestRank = 0;
            for (File f : inner) {
                if (f == null || !f.isFile()) continue;
                int r = bundleRank(f.getName(), want);
                if (r < 10) continue;
                String n = f.getName();
                if (r > bestRank || (r == bestRank && best != null && n.compareTo(best) < 0)) {
                    bestRank = r;
                    best = n;
                }
            }
            loadFile(d, BUNDLE_BASE_FILE, out.base, p);
            if (best != null) loadFile(d, best, out.locale, p);
        }
    }

    /** zip 条目所在的那层 bundle 目录（`a/fst-bundles/bundle_zh_CN.properties` ⇒ `a/fst-bundles`） */
    private static String bundleDirOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "" : path.substring(0, slash);
    }

    private static void loadAll(ZipFile zf, List<String> names, Map<String, String> into, Pack p) {
        for (String n : names) {
            try {
                p.bundleKeys += loadBundle(into, zf.getInputStream(zf.getEntry(n)), 1);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void loadFile(File dir, String file, Map<String, String> into, Pack p) {
        File f = new File(dir, file);
        if (!f.isFile()) return;
        try {
            p.bundleKeys += loadBundle(into, new java.io.FileInputStream(f), 0);
        } catch (Throwable ignored) {
        }
    }

    /** `bundles` 或 `*-bundles`（后者是模组代码自己加载的，见 {@link #readZipBundles}） */
    private static boolean isBundleDir(String dirLower) {
        return dirLower.equals("bundles") || dirLower.endsWith("-bundles");
    }

    /**
     * 这个 zip 条目的**父目录**是不是 `bundles` / `*-bundles`。
     *
     * ⚠️ 允许带一层包裹前缀（`蓝钢-欢迎您/bundles/…`、`TnmSpiroct-…/bundles/…` 都实测见过）
     * ⇒ 取**最后一层**目录名来判，不要求路径以 `bundles/` 开头。
     * 🔴 这条不能省：`bundleRank` 只看**文件名** ⇒ 少了它就等于"任何目录下的
     *   `bundle_zh_CN.properties` 都算语言包"（模组把译文放别处、或玩家自己塞的文件都会混进来）。
     */
    private static boolean inBundleDir(String path) {
        int slash = path.lastIndexOf('/');
        if (slash <= 0) return false;
        String dir = path.substring(0, slash);
        int d2 = dir.lastIndexOf('/');
        return isBundleDir((d2 >= 0 ? dir.substring(d2 + 1) : dir).toLowerCase(Locale.ROOT));
    }

    /**
     * 按**依赖顺序**排一遍：被依赖的在前，没有依赖关系的**保持原顺序**。
     *
     * <p>依据（MindustryY `mod/Mods.java:608~663`）：内容与 bundle 都按
     * `orderedMods()`（= `resolveDependencies(...).ordered`）的顺序加载，
     * 逐份 `PropertiesUtils.load` ⇒ **后加载的覆盖先加载的**。所以"谁在后"决定同名键的胜负：
     * 汉化包 `dependencies: ["exoprosopa"]` ⇒ 本体先、汉化包后，译文才能盖住本体。</p>
     *
     * <p>依赖名按**内部名**大小写无关地比（游戏 `hasDep` 就是这样）；依赖指向本槽**没有**的包时
     * 不影响排序（缺依赖的包本来也会被游戏判失败）；成环时剩下的包**按原顺序**接在后面
     * —— 不许死循环，也不许丢包。</p>
     */
    static List<Pack> orderPacks(List<Pack> packs) {
        if (packs == null || packs.size() < 2) return packs;
        List<Pack> rest = new ArrayList<Pack>(packs);
        List<Pack> out = new ArrayList<Pack>(packs.size());
        while (!rest.isEmpty()) {
            int pick = -1;
            for (int i = 0; i < rest.size() && pick < 0; i++) {
                if (depsReady(rest.get(i), rest, out)) pick = i;
            }
            if (pick < 0) {
                out.addAll(rest);          // 环 / 认不出的依赖：原序收尾
                break;
            }
            out.add(rest.remove(pick));
        }
        return out;
    }

    /** 这个包的依赖是不是都已排在前面（不在本槽的依赖不算"没就位"） */
    private static boolean depsReady(Pack p, List<Pack> rest, List<Pack> done) {
        if (p == null || p.deps.isEmpty()) return true;
        for (String d : p.deps) {
            if (d == null || d.trim().isEmpty()) continue;
            String want = d.trim();
            boolean inRest = false;
            for (Pack q : rest) {
                if (q != p && hasName(q, want)) {
                    inRest = true;
                    break;
                }
            }
            if (!inRest) continue;
            boolean ok = false;
            for (Pack q : done) {
                if (hasName(q, want)) {
                    ok = true;
                    break;
                }
            }
            if (!ok) return false;
        }
        return true;
    }

    private static boolean hasName(Pack p, String want) {
        if (p == null) return false;
        return eqName(p.internal, want) || eqName(p.prefix, want) || eqName(p.alt, want);
    }

    private static boolean eqName(String a, String b) {
        return a != null && b != null && a.equalsIgnoreCase(b.trim());
    }

    /**
     * 读一组模组的译文，**分两层**返回（见 {@link Bundles}）。
     *
     * <h3>为什么需要它</h3>
     * 版本 APK 的 bundle **只认识原版内容**；模组加的物品/方块（`ve-aluminium`、`ve-melondirt`…）
     * 在那里查不到 ⇒ 只能显示内部名的可读化形式（「Ve Aluminium」），而模组自己几乎都带译文
     * （实测 18 个真模组里 15 个带 bundle）。
     *
     * @param want {@link #bundleLang}（按**界面语言**算出来的；`lang` 为空 = 只用基础层）
     * @return 两层（**包之间后读的覆盖先读的**，与游戏按 mod 顺序加载一致）
     */
    public static Bundles readBundles(List<Pack> packs, BundleLang want) {
        Bundles out = new Bundles();
        if (packs == null) return out;
        BundleLang w = want == null ? new BundleLang("", "") : want;
        for (Pack p : orderPacks(packs)) {
            if (p == null) continue;
            try {
                if (p.dir != null && p.dir.isDirectory()) {
                    readDirBundles(p.dir, p, out, w);
                } else if (p.pkg != null && p.pkg.isFile()) {
                    ZipFile zf = new ZipFile(p.pkg);
                    try {
                        readZipBundles(zf, p, out, w);
                    } finally {
                        try {
                            zf.close();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
                // 一个包读不动不影响别的包（坏包本来就会被游戏跳过）
            }
        }
        return out;
    }

    /**
     * `Properties`（UTF-8）→ 目标层；返回这次读到的条数。
     *
     * @param knownMissing 1 = 调用方已经确认这个文件不存在（目录形态则会抛 FileNotFound，
     *                     当成"这个包没带这一层"即可）—— 这个参数只是把意图写清楚，不参与逻辑
     */
    private static int loadBundle(Map<String, String> out, InputStream in, int knownMissing) {
        Properties props = new Properties();
        try {
            Reader r = new InputStreamReader(in, StandardCharsets.UTF_8);
            try {
                props.load(r);
            } finally {
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            return 0;                       // 文件不存在/读不动 ⇒ 当作"这个包没带这一层"
        }
        int n = 0;
        for (String k : props.stringPropertyNames()) {
            String v = props.getProperty(k);
            if (v == null || v.trim().isEmpty()) continue;      // 空值不算"翻译"（免得盖掉已有的）
            out.put(k, v);
            n++;
        }
        return n;
    }

    /** 应用模组内容的结果（给技术细节层看"依据"） */
    public static final class ModResult {
        public int packs, entries, added, overridden, skipped, unknownType;
        /**
         * 「**有代码/脚本、又没带方块 JSON**」的已启用模组数（hidden 的不算）。
         *
         * 用途只有一个：让"缺件"这种判断**自己声明不确定性** —— 这些模组可能正是那些名字的来源，
         * 而我们看不见它们注册了什么（REF §77.5）。⚠️ 它**不进任何统计数字**，只影响文案与标记。
         */
        public int opaque;
        /** 从内容 JSON 里读到的"自带名字"条数（块 + 物品） */
        public int jsonNames;
        public final List<String> unknownTypes = new ArrayList<>();
    }

    /**
     * 把一组模组的 `content/**` 叠到表上。
     *
     * 规则（F21 实测，VE 的松树是试金石）：
     * <pre>
     *   模组前缀 = mod.hjson/json 里的 name（VE = "ve" ⇒ ve-tree / ve-ore-aluminium）
     *   content/** 里**有 `type:`**  ⇒ 新内容，名字 = &lt;前缀&gt;-&lt;文件名&gt;
     *   content/** 里**没有 `type:`** ⇒ 覆盖**同名已有**内容（先试原版名，再试 &lt;前缀&gt;-名字；
     *                                都找不到就跳过 —— **不造幽灵行**，见 §61.6）
     *   JSON 里**没写**的字段 ⇒ 取类的默认值（{@link MapStatsTable#TYPES_B64}）
     * </pre>
     * ⚠️ 覆盖必须是"**在旧行上改字段**"，不是替换整行 —— 第一版替换后 `sand-water` 丢了
     *   `liquidDrop=water`/`speed=0.8`，统计口径当场变味（§61.6 第 2 条）。
     */
    public static ModResult overlayMods(Table t, List<Pack> packs) {
        ModResult r = new ModResult();
        if (packs == null) return r;
        for (Pack p : orderPacks(packs)) {
            if (p == null) continue;
            r.packs++;
            try {
                if (p.dir != null && p.dir.isDirectory()) {
                    walkDir(t, p, p.dir, r);
                } else if (p.pkg != null && p.pkg.isFile()) {
                    readZip(t, p, r);
                }
            } catch (Throwable ignored) {
                // 一个包读不动不影响别的包（也与游戏一致：坏包被跳过）
            }
            // ★ 收口在**这里**（而不是让调用方自己遍历模组列表再判）：判据要求"这个包到底有没有
            //   方块 JSON"，而那件事只有走完它的条目才知道（见 Pack#hasBlockJson）。
            if (p.hasCode && !p.hasBlockJson && !p.hidden) r.opaque++;
        }
        r.jsonNames = t.jsonNames;
        // ⚠️ 这里**不要**再报"N 个包、新增/覆盖多少条" —— 那是 {@link ModResult} 的事，
        //    调用方（MapStatsMods）已经把它写进依据里了；两处都写会在界面上出现**同一条两遍**
        //    （真机截图上就是这么暴露的）。
        if (r.jsonNames > 0) {
            t.notes.add(new Note(Note.JSON_NAMES, r.jsonNames));
        }
        if (r.unknownType > 0) {
            t.notes.add(new Note(Note.UNKNOWN_TYPE, r.unknownType));
        }
        return r;
    }

    private static void readZip(Table t, Pack p, ModResult r) throws Exception {
        ZipFile zf = null;
        try {
            zf = new ZipFile(p.pkg);
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String n = e.getName();
                if (!isContentPath(n) && !isItemPath(n)) continue;
                String text = readText(zf.getInputStream(e));
                applyModContent(t, p, n, text, r);
            }
        } finally {
            if (zf != null) {
                try {
                    zf.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void walkDir(Table t, Pack p, File dir, ModResult r) {
        walkDir(t, p, dir, "", r);
    }

    /**
     * 目录形态的模组。
     *
     * ⚠️ 判路径要用**相对路径**（`content/blocks/x.json`），不能只用文件名 ——
     * 第一版传 `f.getName()`，于是目录模组的 `content\items\quartz.hjson` 这种
     * 整条都匹配不上（JSON 里那些"自带名字"就全丢了）。
     */
    private static void walkDir(Table t, Pack p, File dir, String rel, ModResult r) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String path = rel.isEmpty() ? f.getName() : rel + "/" + f.getName();
            if (f.isDirectory()) {
                walkDir(t, p, f, path, r);
            } else if (isContentPath(path) || isItemPath(path)) {
                try {
                    applyModContent(t, p, path, readText(new java.io.FileInputStream(f)), r);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 只看方块内容：`content/**` 下、`blocks/` 之后的 `.json/.hjson/.json5`。 */
    static boolean isContentPath(String n) {
        return under(n, "blocks");
    }

    /**
     * 只看**物品**内容：`content/**` 下、`items/` 之后的 `.json/.hjson/.json5`。
     *
     * ★ 为什么要读它们：物品**不进地图的 content 区**（那里只有方块），
     *   但矿与掉落物的名字取自物品 ⇒ 物品文件里的 `localizedName` 正是我们要的中文名
     *   （实测 `frost-industry-mod.zip` 整包没有 `bundles/`，中文全写在物品/方块文件里）。
     */
    static boolean isItemPath(String n) {
        return under(n, "items");
    }

    /**
     * 路径判据：`content/**` 下、指定子目录之后的 `.json/.hjson/.json5`。
     *
     * 🔴 判据来自游戏字节码（v160.4 `server-release.jar`）：
     *   `Mods.loadContent()` 是**按 `ContentType.folderName` 逐目录**扫的（`ContentType.all` →
     *   `name().toLowerCase()` → 与目录名比对），方块的目录就是 `blocks`、物品是 `items`
     *   ⇒ **只有 `content/blocks/**` 里的 JSON 会被当成方块**；写在别的子目录里、
     *   靠 `type: StaticWall` "冒充"方块是不成立的。
     * ★ 目录允许**带一层包裹前缀**（`X/content/blocks/…`，Windows 打包工具常见）——
     *   游戏自己也有 `resolveRootPrefix` 处理它，所以我们按"出现过 content/ 且其后出现过该子目录"
     *   判，而不是要求条目名以 `content/` 开头（第 82 轮的探针就是栽在这条上：它漏掉了
     *   `饱和火力` 那种整个包套一层目录的模组，共 297 个方块 JSON）。
     */
    private static boolean under(String n, String dir) {
        String s = n.toLowerCase(Locale.ROOT);
        if (!(s.endsWith(".json") || s.endsWith(".hjson") || s.endsWith(".json5"))) return false;
        int c = s.indexOf("content/");
        if (c < 0) return false;
        return s.indexOf(dir + "/", c) > c;
    }

    private static String readText(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 一条模组内容（包内条目名 / 文件名 + 原文）。
     *
     * 三类处理：
     * <pre>
     *   物品（content/items/**） ⇒ **不建行**，只记"注册名 → JSON 里的中文名"（矿/掉落物取名字用）
     *   方块 + 有 type:          ⇒ 新内容，名字 = JSON 的 name: 优先，否则 &lt;前缀&gt;-&lt;文件名&gt;
     *                              （两种写法都登记成别名 —— 地图里的名字是哪一种我们不猜）
     *   方块 + 没有 type:        ⇒ 在**已有**的同名行上改字段（找不到就跳过，不造幽灵行）
     * </pre>
     */
    public static String applyModContent(Table t, Pack p, String entryName, String text, ModResult r) {
        String base = entryName;
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        int dot = base.lastIndexOf('.');
        if (dot >= 0) base = base.substring(0, dot);
        // ★ 记下"这个包确实带了方块 JSON"（{@link Pack#hasBlockJson}）—— 走条目时顺手记，
        //   比事后再去列一遍包便宜，而且天然覆盖目录形态/zip 形态两条路。
        if (isContentPath(entryName)) p.hasBlockJson = true;
        Map<String, Object> json = jsonOf(text);
        if (json == null) return "看不懂";
        r.entries++;

        if (isItemPath(entryName)) {
            String loc = str(json.get("localizedName"), "");
            if (!loc.isEmpty()) {
                String reg = jsonName(json, base, p.prefix);
                t.putItem(reg, loc);
                t.putItem(p.prefix + "-" + base, loc);      // 两种写法都认（见 Table#itemNames）
                if (!p.alt.isEmpty()) t.putItem(p.alt + "-" + base, loc);
                t.jsonNames++;
            }
            return "物品名字";
        }

        Object type = json.get("type");
        if (type != null) {
            // ★ 查表是**大小写敏感的精确简单名**，与游戏一致：`mindustry/mod/ClassMap.classes`
            //   是 `ObjectMap<String,Class>`，键就是 `Class.getSimpleName()`，`ContentParser`
            //   直接拿 JSON 里的 type 去查这张表（v160.4 字节码）。⇒ 模组写 `powerTurret` /
            //   `beamDrill` / 全限定名，**游戏自己也解析不出来**（实测 18 个真模组里有 30 处这种），
            //   我们跟着跳过 —— 而不是"猜一个最像的类"（那会把游戏里根本不存在的方块算进统计）。
            Def d = types().get(String.valueOf(type));
            if (d == null) {                       // 认不出的类 ⇒ **不造幽灵行**（会被误判成永久墙）
                r.unknownType++;
                if (r.unknownTypes.size() < 12) r.unknownTypes.add(String.valueOf(type));
                return "认不出的类型";
            }
            Def nd = d.copy();
            String reg = jsonName(json, base, p.prefix);
            nd.name = reg;
            nd.source = SRC_MOD + "（新）";
            nd.origin = ORIGIN_MOD;
            nd.prefix = p.prefix;
            nd.localizedName = str(json.get("localizedName"), "");
            nd.jsonName = jsonDisplayName(json);
            if (!nd.localizedName.isEmpty()) t.jsonNames++;
            applyJson(nd, json, p.prefix);
            if (t.row(nd.name) == null) r.added++;
            t.put(nd);
            // ★ 别名：JSON 里写了 `name:` 的模组（frost-industry 就是），注册名**不带前缀**
            //   （作者原话"文件名=内部名，所有引用写这个名字"）⇒ 地图里的内容名两种写法都可能出现，
            //   两个都登记，统计时不会两边都认不出。
            t.alias(p.prefix + "-" + base, nd);
            // ★ 第三种写法：模组 meta 里 name 的大小写/空格与游戏注册名不一致时（`BpCase` vs `bpcase`），
            //   有些作者会按"meta 原样"来引用 ⇒ 原样那一种也登记成别名（第 111 轮，真机对照实验抓到的）。
            if (!p.alt.isEmpty()) t.alias(p.alt + "-" + base, nd);
            return "新内容";
        }
        // 无 type：覆盖已有内容（先原版名，再 <前缀>-名字；三种前缀写法都试）
        Def old = t.row(base);
        if (old == null) old = t.row(p.prefix + "-" + base);
        if (old == null && !p.internal.isEmpty()) old = t.row(p.internal + "-" + base);
        if (old == null && !p.alt.isEmpty()) old = t.row(p.alt + "-" + base);
        if (old == null) {
            r.skipped++;                           // 模组代码/JS 定义的内容我们认不出来 ⇒ 跳过
            return "目标不认识，跳过";
        }
        // ★ 这里原来有一个**空体 if**：`if (!SRC_VANILLA.equals(old.source) && old.source.startsWith(SRC_MOD)) { }`
        //   —— 判据建在 SRC_VANILLA / SRC_MOD 这两个**中文常量**上，而体内只有一句注释、
        //   **什么都没做**（走到这里本来就是"在当前行上继续改"）。
        //   2026-10-04（i18n P0.1）把它删了：留着一条不生效、又拿文案当判据的条件，
        //   只会让下一个人以为它在起作用。它想表达的意思保留在下面这句注释里：
        //   ⇒ 已经被别的包改过的行，**照样在当前行上继续改**（与游戏的叠加顺序一致）。
        String loc = str(json.get("localizedName"), "");
        if (!loc.isEmpty()) {
            old.localizedName = loc;
            t.jsonNames++;
        }
        String dn = jsonDisplayName(json);
        if (!dn.isEmpty()) old.jsonName = dn;
        applyJson(old, json, p.prefix);
        old.source = SRC_MOD + "（改）";
        old.origin = ORIGIN_MOD;
        r.overridden++;
        return "覆盖";
    }

    /**
     * 这条内容**注册名**是什么：JSON 里写了 `name:` 就用它，否则 `&lt;前缀&gt;-&lt;文件名&gt;`。
     *
     * 依据：`ContentParser` 会拿 JSON 的 `name` 去登记 bundle 键并赋 `localizedName`
     * （v160.4 字节码）；frost-industry 的作者注释也写明"文件名=内部名"。
     * ⚠️ 这一条**只在两种写法都登记别名时才稳**（我们就是这么做的），不赌单一答案。
     */
    static String jsonName(Map<String, Object> json, String base, String prefix) {
        Object n = json == null ? null : json.get("name");
        String s = n == null ? "" : String.valueOf(n).trim();
        return s.isEmpty() ? prefix + "-" + base : s;
    }

    /** JSON 里声明给玩家看的名字（`name:`）；没写返回空串（覆盖形态别拿它清掉旧值） */
    static String jsonDisplayName(Map<String, Object> json) {
        Object n = json == null ? null : json.get("name");
        return n == null ? "" : String.valueOf(n).trim();
    }

    /**
     * 把 JSON 里**真的写了**的字段盖到已有行上（没写的一律保留旧值）。
     *
     * @param prefix 这条 JSON 所属模组的内容前缀（`""` = 原版口径）——
     *               只用来标记"这行的内容引用该按 `<前缀>-<名字>` 先解析"（见 {@link Def#prefix}）
     */
    static void applyJson(Def d, Map<String, Object> json, String prefix) {
        for (Map.Entry<String, Object> e : json.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (k == null || v == null) continue;
            if ("itemDrop".equals(k)) {
                d.itemDrop = str(v, d.itemDrop);
                if (prefix != null && !prefix.isEmpty()) d.prefix = prefix;
            } else if ("liquidDrop".equals(k)) {
                d.liquidDrop = str(v, d.liquidDrop);
                if (prefix != null && !prefix.isEmpty()) d.prefix = prefix;
            } else if ("attributes".equals(k)) d.attributes = attrs(v);
            else if ("solid".equals(k)) d.solid = bool(v, d.solid);
            else if ("breakable".equals(k)) d.breakable = bool(v, d.breakable);
            else if ("destructible".equals(k)) d.destructible = bool(v, d.destructible);
            else if ("alwaysReplace".equals(k)) d.alwaysReplace = bool(v, d.alwaysReplace);
            else if ("unitMoveBreakable".equals(k)) d.unitMoveBreakable = bool(v, d.unitMoveBreakable);
            else if ("playerUnmineable".equals(k)) d.playerUnmineable = bool(v, d.playerUnmineable);
            else if ("wallOre".equals(k)) d.wallOre = bool(v, d.wallOre);
            else if ("speedMultiplier".equals(k)) d.speed = num(v, d.speed);
            else if ("damageTaken".equals(k)) d.damage = num(v, d.damage);
            // ★★ 2026-10-17（「可建造格数」）：深液体 / 地板能不能放 —— 与游戏同名字段
            //    `Floor.drownTime`（`isDeep()` 就是它 > 0）与 `Block.placeableOn`
            else if ("drownTime".equals(k)) d.deep = num(v, 0f) > 0f;
            else if ("placeableOn".equals(k)) d.placeableOn = bool(v, d.placeableOn);
            // ★ 2026-10-17：核心的"多大"与"是不是必须放核心区"（模组星球靠这两条判能不能用）。
            //   🔴 **只照 JSON 自己写的值**，不按"`type` 有没有先被读到"分岔 —— 原来写成
            //      `d.jsonTyped ? 采信 : true`，而 JSON 是**保序**解析（LinkedHashMap）⇒ 同一个文件
            //      把 requiresCoreZone 挪到 type 前面，结论就反过来（本机实测复现）。用户 2026-10-17
            //      定调「不用非要兼容 VE」⇒ "看不见类定义的方块按必须放核心区算"这条兜底整个删掉，
            //      看不见的方块干脆不当核心（见 {@link #coreSizeForTable}）。
            else if ("size".equals(k)) d.size = (int) num(v, d.size);
            else if ("requiresCoreZone".equals(k)) d.coreZoneOnly = bool(v, d.coreZoneOnly);
            // ★ 2026-10-17：核心的星球归属（游戏 UnlockableContent.shownPlanets / isOnPlanet）
            else if ("shownPlanets".equals(k)) d.shownPlanets = planetSet(v);
            else if ("type".equals(k)) {
                if (String.valueOf(v).toLowerCase().contains("coreblock")) d.isCore = true;
            }
            // 其余字段（requirements / size / health / plans …）与"能不能采"无关，不建模
        }
    }

    /** JSON 里的名字数组 → `",a,b,"`（便于 contains；空数组/非数组 ⇒ ""） */
    static String planetSet(Object v) {
        if (!(v instanceof java.util.List)) return "";
        StringBuilder sb = new StringBuilder(",");
        for (Object o : (java.util.List<?>) v) {
            if (o == null) continue;
            String s = String.valueOf(o).trim();
            if (!s.isEmpty()) sb.append(s).append(',');
        }
        return sb.length() <= 1 ? "" : sb.toString();
    }

    /** 属性对象 → `water=1.0;`（与表里的写法一致，便于技术细节层原样显示） */
    static String attrs(Object v) {
        if (v instanceof Map) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                sb.append(e.getKey()).append('=').append(e.getValue()).append(';');
            }
            return sb.toString();
        }
        return String.valueOf(v);
    }

    private static String str(Object v, String def) {
        return v == null ? def : String.valueOf(v);
    }

    private static boolean bool(Object v, boolean def) {
        if (v instanceof Boolean) return (Boolean) v;
        String s = String.valueOf(v).trim();
        if ("true".equalsIgnoreCase(s)) return true;
        if ("false".equalsIgnoreCase(s)) return false;
        return def;
    }

    private static float num(Object v, float def) {
        if (v instanceof Number) return ((Number) v).floatValue();
        try {
            return Float.parseFloat(String.valueOf(v));
        } catch (Throwable t) {
            return def;
        }
    }

    /** HJSON/JSON5 → 对象（先按 160 的档试，失败退 159 —— 与 {@link Mods#parseMeta} 同一条链） */
    static Map<String, Object> jsonOf(String text) {
        String json = null;
        try {
            json = Hjson.toJsonText(text, Hjson.ARC_160);
        } catch (Throwable t160) {
            try {
                json = Hjson.toJsonText(text, Hjson.ARC_159);
            } catch (Throwable t159) {
                return null;
            }
        }
        try {
            Object o = Json.parse(json);
            if (o instanceof Map) {
                @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) o;
                return m;
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    // ══ 四、地图自带的数据补丁（v12+ 的 patches 区） ══════════════════════════

    /**
     * 把一个"数据补丁"服务到表上（游戏 `DataPatcher` 的字段覆盖口径）。
     * 补丁原文形如：
     * <pre>{"name":"Patch0","block":{"dark-metal":{"attributes":{"scrapmetal":2}}}}</pre>
     * ⇒ 按 `block.&lt;名字&gt;.&lt;字段&gt;` 覆盖；目标不认识就跳过（可能来自我们没解析出来的模组内容）。
     */
    public static int applyPatch(Table t, String text, List<String> logs) {
        Map<String, Object> json = jsonOf(text);
        if (json == null) return 0;
        Object blocks = json.get("block");
        if (!(blocks instanceof Map)) return 0;
        int n = 0;
        for (Map.Entry<?, ?> e : ((Map<?, ?>) blocks).entrySet()) {
            String name = String.valueOf(e.getKey());
            Def d = t.row(name);
            if (d == null || !(e.getValue() instanceof Map)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> fields = (Map<String, Object>) e.getValue();
            applyJson(d, fields, "");          // 地图补丁没有模组前缀 ⇒ 按原样解析引用
            d.source = SRC_PATCH;
            d.origin = ORIGIN_PATCH;
            n++;
            if (logs != null && logs.size() < 8) logs.add(name);
        }
        return n;
    }

    /**
     * 把地图**自带**的补丁条目服务到表上（{@link MsavPatches} 解出来的那一串）。
     *
     * @param logs 技术细节层要显示"改了哪几个方块"（可传 null；只收前几条）
     * @return 改动的条数
     */
    public static int applyPatches(Table t, List<MsavPatches.Entry> entries, List<String> logs) {
        if (entries == null || entries.isEmpty()) return 0;
        int n = 0;
        for (MsavPatches.Entry e : entries) {
            if (e == null || e.text == null) continue;
            if (e.type == MsavPatches.PATCH) {
                n += applyPatch(t, e.text, logs);
            } else if (e.type == MsavPatches.CONTENT) {
                String base = e.path;
                int slash = base.lastIndexOf('/');
                if (slash >= 0) base = base.substring(slash + 1);
                int dot = base.lastIndexOf('.');
                if (dot >= 0) base = base.substring(0, dot);
                Map<String, Object> json = jsonOf(e.text);
                if (json == null) continue;
                Object type = json.get("type");
                Def d = type == null ? null : types().get(String.valueOf(type));
                if (d == null) continue;           // 认不出的类 ⇒ 不造幽灵行
                Def nd = d.copy();
                // 游戏 `DataPatcher` 给新增内容加 `dp-` 前缀（实测 §61.3）
                nd.name = "dp-" + base;
                nd.source = SRC_PATCH;
                nd.origin = ORIGIN_PATCH;
                applyJson(nd, json, "");
                t.put(nd);
                n++;
                if (logs != null && logs.size() < 8) logs.add(nd.name);
            }
        }
        // ★ 两个数字都给出去（补丁条目数 / 真正改到几处）—— 调用方按界面语言拼整句
        if (n > 0) t.notes.add(new Note(Note.PATCH_CHANGED,
                entries == null ? 0 : entries.size(), n));
        return n;
    }

    // ══ 五、统计 ═══════════════════════════════════════════════════════════

    /** 一类资源里的一行（**同名合并**：`ore-thorium` 与 `ore-crystal-thorium` 都是「钍」） */
    public static final class Row {
        public String label = "";
        /** 掉落物名（可采地板才有；空 = 没有） */
        public String drop = "";
        /** 属性词（加成地板才有，如「含水 含油」） */
        public String attrs = "";
        /**
         * **能抽的液体名**（加成地板才有，如「水」/「石油」；空 = 这地板抽不出液体）。
         *
         * <p>2026-10-17 用户：「**括号标注一下液体可采**」—— 加成地板里那几块液体地板
         * （深水 / 石油 / 冷冻液 / 矿渣液 / 芳油…）对玩家来说的收益就是"上泵能抽"，
         * 界面那行要把它写进括号里。</p>
         */
        public String liquid = "";
        /** 这一行合并了哪些内部名（技术细节层） */
        public final List<String> internals = new ArrayList<>();
        public String source = SRC_VANILLA;
        /** 同 {@link Def#origin}：**判据用码**（导出写 `origin`，界面写 `source`） */
        public int origin = ORIGIN_VANILLA;
        public int total, open, loose, buried, unknown;
        /**
         * ★★ **按优先级让给别人**的格数（2026-10-16 用户定的两处口径）—— 只对**矿层**那支与
         * **可采地板**那支有意义：
         *
         * <p>① **矿层那支**（矿层墙矿 + 底下那面墙自己也是墙矿，`graphitic-wall` 一类）：
         * 游戏 `Tile.wallDrop()` 是 `①block.itemDrop` 压 `②矿层 wallOre` ⇒ **按底下的墙算**
         * —— 方块层那一行照常算一格，而这层墙矿**不是"能采"**（墙钻在这格采到的是底下那面墙）。
         *
         * <p>② **可采地板那支**（可采地板 + 上面有矿）：游戏 `Tile.drop()` 是 **矿层压地板**
         * （`if(overlay != air && overlay.itemDrop != null) return overlay.itemDrop;`）⇒
         * 这一格钻头采到的是**上面的矿** ⇒ 不再算"可采地板"，只记一格"按上面的矿算"
         * （用户 2026-10-16 指出，并明确「这个也算做优先级问题」）。
         *
         * <p>🔴 措辞纪律（用户纠正过一次）：这是**优先级**问题 ⇒ 文案/规矩里**不许**写成
         * 「压在…底下 / 被墙盖住 / 遮挡」（那套词留给 {@link #buried} 与 {@link #loose}）。
         *
         * <p>`total` **包含**它，{@link #reachable()} **不含**（能采的判定只看"谁赢"）。
         */
        public int priority;

        /** **拿得到**的格数 = 露天 + 可拆遮挡 （永久遮挡**排除**） */
        public int reachable() {
            return open + loose;
        }
    }

    /** 认不出的内容（模组/补丁里我们没解析到的） */
    public static final class Unk {
        public String name = "";
        public int ore, floor, bonus;

        public int total() {
            return ore + floor + bonus;
        }
    }

    /**
     * ★★ **能放一般建筑的格数**（2026-10-17 用户点单：「再加一个可建造建筑的格数（这里建筑按照
     * 一般建筑计算，即不能放在墙体 / 部分液体上，地图原有的建筑可拆掉）」）。
     *
     * <h3>判据照抄游戏，不是我们发明的</h3>
     * `mindustry.world.Build#validPlaceIgnoreUnits`（160.4 / 160.7 字节码逐句核过）对
     * **1×1、floating=false、requiresWater=false、placeableLiquid=false** 的普通建筑逐格要求：
     * <pre>
     *   ① 地板：!tile.floor().isDeep()      —— 深液体（单位会沉）上放不了；**浅水能放**（水泵就摆水里）
     *           tile.floor().placeableOn    —— 原版只有 space / empty 两个地板是 false
     *   ② 方块层：要么是 air，要么 `block.synthetic()`（= `update || destructible`，也就是游戏自己的
     *      `hasBuilding()` —— "这是座建筑"），要么 `block.alwaysReplace`（石头一类：任何方块都能直接压上去）
     * </pre>
     * ⇒ 用户那句「地图原有的建筑可拆掉」落地成 **`synthetic`**：带 building 的方块在地图加载时会变成
     * 真建筑，拆掉就空出来了；而天然墙 / 树 / 暗金属四个标志全 0（{@link Def#removable()} 为假）⇒
     * **永远建不了**。`alwaysReplace` 那一支是石头/灌木（游戏 `Block.canReplace` 第一句就认它）。
     *
     * <h3>优先级：方块层 &gt; 地板层</h3>
     * 两样都不行时算**方块层**的账（与矿那两处"按谁算"同族）：墙正好压在深液体上，挡住它的是墙。
     *
     * <h3>这几个数字必须刚好加起来</h3>
     * {@link #free} + {@link #cleared} + {@link #walled} + {@link #deep} + {@link #floorBlocked}
     * + {@link #unknown} == {@link Result#cells}（自检有一条元断言钉着，界面也按这个顺序列）。
     */
    public static final class Buildable {
        /** 空地（方块层是 air，地板也允许放） */
        public int free;
        /** 要先拆点东西：建筑或石头一类（`synthetic` / `alwaysReplace`） */
        public int cleared;
        /** 方块层是拆不掉的天然地形（墙 / 树 / 暗金属…） */
        public int walled;
        /** 地板是深液体（单位会沉：深水 / 岩浆 / 焦油 / 酸液 / 低温液…） */
        public int deep;
        /** 地板本身不让放（`placeableOn=false`：space / empty） */
        public int floorBlocked;
        /**
         * {@link #floorBlocked} 那桶里**按地板种类**分开（2026-10-17 用户问「地板不让建是啥」之后补的）。
         *
         * <p>为的是让界面上那行能说出**是哪块地板**，而不是一句"地板不让建"——
         * 这一桶只统计**认得出**的地板（认不出的进 {@link #unknown}）⇒ 名字一定拿得到。
         * 原版平时只有 1 种（`space` ⇒ 游戏里的「太空」），模组可能更多（多种时界面走兜底标题 + 副行列名单）。</p>
         */
        public final List<Kind> floorKinds = new ArrayList<>();

        /** 一种地板 + 它占的格数（只用于 {@link #floorKinds}） */
        public static final class Kind {
            public final String label;
            public final int tiles;

            Kind(String label, int tiles) {
                this.label = label;
                this.tiles = tiles;
            }
        }
        /** 方块层或地板认不出（模组内容没解析到）⇒ 不敢下结论，单独一桶 */
        public int unknown;

        /** **能放建筑的格数** = 空地 + 拆掉后能建 */
        public int count() {
            return free + cleared;
        }
    }

    /**
     * **「核心区」的统计**（2026-10-17 用户：「再加一个统计可建造的核心区面积，以及实际最多能放多少个核心」，
     * 并当场纠正：「**核心区是一个专门的地板啊**」）。
     *
     * <p>核心区 = 游戏里的 `core-zone` 地板（bundle 里就叫「核心区」/“Core Zone”）——
     * 战役图用它标核心的降落区。所以"面积"不是我们发明的概念，是**数这种地板的格数**。</p>
     *
     * <p>「最多能放几个核心」按**最小的一种核心**（`core-shard` / `core-bastion` 里的 3×3）算
     * （用户：「按允许星球最小的算吧」），算法是**不重叠的可行摆法**：</p>
     * <ul>
     *   <li>先把"核心区里**能建**"的格挑出来（判据与可建造桶完全一样：地板不是深液体、允许放东西；
     *       方块层是 air / 建筑（能拆）/ 石头（能直接压上去））；</li>
     *   <li>再按连通块分开（一块核心区 = 一个降落区），**每块各按 3×3 网格对齐**，
     *       9 种对齐里取能摆最多的那种；各块相加。</li>
     * </ul>
     * ⚠️ 这给的是**摆得出来的数**，**不是理论最优**（精确最大是 NP-hard 的装箱问题）——
     * 界面文案只说"最多能摆"，依据写在卡片里，别写成"理论上限"。
     */
    public static final class Core {
        /** **塞普罗**最小的核心 = `core-shard`，3×3 */
        public static final int SIZE_SER = 3;
        /** **埃里克尔**最小的核心 = `core-bastion`，4×4 */
        public static final int SIZE_ERE = 4;

        /**
         * 这张图按哪种核心算（**界面要把这个数写出来**）。
         *
         * <p>🔴 2026-10-17 用户：「**埃里克尔最小核心不是 3×3 的啊**」—— 塞普罗最小 `core-shard` 是 3×3，
         * 埃里克尔最小 `core-bastion` 是 **4×4**，不是全局常数。</p>
         *
         * <p>判据只有一处：**存档里写的星球**（`tags.rules` 的 `planet:`，用户：「存档本身就有属于什么科技树啊」；
         * 翻译表见 {@link MapStats#sizeOfPlanet}）⇒ 该星球最小的核心。
         * 认不出（自定义地图没有这个键、或模组区块）就**明说"没有线索"**、按全局最小的 3×3 算
         * —— **不再从图上摆的核心去猜星球**（2026-10-17 用户：「建议把原来的按照地图核心判断删了」：
         * 猜出来的结论没法算出 false，而且图上摆着哪颗星球的核不等于这张图属于哪颗星球）。</p>
         */
        public int size = SIZE_SER;

        /** 整片核心区：地板是 `core-zone` 的格数（不管上面有没有东西） */
        public int zone;
        /** 其中**能建**的格数（判据与 {@link Buildable} 同一条） */
        public int usable;
        /** 最多能摆几个 {@link #size}×{@link #size} 的核心（不重叠；每块核心区分开对齐） */
        public int max;

        /**
         * **这条统计不适用**（模组星球的核心读不到，或它的核心不要求放核心区）⇒ 界面整张卡不出现。
         * 用户 2026-10-17：「整个科技中不包含核心」就不统计。
         */
        public boolean skip;

        /** 边长是**按存档里写的星球**定的（{@link #basis}） */
        public static final int BASIS_PLANET = 1;
        /** 两边都没有线索 ⇒ 取全局最小的 3×3 */
        public static final int BASIS_DEFAULT = 3;

        /**
         * {@link #size} 是**怎么来的**（界面括号里的依据要跟着它换措辞 —— 不然会出现
         * "按图上摆的核心里最小的那种"而图上根本没有核心这种自相矛盾）。
         */
        public int basis = BASIS_DEFAULT;
    }

    /** 统计结果（**只给数据，不给文案** —— 文案在 strings.xml，见文案纪律） */
    public static final class Result {
        public boolean ok;
        public String error = "";
        public int width, height, cells;
        public final List<Row> ores = new ArrayList<>();
        public final List<Row> oreWalls = new ArrayList<>();
        public final List<Row> floors = new ArrayList<>();
        public final List<Row> bonuses = new ArrayList<>();
        /** 永久遮挡者 top（压住矿物/可采地板的，按格数降序） */
        public final List<Row> blockers = new ArrayList<>();
        /** 认不出的内容（按格数降序） */
        public final List<Unk> unknowns = new ArrayList<>();
        public int unkOre, unkFloor, unkBonus;
        /** 「能放一般建筑」的格数（六桶；见 {@link Buildable}） */
        public final Buildable buildable = new Buildable();
        /** 「核心区」（`core-zone` 地板）的面积与最多能摆几个核心（见 {@link Core}） */
        public final Core core = new Core();
        /** 定义表的来源（技术细节层；**码 + 数字**，见 {@link Note}） */
        public List<Note> notes = new ArrayList<>();
        public long millis;
        /** 计数那一段的微秒数（毫秒粒度在 PC 上量不出来：一张图只要几百微秒） */
        public long micros;
    }

    /** 塞普罗（**默认星球**：`Rules` 构造器里 `planet = Planets.serpulo`，缺键也是它） */
    public static final String PLANET_SERPULO = "serpulo";
    /** 埃里克尔 */
    public static final String PLANET_EREKIR = "erekir";

    /** 塞普罗的核心（equiresCoreZone 全是 true；边长 3 / 4 / 5） */
    private static final String[] CORES_SERPULO = {"core-shard", "core-foundation", "core-nucleus"};
    /** 埃里克尔的核心里最小的那种边长 4（bastion；citadel 5 / acropolis 6） */
    private static final String[] CORES_EREKIR = {"core-bastion", "core-citadel", "core-acropolis"};

    /** 原版六种核心的边长（jar 里 `Block.size` 反射核过；表里没这两列，所以写在这儿并进自检） */
    static int vanillaCoreSize(String name) {
        if ("core-shard".equals(name)) return 3;
        if ("core-foundation".equals(name) || "core-bastion".equals(name)) return 4;
        if ("core-nucleus".equals(name) || "core-citadel".equals(name)) return 5;
        if ("core-acropolis".equals(name)) return 6;
        return 0;
    }

    /**
     * 这张图的星球上**算得上的核心**里最小的边长 —— 0 表示**这条统计不适用**。
     *
     * <p>🔴 判据 = **存档自带的星球名**（`tags.rules` 里的 `planet:<名字>`，见 {@link MsavMeta#planet}；
     * 用户 2026-10-17：「**存档本身就有属于什么科技树啊**」）⇒ 该星球**科技树里的核心**，
     * 且只留「必须放在核心区」的那些（`CoreBlock.requiresCoreZone`，用户：「如果该核心不限制必须
     * 放在核心区上也要忽略」）。</p>
     *
     * <p>⚠️ 这条只管**原版两颗星球**（塞普罗 / 埃里克尔）：别的星球名返回 0，由调用方再问
     * {@link #coreSizeForTable}（模组星球，只认看得见的 JSON 核心）—— 两处都答不上来 ⇒ 不统计
     * （用户：「**整个科技中不包含核心**」就不统计 —— 读不到同样按"没有"处理）。</p>
     *
     * @return 3 / 4 / 5 / 6；**0 = 不统计**（星球认不出，或它的核心里没有一个必须放核心区）
     */
    public static int coreSizeFor(String planet) {
        boolean ere = PLANET_EREKIR.equals(planet);
        boolean ser = planet == null || planet.isEmpty() || PLANET_SERPULO.equals(planet);
        if (!ere && !ser) return 0;
        String[] names = ere ? CORES_EREKIR : CORES_SERPULO;
        int min = 0;
        for (String n : names) {
            int sz = vanillaCoreSize(n);
            if (sz <= 0) continue;
            if (min == 0 || sz < min) min = sz;
        }
        return min;
    }

    /**
     * 统计一张地图。{@code tiles} 必须是**完整地图**（不是 preview，见 {@link MapLoad#decodeFull}）。
     *
     * <p>不知道星球名（`tags` 里没写、或者不是塞普罗/埃里克尔）—— 用这条，边长按最小的一种算。</p>
     */
    public static Result analyze(MsavTiles.Tiles t, Table tab, Names nm) {
        return analyze(t, tab, nm, null);
    }

    /**
     * 这颗星球"算得上"的核心里最小的边长（**模组星球走这条**；0 = 一个都没有 ⇒ 不统计）。
     *
     * <p>判据照原版数据库自己的分类（用户：「原版不是有个核心数据库吗，那个东西好像本身就有分类」）：
     * 一条内容属于哪些星球由 `UnlockableContent.shownPlanets` 决定，`isOnPlanet` 的口径是
     * **空集合 = 所有星球都有**（`javap -c` 核过）。再叠上两条：
     * ① 只留 `requiresCoreZone == true` 的（不要求放核心区的核心随便摆，不该拿来算核心区）；
     * ② **必须读得到 `size`** —— "最多能摆几个"按核心边长网格对齐，不知道几×几就没有答案。</p>
     *
     * <p>🔴 2026-10-17 用户定调：「**不用非要兼容 VE 那个破问题了（毕竟代码模组是什么都能搞出来）**」
     * ⇒ 只认 **JSON 自己声明了 `type: CoreBlock`** 的方块（类定义看得见），且 `size` 也必须是 JSON 写的。
     * 代码/脚本建块（VE 的 core 在 `scripts/blocks.js` 里 `extend(CoreBlock, …)`，size 也在脚本里设）
     * ⇒ **看不见就不算**，那颗星球整条统计不做；不再为它加"有 requiresCoreZone 就当核心"、
     * "没写 size 就当 1×1"这类兜底（后者会让一片 147 格的核心区算出"147 个 1×1 核心"）。</p>
     */
    public static int coreSizeForTable(Iterable<Def> rows, String planet) {
        int min = 0;
        for (Def d : rows) {
            if (d == null || d.name == null) continue;
            // ★ 只认 **JSON 自己声明了 type: CoreBlock** 的方块（`isCore`）。
            //   名字里带 core 的兜底已经删掉：用户 2026-10-17「**用名字是最不靠谱的啊**」，
            //   而代码/脚本类模组（VE 是 JSON + JS + Java：`hasScripts:true` / `java:true`）
            //   核心的类在 dex 或 JS 里，我们看不见 ⇒ 不猜（那条星球就不统计）。
            if (!d.isCore) continue;
            if (!d.coreZoneOnly) continue;
            if (!d.shownPlanets.isEmpty() && !d.shownPlanets.contains("," + planet + ",")) continue;
            // 原版六种以硬编码为准（生成表里没有 size 列）；模组核心才用 JSON 的 size，**没写 = 不知道**
            int sz = vanillaCoreSize(d.name);
            if (sz <= 0) sz = d.size;
            if (sz <= 0) continue;
            if (min == 0 || sz < min) min = sz;
        }
        return min;
    }

    /**
     * 同上，外加**这张图属于哪颗星球**（`tags.rules` 里的 `planet:<名字>`，2026-10-17 用户：
     * 「**不对，不是区块名啊，存档本身就有属于什么科技树啊**」）。
     *
     * <p>语料 462 张：`planet:erekir` **169** 张、`planet:sun` 73、其余是模组星球；
     * **没有这个键的 114 张 = 塞普罗**（`Rules` 的默认值，游戏自己加载时也这么算）。</p>
     *
     * @param planet 星球名（`MsavMeta#planet`；空 = 缺键 = 塞普罗；陌生名字按"不知道"处理）
     */

    public static Result analyze(MsavTiles.Tiles t, Table tab, Names nm, String planet) {
        long t0 = System.nanoTime();
        Result r = new Result();
        if (t == null || !t.ok()) {
            r.error = "地图读不出来";
            return r;
        }
        if (tab == null) {
            r.error = "内容定义表读不出来";
            return r;
        }
        r.ok = true;
        r.width = t.width;
        r.height = t.height;
        r.cells = t.width * t.height;
        r.notes = new ArrayList<>(tab.notes);

        final int m = t.blockNames.size();
        final int n = r.cells;
        // ★ 预计算：每个 content id 的类别与遮挡类别。循环里**只有 int 数组**（§61.5：15.31 → 1.64 ms）
        //   category 用**位掩码**：一格可以同时是"可采地板"和"加成地板"
        //   （沙地既掉沙、又含水 —— 第 82 轮的样例输出里它两段都出现，这是**对的**，不是重复计数）
        byte[] cat = new byte[m];
        byte[] occl = new byte[m];              // 0 露天 1 可拆 2 永久 3 未知
        boolean[] wall = new boolean[m];        // 方块层：**这一格自己就是墙矿**（游戏 wallDrop 第一支）
        // ★ 2026-10-17「可建造格数」的三个预计算（口径见 {@link Buildable} 的类注释）
        boolean[] clear = new boolean[m];       // 方块层腾得出来：air / 建筑（能拆） / 石头（能直接压上去）
        boolean[] floorDeep = new boolean[m];   // 地板：深液体（单位会沉）⇒ 一般建筑放不上去
        boolean[] floorPlace = new boolean[m];  // 地板：允许在上面放东西（placeableOn）
        // ★ 「核心区」那个地板的 id（游戏里 `core-zone`，bundle 名就叫「核心区」）——
        //   2026-10-17 用户：「核心区是一个专门的地板啊」。
        boolean[] coreZone = new boolean[m];

        Def[] defs = new Def[m];
        int airId = t.airId();
        for (int id = 0; id < m; id++) {
            String name = t.blockNames.get(id);
            Def d = tab.row(name);
            defs[id] = d;
            coreZone[id] = "core-zone".equals(name);
            if (d == null) {
                occl[id] = (byte) ("air".equals(name) ? 0 : 3);
                continue;
            }
            if (d.isOre) cat[id] |= (byte) (d.wallOre ? ORE_WALL : ORE);
            // ★ 方块层里**自己就是墙矿**的方块（`graphitic-wall` 一类，判据见 wallHost）：
            //   它落在**方块层**而不是矿层 ⇒ 只标类别不够，循环里要单独计数。
            wall[id] = wallHost(d);
            if (d.isFloor) {                // 两条**独立**的判据（照 Occ3）：可采地板看掉落物、加成地板看属性/移速/伤害
                if (!d.itemDrop.isEmpty() && !d.isOre) cat[id] |= MINE_FLOOR;
                if (d.bonus()) cat[id] |= BONUS_FLOOR;
            }
            occl[id] = (byte) (d.isAir() ? 0 : d.removable() ? 1 : 2);
            // ★ 可建造：`synthetic` 就是游戏的 `hasBuilding()`（= update || destructible）⇒ 那是座建筑、
            //   地图加载后会变成真建筑、拆掉就空出来；`alwaysReplace` = 石头一类，游戏允许直接压上去。
            clear[id] = d.isAir() || d.synthetic || d.alwaysReplace;
            floorDeep[id] = d.deep;
            floorPlace[id] = d.placeableOn;
        }

        // 计数：[类别][遮挡][id]
        int[][] cOre = new int[4][m], cWall = new int[4][m], cFloor = new int[4][m], cBonus = new int[4][m];
        int[] blocker = new int[m];
        // ★ 矿层墙矿里**按底下的墙算**的那些格（按矿 id 数；见 `Row.priority` 的长注释）
        int[] prioOre = new int[m];
        // ★ 可采地板里**上面有矿 ⇒ 按上面的矿算**的那些格（按地板 id 数；同上一套优先级）
        int[] prioFloor = new int[m];
        int[] unkOreId = new int[m], unkFloorId = new int[m];
        // ★ 「地板不让建」那桶按**地板 id** 数（界面那行要说清楚是哪块地板，见 Buildable#floorKinds）
        int[] noPlaceId = new int[m];

        // ★ 核心区里"能建"的格（给"最多能摆几个核心"用；只有核心区那几百格会被置 true）
        boolean[] usable = new boolean[n];
        final short[] fl = t.floors, ov = t.ores, bl = t.blocks;
        final int tw = t.width, th = t.height;
        for (int i = 0; i < n; i++) {
            int o = ov[i], f = fl[i], b = bl[i];
            // ★ 每格的遮挡类别（**地矿 / 地板**用）：0 露天 1 可拆 2 永久 3 未知
            int oc = (b >= 0 && b < m) ? occl[b] : 3;
            Def db = (b >= 0 && b < m) ? defs[b] : null;
            // ★★ 墙矿（口径见类注释）：游戏 `Tile.wallDrop()` 两条前置
            //   ① 方块层**自己就带掉落** ⇒ 这一格是墙矿（优先，矿物层那支不再计）
            //   ② 矿层 `wallOre` 且方块**实心、不是 synthetic** ⇒ 矿层那支墙矿
            //      （方块是 air / 建筑 / 玩家墙 / 认不出 ⇒ 落回**地矿**）
            boolean blockWall = b >= 0 && b < m && wall[b];
            boolean hostCounts = db == null || (db.solid && !db.synthetic);
            boolean hiddenOre = false, mine = false;
            // ★★ 这一格的**矿层是矿**（地矿或墙矿）—— 游戏 `Tile.drop()` 里**矿层优先于地板**：
            //    if(overlay != air && overlay.itemDrop != null) return overlay.itemDrop;
            //    else                                            return floor.itemDrop;
            //    ⇒ 上面有矿的地板，钻头采到的是**矿**，不是地板那点掉落（用户 2026-10-16 指出的，
            //      并明确「这个也算做优先级问题」）。⇒ 那格不再算「可采地板」，只记一格"按上面的矿算"。
            boolean oreOverlay = false;
            if (o >= 0 && o < m && o != airId) {
                int c = cat[o];
                if ((c & ORE) != 0) {                       // 地矿：走原有遮挡口径
                    cOre[oc][o]++;
                    hiddenOre = true;
                    oreOverlay = true;
                } else if ((c & ORE_WALL) != 0) {           // 矿层里的墙矿
                    oreOverlay = true;
                    if (blockWall) {
                        // ★★ 这一格**底下的墙自己就是墙矿**（石墨墙一类）⇒ 按**底下的墙**计
                        //    （下面方块层那支会算它），而上面这层墙矿**不是"能采"** ——
                        //    游戏 `wallDrop()` 只返回方块那支的掉落，墙钻在这格采到的是底下那面墙
                        //    （2026-10-16 用户定的口径）。⚠️ 与"四周都是墙"分开记，原因不同。
                        //    🔴 用户同一天纠正过措辞：这是**优先级**问题，不是"被墙压住"/"遮挡"。
                        prioOre[o]++;
                    } else if (hostCounts) {
                        cWall[wallReachable(bl, tw, th, i, db) ? 0 : 2][o]++;
                    } else {                                // 假墙矿 / 建筑上 / 玩家墙上 ⇒ 地矿
                        cOre[oc][o]++;
                        hiddenOre = true;
                    }
                } else if (defs[o] == null) {
                    unkOreId[o]++;
                }
            }
            // 方块层里**自己就是墙矿**的方块：只要这一格有它，就算一格
            // ⚠️ 与矿层那支**不再互斥**（2026-10-16 用户定）：矿层那支改成记"按底下的墙算"（prioOre），
            //    两处含义不同（方块层 = 那格的资源；矿层 = 这一格的矿按优先级让给了底下那面墙）。
            if (blockWall) {
                cWall[wallReachable(bl, tw, th, i, db) ? 0 : 2][b]++;
            }
            if (f >= 0 && f < m && f != airId) {
                int c = cat[f];
                if ((c & MINE_FLOOR) != 0) {
                    if (oreOverlay && oc <= 1) {
                        // ★★ **矿层 > 地板**（与"方块 > 矿层"同一套优先级，用户 2026-10-16）：
                        //    这一格钻头采到的是上面的矿 ⇒ 不算"可采地板"，只记一格"按上面的矿算"。
                        //    ⚠️ 不设 mine ⇒ 也不进「挡住资源的方块」（那格的损失算在矿那边了）。
                        //
                        // 🔴 **只在"这格钻得到"时才谈优先级**（用户 2026-10-16 指出的）：
                        //    方块是**拆不掉的墙**（oc=2）或**认不出**（oc=3）时，钻头根本进不去
                        //    ⇒ 地板是被**挡住**的，该记「在墙下 / 未知」，而不是"让给了上面的矿"
                        //    —— 否则会写成"按上面的矿算"，而上面那份矿自己也拿不到（自相矛盾）。
                        prioFloor[f]++;
                    } else {
                        cFloor[oc][f]++;
                        mine = true;
                    }
                }
                // 加成地板**不受影响**：属性（含水/含油/高温…）由泵一类读**地板**，与钻头采什么无关。
                if ((c & BONUS_FLOOR) != 0) {
                    cBonus[oc][f]++;
                }
                if (c == 0 && defs[f] == null) {
                    unkFloorId[f]++;
                }
            }
            // 永久遮挡者：只统计它压住了**地矿或可采地板**的那些格（那才是"拿不到"的损失）。
            // 🔴 墙矿**不算**：它的宿主墙不是障碍物 —— 那格的资源就是它自己；墙矿"拿不到"
            //    由墙矿段的「能采 / 被墙遮挡」表达（旧实现把 112,207 格宿主墙也列成"挡住资源的方块"，
            //    真机上与墙矿段同屏自相矛盾）。
            if (oc == 2 && b >= 0 && b < m && (hiddenOre || mine)) blocker[b]++;
            // ★★ 可建造（一般建筑）—— 六桶，加起来必须等于总格数（见 {@link Buildable}）。
            //    **方块层 > 地板层**：墙正好压在深液体上时算墙的账；认不出的单独一桶、不硬猜。
            boolean bKnown = b >= 0 && b < m && (b == airId || defs[b] != null);
            boolean fKnown = f >= 0 && f < m && defs[f] != null;
            if (!bKnown || !fKnown) {
                r.buildable.unknown++;
            } else if (!clear[b]) {
                r.buildable.walled++;
            } else if (floorDeep[f]) {
                r.buildable.deep++;
            } else if (!floorPlace[f]) {
                r.buildable.floorBlocked++;
                noPlaceId[f]++;
            } else if (b == airId) {
                r.buildable.free++;
            } else {
                r.buildable.cleared++;
            }
            // ★ 「核心区」（`core-zone` 地板）：整片面积 + 其中**能建**的格
            //   （"能建"的判据与上面那条链完全一样；给后面的"最多能摆几个核心"用）。
            if (f >= 0 && f < m && coreZone[f]) {
                r.core.zone++;
                if (b >= 0 && b < m && clear[b] && !floorDeep[f] && floorPlace[f]) {
                    usable[i] = true;
                    r.core.usable++;
                }
            }

        }

        build(r.ores, cOre, t.blockNames, defs, nm, false, false, tab.itemNames, false, null);
        build(r.oreWalls, cWall, t.blockNames, defs, nm, false, false, tab.itemNames, true, prioOre);
        build(r.floors, cFloor, t.blockNames, defs, nm, true, false, tab.itemNames, false, prioFloor);
        build(r.bonuses, cBonus, t.blockNames, defs, nm, false, true, tab.itemNames, false, null);

        // ★ 「地板不让建」按**地板种类**分开：界面那行写「太空地板（放不了）」，而不是一句"地板不让建"
        //   （用户 2026-10-17：「这个地板不让建是啥啊」→「总感觉说法有点奇怪」）。
        //   这一桶只统计认得出的地板 ⇒ 名字一定拿得到；多种时界面走兜底标题 + 副行列名单。
        for (int id = 0; id < m; id++) {
            if (noPlaceId[id] <= 0) continue;
            Def d = defs[id];
            r.buildable.floorKinds.add(new Buildable.Kind(
                    blockLabel(nm, t.blockNames.get(id), d, t.blockNames.get(id)), noPlaceId[id]));
        }
        Collections.sort(r.buildable.floorKinds, new Comparator<Buildable.Kind>() {
            @Override public int compare(Buildable.Kind a, Buildable.Kind b) {
                if (a.tiles != b.tiles) return b.tiles - a.tiles;
                return a.label.compareTo(b.label);
            }
        });

        // ★ 核心区里最多能摆几个核心（不重叠；每块核心区各按核心边长网格对齐，见 {@link Core}）
        // 边长 = **该星球最小的核心**（塞普罗 3×3 / 埃里克尔 4×4，见 Core#size）。
        // planet = null ⇒ 调用方没给（没读过 meta / 单测），算"没线索"；
        // planet = "" ⇒ **存档没写这个键 = 塞普罗**（`Rules` 的默认值，游戏自己加载时也是这个口径）。
        int hint = planet == null ? 0 : coreSizeFor(planet);
        // ★ 模组星球：原版那六种答不上来 ⇒ 按内容表里**看得见的 JSON 核心**算（核心 + 星球归属 + size）。
        //   🔴 读不到就不统计（不为代码/脚本类模组兜底）—— 用户 2026-10-17：
        //   「不用非要兼容 VE 那个破问题了（毕竟代码模组是什么都能搞出来）」。
        if (hint == 0 && planet != null && !planet.isEmpty()) hint = coreSizeForTable(tab.byName.values(), planet);
        if (hint != 0) {
            r.core.size = hint;
            r.core.basis = Core.BASIS_PLANET;
        } else {
            // ★ 0 = 这条统计不适用（模组星球读不到它的核心 / 它的核心不要求放核心区）⇒ 界面整张卡不出现
            r.core.size = Core.SIZE_SER;
            r.core.basis = Core.BASIS_DEFAULT;
            r.core.skip = true;
        }
        r.core.max = packCores(usable, tw, th, r.core.size);

        // 永久遮挡者 top
        List<Row> bs = new ArrayList<>();
        for (int id = 0; id < m; id++) {
            if (blocker[id] <= 0) continue;
            Row row = new Row();
            Def d = defs[id];
            row.label = blockLabel(nm, t.blockNames.get(id), d, t.blockNames.get(id));
            row.internals.add(t.blockNames.get(id));
            row.buried = blocker[id];
            row.total = blocker[id];
            row.source = d == null ? "认不出" : d.source;
            row.origin = d == null ? ORIGIN_UNKNOWN : d.origin;
            bs.add(row);
        }
        sort(bs);
        for (int i = 0; i < bs.size() && i < 8; i++) r.blockers.add(bs.get(i));

        // 认不出的内容
        for (int id = 0; id < m; id++) {
            if (unkOreId[id] + unkFloorId[id] <= 0) continue;
            Unk u = new Unk();
            u.name = t.blockNames.get(id);
            u.ore = unkOreId[id];
            u.floor = unkFloorId[id];
            r.unknowns.add(u);
        }
        r.unkOre = sum(unkOreId);
        r.unkFloor = sum(unkFloorId);
        r.unkBonus = 0;
        sortUnk(r.unknowns);
        r.millis = (System.nanoTime() - t0) / 1000000L;
        r.micros = (System.nanoTime() - t0) / 1000L;
        return r;
    }

    /**
     * 在 {@code usable} 标记的格子里，最多能摆几个 k×k 的正方形（**不重叠**）。
     *
     * <p>做法：按**连通块**分开（一块核心区 = 一个降落区），每块取它自己的外框，在 9 种网格对齐
     * （左上角 x%k / y%k）里各数一遍、取最多的那种；各块相加。
     * 每块内部按同一对齐摆 ⇒ 同一块的格子互不重叠；不同块离得远 ⇒ 也不会重叠。</p>
     *
     * <p>⚠️ 结果是**摆得出来的数**，不是理论最优（正方形装箱的精确最大值是 NP-hard）——
     * 矩形块上它恰好等于 ⌊W/k⌋·⌊H/k⌋，不规则块上可能偏小。界面只说"最多能摆"，
     * 别写成"理论上限"（`Core` 的类注释里有同一条纪律）。</p>
     */
    static int packCores(boolean[] usable, int w, int h, int k) {
        int n = w * h;
        int[] stack = null;
        boolean[] seen = null;
        int total = 0;
        for (int i = 0; i < n; i++) {
            if (!usable[i]) continue;
            if (seen == null) {                 // 这张图没有核心区 ⇒ 一次都不分配
                seen = new boolean[n];
                stack = new int[n];
            }
            if (seen[i]) continue;
            int minX = w, minY = h, maxX = -1, maxY = -1;
            int sp = 0;
            stack[sp++] = i;
            seen[i] = true;
            while (sp > 0) {
                int cur = stack[--sp];
                int x = cur % w, y = cur / w;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                if (x > 0 && usable[cur - 1] && !seen[cur - 1]) { seen[cur - 1] = true; stack[sp++] = cur - 1; }
                if (x < w - 1 && usable[cur + 1] && !seen[cur + 1]) { seen[cur + 1] = true; stack[sp++] = cur + 1; }
                if (y > 0 && usable[cur - w] && !seen[cur - w]) { seen[cur - w] = true; stack[sp++] = cur - w; }
                if (y < h - 1 && usable[cur + w] && !seen[cur + w]) { seen[cur + w] = true; stack[sp++] = cur + w; }
            }
            int best = 0;
            for (int ox = 0; ox < k; ox++) {
                for (int oy = 0; oy < k; oy++) {
                    int c = 0;
                    for (int y = minY + oy; y + k - 1 <= maxY; y += k) {
                        for (int x = minX + ox; x + k - 1 <= maxX; x += k) {
                            if (fits(usable, w, x, y, k)) c++;
                        }
                    }
                    if (c > best) best = c;
                }
            }
            total += best;
        }
        return total;
    }

    private static boolean fits(boolean[] usable, int w, int x, int y, int k) {
        for (int yy = 0; yy < k; yy++) {
            int row = (y + yy) * w;
            for (int xx = 0; xx < k; xx++) {
                if (!usable[row + x + xx]) return false;
            }
        }
        return true;
    }

    /**
     * **方块**的显示名：① 内容 JSON 里的 `localizedName`（最高）② bundle ③ 内部名的可读化。
     *
     * 依据：`ContentParser` 把 JSON 的 `localizedName` 赋给 `UnlockableContent.localizedName`
     * （构造器先按 bundle 取名、JSON 再覆盖）⇒ 模组把中文写在文件里（frost-industry）时，
     * 只认 bundle 就会显示成 `Quartz Deposit` 这种可读化形式。
     */
    static String blockLabel(Names nm, String internal, Def d, String tableName) {
        if (d != null && d.localizedName != null && !d.localizedName.isEmpty()) return d.localizedName;
        String s = nm == null ? "" : nm.block(tableName == null ? internal : tableName);
        if (s != null && !s.isEmpty()) return s;
        // ★ JSON 的 `name:`（游戏会把它注入 bundle 当显示名，见 {@link Def#jsonName}）
        if (d != null && d.jsonName != null && !d.jsonName.isEmpty()) return d.jsonName;
        return pretty(internal);
    }

    /**
     * **掉落物/物品的显示名** —— 顺序**照抄游戏**：先 `<模组前缀>-<原样>`，再原样。
     *
     * 依据（v160.4 `ContentParser$2` 字节码）：模组 JSON 里的内容引用先按
     * `currentMod.name + "-" + name` 查，查不到才按原样查。
     * ⇒ 模组矿写 `itemDrop: aluminium`，游戏真正掉的是 **`ve-aluminium`**，
     *   而模组自己的译文键正是 `item.ve-aluminium.name`（实测 VE：76 条 `item.*` 译文）。
     * ★ 每个候选键都**先看内容 JSON 里的 `localizedName`、再看 bundle** —— 因为游戏是
     *   "先按这个键定到某个内容，再用那个内容的名字"，而内容的名字以 JSON 优先
     *   （`frost-industry` 的物品：`item.quartz` 无译文，但 `quartz.hjson` 里写着「石英」）。
     *
     * @return 显示名；两边都查不到返回空串（调用方退回方块名或 {@link #pretty}）
     */
    static String itemLabel(Names nm, Def d, Map<String, String> itemNames) {
        if (d == null) return "";
        String raw = d.itemDrop == null ? "" : d.itemDrop.trim();
        if (raw.isEmpty()) return "";
        String[] keys = d.prefix == null || d.prefix.isEmpty()
                ? new String[]{raw}
                : new String[]{d.prefix + "-" + raw, raw};
        for (String k : keys) {
            if (itemNames != null) {
                String v = itemNames.get(k);
                if (v != null && !v.isEmpty()) return v;
            }
            if (nm != null) {
                String v = nm.item(k);
                if (v != null && !v.isEmpty()) return v;
            }
        }
        return "";
    }

    /**
     * **可抽液体**的显示名 —— 与 {@link #itemLabel} 同一条解析顺序：先 `<模组前缀>-<原样>`，再原样。
     *
     * 依据同一条（`ContentParser` 解析内容引用时先补 `currentMod.name + "-"`）：模组地板写
     * `liquidDrop: 02b-04-miasma`，游戏真正抽的是 **`exoprosopa-02b-04-miasma`**，
     * 而译文键正是 `liquid.exoprosopa-02b-04-miasma.name`（实测汉化包给的是「瘴液」）
     * ⇒ 只按原样查就会印出「可抽 02b-04-miasma」。
     *
     * @return 显示名；查不到返回空串（调用方退回内部名）
     */
    static String liquidLabel(Names nm, Def d) {
        if (d == null || nm == null) return "";
        String raw = d.liquidDrop == null ? "" : d.liquidDrop.trim();
        if (raw.isEmpty()) return "";
        String[] keys = d.prefix == null || d.prefix.isEmpty()
                ? new String[]{raw}
                : new String[]{d.prefix + "-" + raw, raw};
        for (String k : keys) {
            String v = nm.liquid(k);
            if (v != null && !v.isEmpty()) return v;
        }
        return "";
    }

    /**
     * 资源**类别位掩码**（一格可以同时是"可采地板"和"加成地板"）。
     * ⚠️ 只用于**矿层**：`build()` 靠 `ORE_WALL` 决定「（墙）」后缀，方块层那支自己判（见 {@link #wallHost}）。
     */
    static final int ORE = 1, ORE_WALL = 2, MINE_FLOOR = 4, BONUS_FLOOR = 8;

    /**
     * 这个方块**自己就是墙矿**（游戏 `Tile.wallDrop()` 的第一支）：实心 + 自带掉落 + 不是矿。
     *
     * <p>原版里只有 `graphitic-wall`（石墨，实测全游戏仅此 1 个），但**模组一样接得住**
     * （用户 2026-10-16：「如果有人注册的类似石墨墙的东西」；语料里真有
     * `exoprosopa-bethinecobalt`）。多格的 `*-wall-large` 不吃这条（实测 `itemDrop` 为空）。</p>
     *
     * <p>⚠️ 与游戏**有意差一处**：游戏只看 `block.solid &amp;&amp; block.itemDrop != null`，
     * 不排除矿类；可矿石类方块出现在**方块层**是编辑器/游戏都写不出来的东西（实测 462 张语料里 0 格），
     * 真出现了也会让同一样东西在地矿/墙矿两段各报一次 ⇒ 这里加 `!isOre`。</p>
     */
    static boolean wallHost(Def d) {
        return d != null && !d.isOre && d.solid && !d.itemDrop.isEmpty();
    }

    /** 这一行是**矿层**那支墙矿（游戏第二支的原料）：`isOre && wallOre` */
    static boolean wallOreKind(Def d) {
        return d != null && d.isOre && d.wallOre;
    }

    /**
     * 这一格墙矿**拿不拿得到**（墙矿那一支专用的口径，**不用**露天/可拆/永久那套——
     * 那套说的是"矿层被什么压着"，而墙矿本来就长在墙里）：
     *
     * <ol>
     *   <li>宿主方块自己**可拆** ⇒ 拿得到（拆掉就成假墙矿，地钻能采；2026-10-04 定的"可拆遮挡=能采"）；</li>
     *   <li>否则看**上下左右有没有空位**（摆得下墙钻）⇒ 拿得到。</li>
     * </ol>
     *
     * @param host 宿主方块（矿层那支 = 承载它的墙；方块层那支 = 它自己）—— 认不出时传 null
     */
    static boolean wallReachable(short[] blocks, int w, int h, int i, Def host) {
        if (host != null && host.removable()) return true;
        return anyNeighborOpen(blocks, w, h, i);
    }

    /**
     * 这一格的**上下左右**里，有没有"没有墙"的格（用户 2026-10-16 定的墙矿口径）。     *
     * <p>「没墙」= 该格方块层是 air —— 也就是**有空位摆机器**。
     * 用于区分「墙矿（能挖）」与「被墙遮挡的墙矿（四邻全是墙，挖不到）」。</p>
     *
     * <p>⚠️ **越界算"有墙"**（用户 2026-10-16 明确：「越界肯定算有墙啊」）——
     * 地图外没有空位可摆机器，所以边缘那圈墙矿不该因为"外面是空的"而被判成能挖。</p>
     */
    static boolean anyNeighborOpen(short[] blocks, int w, int h, int i) {
        int x = i % w, y = i / w;
        if (x > 0 && isAirAt(blocks, i - 1)) return true;
        if (x < w - 1 && isAirAt(blocks, i + 1)) return true;
        if (y > 0 && isAirAt(blocks, i - w)) return true;
        if (y < h - 1 && isAirAt(blocks, i + w)) return true;
        return false;               // 四邻都是墙 / 出界 ⇒ 视为"四邻全是墙"
    }

    private static boolean isAirAt(short[] blocks, int i) {
        int b = blocks[i] & 0xFFFF;
        return b == 0;              // blockNames[0] 恒为 air（MsavTiles 的约定，见 airId()）
    }

    /**
     * @param wallTab 这一栏是不是「墙矿」栏 —— 只有它会走"矿层墙矿"的整名模板。
     *                计数本身已经按格分好了（非墙格上的墙矿进 `cOre`），这里只管取名：
     *                **矿层**那支 = 掉落物名 + 「（墙）」；**方块层**那支 = 方块自己的名字。
     * @param priorityOrNull 矿层墙矿里「按底下的墙算」的格数（按矿 id；见 {@link Row#priority}）。
     *                     只有墙矿栏需要它，别的栏传 `null`。它**计入 total、不计入 reachable**。
     */
    private static void build(List<Row> out, int[][] c, List<String> names, Def[] defs, Names nm,
                             boolean floor, boolean bonus, Map<String, String> itemNames,
                             boolean wallTab, int[] priorityOrNull) {
        Map<String, Row> byLabel = new LinkedHashMap<>();
        for (int id = 0; id < c[0].length; id++) {
            int prio = priorityOrNull == null ? 0 : priorityOrNull[id];
            int total = c[0][id] + c[1][id] + c[2][id] + c[3][id] + prio;
            if (total <= 0) continue;
            String internal = names.get(id);
            Def d = defs[id];
            String label, drop = "", attrs = "", liquid = "";
            if (floor) {
                label = blockLabel(nm, internal, d, internal);
                if (d != null && !d.itemDrop.isEmpty()) {
                    // ★ 掉落物名走游戏那条解析顺序（`<模组前缀>-<短名>` → 短名）
                    drop = itemLabel(nm, d, itemNames);
                    if (drop == null || drop.isEmpty()) drop = pretty(d.itemDrop);
                }
            } else if (bonus) {
                label = blockLabel(nm, internal, d, internal);
                attrs = attrWords(d, nm);
                // ★ 「可抽 X」（2026-10-17 用户：「括号标注一下液体可采」）—— 取不到译名退回内部名
                if (d != null && !d.liquidDrop.isEmpty()) {
                    String liq = liquidLabel(nm, d);
                    liquid = liq.isEmpty() ? d.liquidDrop : liq;
                }
            } else {
                // 矿：照 OreBlock 的口径 = 掉落物名（`OreBlock` 构造器里 `localizedName = item.localizedName`，
                // 字节码已核）；认不出来就退回方块名
                String base;
                if (wallHost(d)) {
                    // ★ **方块层那一支**（石墨墙一类）：名字用**方块自己的名字**（`graphitic-wall` ⇒「石墨墙」），
                    //   不是掉落物名。判据上它跟 OreBlock 无关，套「掉落物名+（墙）」会印出
                    //   「石材（墙）」（`stone-cliff` 那种能拆的道具）—— 2026-10-16 审计抓的。
                    base = blockLabel(nm, internal, d, internal);
                } else if (d == null || d.itemDrop.isEmpty()) {
                    base = blockLabel(nm, internal, d, internal);
                } else {
                    base = itemLabel(nm, d, itemNames);
                    if (base == null || base.isEmpty()) base = blockLabel(nm, internal, d, internal);
                }
                if (base == null || base.isEmpty()) base = pretty(internal);
                label = base;
                // ★ 「（墙）」只给**矿层那一支**（照 OreBlock 口径 = 掉落物名 + 后缀）：
                //   假墙矿（`ore-wall-*` 摆在非墙格）归**地矿**栏 ⇒ 不带；
                //   方块层那支用方块自己的名字（「石墨墙」）⇒ 再加「（墙）」就重复了。
                if (wallTab && wallOreKind(d) && nm != null) label = nm.wallName(base);
            }
            Row row = byLabel.get(label);
            if (row == null) {
                row = new Row();
                row.label = label;
                row.drop = drop;
                row.attrs = attrs;
                row.liquid = liquid;
                row.source = d == null ? "认不出" : d.source;
                row.origin = d == null ? ORIGIN_UNKNOWN : d.origin;
                byLabel.put(label, row);
            }
            row.internals.add(internal);
            row.total += total;
            row.open += c[0][id];
            row.loose += c[1][id];
            row.buried += c[2][id];
            row.unknown += c[3][id];
            row.priority += prio;
        }
        out.addAll(byLabel.values());
        sort(out);
    }

    /**
     * 属性键 → 词（`water=-0.3;oil=0.3;` ⇒ 「含水 含油」）。
     *
     * <p>★ 没有词条的键**不显示**（2026-12-11）：原来认不出就把键名原样拼上，模组自定义属性
     * （exoprosopa 的 `elixir` / `tantraf`）会印成「（蒸汽 elixir tantraf）」——
     * 用户要的是"这地板有什么加成"，一堆内部键名只是噪声。词条表在界面层（`ms_attr_*`）。</p>
     */
    static String attrWords(Def d, Names nm) {
        if (d == null || d.attributes.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String kv : d.attributes.split(";")) {
            if (kv.isEmpty()) continue;
            String k = kv.split("=")[0].trim();
            if (k.isEmpty()) continue;
            String w = nm == null ? "" : nm.attr(k);
            // 认不出 ⇒ Names 的实现会原样返回键名（见 Names#attr 约定），这种一律不收
            if (w == null || w.isEmpty() || w.equals(k)) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(w);
        }
        return sb.toString();
    }

    /** 排序：可采格数降序 → 总格数降序 → 名字。**可采**优先，因为那才是用户要的数 */
    static void sort(List<Row> rows) {
        Collections.sort(rows, new Comparator<Row>() {
            @Override public int compare(Row a, Row b) {
                if (a.reachable() != b.reachable()) return b.reachable() - a.reachable();
                if (a.total != b.total) return b.total - a.total;
                return a.label.compareTo(b.label);
            }
        });
    }

    static void sortUnk(List<Unk> rows) {
        Collections.sort(rows, new Comparator<Unk>() {
            @Override public int compare(Unk a, Unk b) {
                if (a.total() != b.total()) return b.total() - a.total();
                return a.name.compareTo(b.name);
            }
        });
    }

    /** 一类资源的总格数（`what` = SUM_*；`SUM_PRIORITY` 只对墙矿栏有意义，见 {@link Row#priority}） */
    public static int sum(List<Row> rows, int what) {
        int s = 0;
        for (Row r : rows) {
            s += what == 0 ? r.total : what == 1 ? r.reachable() : what == 2 ? r.buried
                    : what == 3 ? r.unknown : r.priority;
        }
        return s;
    }

    public static final int SUM_TOTAL = 0, SUM_REACH = 1, SUM_BURIED = 2, SUM_UNKNOWN = 3, SUM_PRIORITY = 4;

    private static int sum(int[] a) {
        int s = 0;
        for (int v : a) s += v;
        return s;
    }

    // ══ 六、极小的 JSON 读取器 ═══════════════════════════════════════════════

    /**
     * 只吃 {@link Hjson#toJsonText} 的产物（**标准 JSON**）的极小读取器。
     *
     * ★ 为什么不用 `org.json`：那会让本类**在 PC 上跑不起来**（android.jar 里是 stub，
     *   一调就抛 `Stub!`）⇒ "拿 460 个语料 + 17 个真模组在 PC 上逐格对照"这条验收就没了。
     *   自带的代价只有这一百行，换的是**同一条代码路径能在 PC 上被验**。
     */
    static final class Json {
        private final String s;
        private int i;

        private Json(String s) {
            this.s = s;
        }

        static Object parse(String text) {
            Json j = new Json(text == null ? "" : text);
            j.ws();
            Object v = j.value();
            return v;
        }

        private void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        private Object value() {
            ws();
            if (i >= s.length()) throw new IllegalArgumentException("JSON 提前结束");
            char c = s.charAt(i);
            if (c == '{') return obj();
            if (c == '[') return arr();
            if (c == '"') return str();
            if (s.startsWith("true", i)) {
                i += 4;
                return Boolean.TRUE;
            }
            if (s.startsWith("false", i)) {
                i += 5;
                return Boolean.FALSE;
            }
            if (s.startsWith("null", i)) {
                i += 4;
                return null;
            }
            return num();
        }

        private Map<String, Object> obj() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++;                                   // {
            ws();
            if (i < s.length() && s.charAt(i) == '}') {
                i++;
                return m;
            }
            while (i < s.length()) {
                ws();
                String k = s.charAt(i) == '"' ? str() : bare();
                ws();
                if (i >= s.length() || s.charAt(i) != ':') throw new IllegalArgumentException("缺冒号");
                i++;
                Object v = value();
                m.put(k, v);
                ws();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == '}') {
                    i++;
                    return m;
                }
                throw new IllegalArgumentException("对象没收尾");
            }
            throw new IllegalArgumentException("对象提前结束");
        }

        private List<Object> arr() {
            List<Object> l = new ArrayList<>();
            i++;                                   // [
            ws();
            if (i < s.length() && s.charAt(i) == ']') {
                i++;
                return l;
            }
            while (i < s.length()) {
                l.add(value());
                ws();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == ']') {
                    i++;
                    return l;
                }
                throw new IllegalArgumentException("数组没收尾");
            }
            throw new IllegalArgumentException("数组提前结束");
        }

        private String str() {
            StringBuilder sb = new StringBuilder();
            i++;                                   // "
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c != '\\') {
                    sb.append(c);
                    continue;
                }
                if (i >= s.length()) break;
                char e = s.charAt(i++);
                switch (e) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'u':
                        if (i + 4 <= s.length()) {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        break;
                    default: sb.append(e); break;
                }
            }
            throw new IllegalArgumentException("字符串没收尾");
        }

        private String bare() {
            int st = i;
            while (i < s.length() && s.charAt(i) != ':' && s.charAt(i) != ',' && s.charAt(i) != '}') i++;
            return s.substring(st, i).trim();
        }

        private Object num() {
            int st = i;
            while (i < s.length() && "+-.eE0123456789".indexOf(s.charAt(i)) >= 0) i++;
            String v = s.substring(st, i);
            try {
                if (v.indexOf('.') < 0 && v.indexOf('e') < 0 && v.indexOf('E') < 0) {
                    return Long.valueOf(Long.parseLong(v));
                }
                return Double.valueOf(Double.parseDouble(v));
            } catch (Throwable t) {
                return v;
            }
        }
    }
}
