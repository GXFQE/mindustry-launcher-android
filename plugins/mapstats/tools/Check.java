package io.mdt.plugins.mapstats.core;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 插件侧自检：**纯 Java，PC 上跑**（`plugins/mapstats/build.sh check`）。
 *
 * <p>为什么在这里：F21 的解析/统计/导出已经从宿主搬进插件（第 188~190 轮），宿主那份
 * 自检测的是宿主的拷贝。插件这一份**必须有自己的尺子** —— 否则改插件里的核心类时，
 * 宿主的自检全绿而插件已经坏了。</p>
 *
 * <p>覆盖面：内容表、统计口径（矿 / 墙矿 / 地板 / 加成 / 可建造 / 核心区 + 星球）、
 * 导出（单张 JSON 文档 / 多张 JSONL / 简洁模式 / 声明瘦身）、模组内容叠加、译名兜底。
 * ⚠️ 不含：真机才有的东西（`Context`、SAF、版本 APK 的 bundle）—— 那些由宿主自检与真机验收管。</p>
 */
public final class Check {

    private static int pass;
    private static final List<String> fails = new ArrayList<>();

    private static void ok(boolean cond, String msg) {
        if (cond) {
            pass++;
        } else {
            fails.add(msg);
        }
    }

    public static void main(String[] args) {
        vanilla();
        coreZone();
        exportDoc();
        exportBatch();
        overlay();
        names();
        picks();
        System.out.println("== mapstats check: " + pass + " passed, " + fails.size() + " failed ==");
        for (String f : fails) System.out.println("  FAIL  " + f);
        if (!fails.isEmpty()) System.exit(1);
    }

    // ---- ⑧ 按统计排序 / 筛选（第 281 轮） ------------------------------------------

    private static void picks() {
        MapStats.Result r = new MapStats.Result();
        r.ok = true;
        MapStats.Row ore = new MapStats.Row();
        ore.internals.add("ore-thorium");
        ore.open = 10;
        ore.loose = 2;
        r.ores.add(ore);
        MapStats.Row wall = new MapStats.Row();
        wall.internals.add("ore-wall-tungsten");
        wall.open = 3;
        r.oreWalls.add(wall);
        MapStats.Row floor = new MapStats.Row();
        floor.open = 100;
        r.floors.add(floor);
        MapStats.Row bonus = new MapStats.Row();
        bonus.open = 999;
        r.bonuses.add(bonus);
        r.buildable.free = 60;
        r.buildable.cleared = 5;
        r.core.zone = 12;

        ok(StatsPick.reachTotal(r) == 115,
                "可采资源 = 矿石 12 + 矿墙 3 + 可采地板 100 = 115（加成地板 999 不算；实际 "
                        + StatsPick.reachTotal(r) + "）");
        ok(StatsPick.snap(r).oreCount("thorium") == 12
                        && StatsPick.snap(r).oreCount("tungsten") == 3
                        && StatsPick.snap(r).oreCount("copper") == 0,
                "含某矿按内部名匹配（ore-thorium / ore-wall-tungsten 都算；没有的矿不算）");
        ok(StatsPick.hasCore(r), "有核心区：zone > 0");
        MapStats.Result skip = new MapStats.Result();
        skip.ok = true;
        skip.core.zone = 99;
        skip.core.skip = true;
        ok(!StatsPick.hasCore(skip), "核心区统计不适用（skip）⇒ 不算「有核心区」");

        StatsPick.Snap a = StatsPick.snap(r);
        MapStats.Result r2 = new MapStats.Result();
        r2.ok = true;
        r2.buildable.free = 70;
        StatsPick.Snap b = StatsPick.snap(r2);
        ok(a.ok && a.build == 65 && b.build == 70,
                "能建格数 = Buildable.count()（65 / 70，实际 " + a.build + " / " + b.build + "）");
        ok(StatsPick.compare(StatsPick.SORT_REACH, a, "a", b, "b") < 0,
                "按可采资源：115 那张排在 0 那张前面");
        ok(StatsPick.compare(StatsPick.SORT_BUILD, a, "a", b, "b") > 0,
                "按能建格数：70 那张排在 65 那张前面（两个模式结论相反 = 尺子有分辨力）");
        StatsPick.Snap bad = new StatsPick.Snap();
        ok(StatsPick.compare(StatsPick.SORT_REACH, a, "a", bad, "z") < 0
                        && StatsPick.compare(StatsPick.SORT_REACH, bad, "a", a, "z") > 0,
                "读不出来的图：排序时垫底（两侧都比它靠前）");
        ok(StatsPick.compare(StatsPick.SORT_REACH, a, "same", StatsPick.snap(r), "same") == 0,
                "同分同标题 ⇒ 0（顺序稳定）");

        // ── 第 282 轮：每种矿各自多少格 + 按某矿排 + 选项列表 ──
        ok(a.oreCount("thorium") == 12 && a.oreCount("tungsten") == 3
                        && a.oreCount("copper") == 0 && bad.oreCount("thorium") == 0,
                "每种矿的可采格数：thorium 12 / tungsten 3（矿墙也算）/ 没有的 0 / 读不出来 0；"
                        + "实得 " + a.oreCount("thorium") + " / " + a.oreCount("tungsten"));
        // ── 第 295 轮（v36）：勾好几种矿 ⇒ 任一种采得到就算通过（"或"）──
        java.util.List<String> two = java.util.Arrays.asList("copper", "tungsten");
        ok(a.anyOre(two) && bad.anyOre(two) == false && a.anyOre(java.util.Arrays.asList("copper")) == false,
                "多选矿：{copper, tungsten} ⇒ 有钨就算通过；只有 copper 的（都没有）不算；读不出来不算");
        ok(!a.anyOre(new java.util.ArrayList<String>()),
                "多选矿：一个都没勾 ⇒ 不通过（宿主那边至少要求勾一个）");
        ok(a.ores.indexOf("ore-thorium:12") >= 0 && a.ores.indexOf("ore-wall-tungsten:3") >= 0,
                "缓存字段写成 `内部名:格数;…`（实际 " + a.ores + "）");
        MapStats.Row rich = new MapStats.Row();
        rich.internals.add("ore-thorium");
        rich.open = 500;
        MapStats.Result r3 = new MapStats.Result();
        r3.ok = true;
        r3.ores.add(rich);
        StatsPick.Snap c = StatsPick.snap(r3);
        ok(StatsPick.compareOre(a, "a", c, "c", "thorium") > 0
                        && StatsPick.compareOre(c, "c", a, "a", "tungsten") > 0,
                "按某矿排：钍 500 张在 12 张前面；换成钨则反过来（同一个选择器两种结论）");

        StatsPick.OreOptions opts = StatsPick.oreOptions(MapStats.vanilla(), fakeNames());
        boolean hasThorium = false, hasTungsten = false, labelsOk = opts.labels.length == opts.ids.length;
        for (int i = 0; i < opts.labels.length; i++) {
            if (opts.labels[i] == null || opts.labels[i].trim().isEmpty()) labelsOk = false;
            if ("thorium".equals(opts.ids[i])) hasThorium = true;
            if ("tungsten".equals(opts.ids[i])) hasTungsten = true;
        }
        ok(opts.labels.length > 0 && labelsOk && hasThorium && hasTungsten,
                "选项列表：从内容表推出「矿」的标签 + 短名（" + opts.labels.length
                        + " 种，含钍/钨；标签与短名一一对应）");
        ok(StatsPick.oreOptions(null, null).labels.length == 0,
                "没有内容表 ⇒ 空选项（不 NPE）");

        // ── 第 285 轮：按可建核心数排（与详情页「最多能摆 N 个核心」同一个数）──
        MapStats.Result few = new MapStats.Result();
        few.ok = true;
        few.core.zone = 40;
        few.core.max = 2;
        few.buildable.free = 10;
        MapStats.Result many = new MapStats.Result();
        many.ok = true;
        many.core.zone = 90;
        many.core.max = 6;
        StatsPick.Snap sf = StatsPick.snap(few);
        StatsPick.Snap sm = StatsPick.snap(many);
        ok(sf.cores == 2 && sm.cores == 6,
                "核心数快照 = Core.max（2 / 6，实际 " + sf.cores + " / " + sm.cores + "）");
        ok(StatsPick.compare(StatsPick.SORT_CORES, sm, "m", sf, "f") < 0
                        && StatsPick.compare(StatsPick.SORT_REACH, sm, "m", sf, "f") > 0,
                "按核心数：6 个的在 2 个前面；同样两张图按可采资源则反过来（两个模式有分辨力）");
        MapStats.Result noCore = new MapStats.Result();
        noCore.ok = true;
        noCore.buildable.free = 500;
        StatsPick.Snap sn = StatsPick.snap(noCore);
        ok(sn.cores == 0 && StatsPick.compare(StatsPick.SORT_CORES, sm, "m", sn, "n") < 0,
                "没有核心区（或这条统计不适用）⇒ 0，排在最后");
    }

    // ---- ① 原版内容表 ------------------------------------------------------------

    private static void vanilla() {
        MapStats.Table v = MapStats.vanilla();
        ok(v.rowCount() == 447, "原版内容表 447 条（实际 " + v.rowCount() + "）");
        MapStats.Def stoneWall = v.row("stone-wall");
        MapStats.Def boulder = v.row("boulder");
        MapStats.Def copperWall = v.row("copper-wall");
        MapStats.Def sand = v.row("sand-floor");
        ok(stoneWall != null && !stoneWall.removable() && boulder != null && boulder.removable()
                        && copperWall != null && copperWall.removable(),
                "遮挡口径来自游戏字段：stone-wall 拆不掉 / boulder 能搬走 / copper-wall 是玩家墙能拆");
        ok(sand != null && "sand".equals(sand.itemDrop) && sand.isFloor && !sand.isOre
                        && sand.bonus(),
                "沙地：掉落 sand ⇒ 可采地板；带属性 ⇒ 也算加成地板（一格两用）");
    }

    // ---- ② 核心区 + 星球 ----------------------------------------------------------

    private static void coreZone() {
        MapStats.Table v = MapStats.vanilla();
        MapStats.Names nm = fakeNames();
        MapStats.Result cr = MapStats.analyze(coreZoneGrid(), v, nm);
        ok(cr.core.zone == 36 && cr.core.usable == 36 && cr.core.max == 4,
                "6×6 核心区（36 格全能建）⇒ 最多 4 个 3×3（实际 " + cr.core.zone + "/"
                        + cr.core.usable + "/" + cr.core.max + "）");
        MsavTiles.Tiles blocked = coreZoneGrid();
        blocked.blocks[2 * 12 + 2] = 3;                      // (2,2) = stone-wall
        MapStats.Result cr2 = MapStats.analyze(blocked, v, nm);
        ok(cr2.core.usable == 35 && cr2.core.max == 3,
                "核心区里摆一个 stone-wall ⇒ 能建 35、最多 3 个（实际 " + cr2.core.usable
                        + "/" + cr2.core.max + "）");
        MapStats.Result crO = MapStats.analyze(coreZoneGrid(), v, nm, "erekir");
        ok(crO.core.size == 4 && crO.core.max == 1
                        && crO.core.basis == MapStats.Core.BASIS_PLANET,
                "planet:erekir ⇒ 边长 4、6×6 里只摆得下 1 个（实际 " + crO.core.size + "/"
                        + crO.core.max + "/" + crO.core.basis + "）");
        MapStats.Result crS = MapStats.analyze(coreZoneGrid(), v, nm, "serpulo");
        ok(crS.core.size == 3 && crS.core.max == 4
                        && crS.core.basis == MapStats.Core.BASIS_PLANET,
                "planet:serpulo ⇒ 边长 3、最多 4 个");
        // ── 第 285 轮："" 与 null 是两件事（详情页那张卡消失就是这么来的）──
        MapStats.Result crEmpty = MapStats.analyze(coreZoneGrid(), v, nm, "");
        ok(!crEmpty.core.skip && crEmpty.core.size == 3 && crEmpty.core.max == 4
                        && crEmpty.core.basis == MapStats.Core.BASIS_PLANET,
                "planet 空串（存档没写这个键）= 塞普罗 ⇒ 照样统计（边长 3 / 4 个），"
                        + "不是「不适用」（实际 skip=" + crEmpty.core.skip + " size=" + crEmpty.core.size + "）");
        MapStats.Result crNull = MapStats.analyze(coreZoneGrid(), v, nm, null);
        ok(crNull.core.skip, "planet = null（调用方压根没线索）⇒ 才是「不适用」");
    }

    // ---- ③ 导出：单张 = 一份 JSON 文档 ---------------------------------------------

    private static void exportDoc() {
        MapStats.Table v = MapStats.vanilla();
        MapStats.Names nm = fakeNames();
        MapStats.Result xr = MapStats.analyze(coreZoneGrid(), v, nm, "serpulo");
        MapStatsExport.Meta xm = statsMeta("core-zone-6x6.msav", "0123456789abcdef",
                MapStatsExport.MODE_DETAIL);
        String xdoc = MapStatsExport.jsonDoc(xr, xm);
        Map<String, Object> xd = MapStats.jsonOf(xdoc);
        Object xrec = xd == null ? null : xd.get("records");
        int n = xrec instanceof List ? ((List<?>) xrec).size() : -1;
        ok(xd != null && MapStatsExport.FORMAT.equals(String.valueOf(xd.get("format")))
                        && MapStatsExport.GENERATOR.equals(String.valueOf(xd.get("generator")))
                        && MapStatsExport.SITE.equals(String.valueOf(xd.get("site")))
                        && String.valueOf(xd.get("notice")).contains("https://")
                        && xrec instanceof List && n > 0,
                "单张导出 = 一份 JSON 文档（format/generator/site/notice + records " + n + " 条）");
        ok(keyCount(xdoc, "format") == 1 && keyCount(xdoc, "generator") == 1
                        && keyCount(xdoc, "site") == 1 && keyCount(xdoc, "notice") == 1
                        && keyCount(xdoc, "meta") == 0 && keyCount(xdoc, "recordCount") == 0,
                "每个事实只写一次（format/generator/site/notice 各 1 处；无 meta/recordCount）");
        Map<?, ?> xmap = xd == null || !(xd.get("map") instanceof Map)
                ? null : (Map<?, ?>) xd.get("map");
        Map<?, ?> xlau = xd == null || !(xd.get("launcher") instanceof Map)
                ? null : (Map<?, ?>) xd.get("launcher");
        ok(xmap != null && xlau != null
                        && "core-zone-6x6.msav".equals(String.valueOf(xmap.get("name")))
                        && "0123456789abcdef".equals(String.valueOf(xmap.get("sha256")))
                        && "serpulo".equals(String.valueOf(xmap.get("planet")))
                        && intOf(xmap, "mods") == 2
                        && "0.5-preview".equals(String.valueOf(xlau.get("version")))
                        && intOf(xlau, "code") == 5
                        && xd.get("mode") == null && xd.get("index") == null
                        && xd.get("count") == null && xd.get("content") == null
                        && xd.get("engine") == null
                        && xmap.get("where") == null && xmap.get("bytes") == null
                        && xmap.get("cells") == null && xlau.get("package") == null,
                "声明瘦身：只剩版本·vc / 图名·sha256 / 星球 / 模组数（mode/index/count/包名/字节都不写）");
        Set<String> known = new HashSet<String>(Arrays.asList(
                "ore", "oreWall", "floor", "bonus", "buildable", "core", "unknownContent"));
        boolean all = xrec instanceof List && !((List<?>) xrec).isEmpty();
        Map<?, ?> build = null;
        Map<?, ?> core = null;
        for (Object oo : xrec instanceof List ? (List<?>) xrec : new ArrayList<Object>()) {
            if (!(oo instanceof Map)) {
                all = false;
                break;
            }
            Map<?, ?> o = (Map<?, ?>) oo;
            String k = String.valueOf(o.get("kind"));
            if (!known.contains(k)) {
                all = false;
                break;
            }
            if ("buildable".equals(k)) build = o;
            if ("core".equals(k)) core = o;
        }
        ok(all && build != null && core != null
                        && intOf(build, "sum") == xr.cells
                        && intOf(build, "free") + intOf(build, "cleared") + intOf(build, "walled")
                        + intOf(build, "deep") + intOf(build, "floorBlocked")
                        + intOf(build, "unknown") == xr.cells
                        && intOf(core, "zone") == xr.core.zone
                        && intOf(core, "usable") == xr.core.usable
                        && intOf(core, "max") == xr.core.max
                        && intOf(core, "size") == xr.core.size
                        && "planet".equals(String.valueOf(core.get("basis"))),
                "records 的 kind 都认得；可建造六桶相加 == 总格数（" + xr.cells
                        + "）；核心区与 Result 同源");

        // 简洁模式：整行只有 map + records；不许出现 total、不许出现 reachable==0
        MapStats.Result br = new MapStats.Result();
        br.ok = true;
        br.width = 12;
        br.height = 8;
        br.cells = 96;
        MapStats.Row row = new MapStats.Row();
        row.label = "可采的那种";
        row.total = 10;
        row.open = 4;
        br.ores.add(row);
        MapStats.Row zero = new MapStats.Row();
        zero.label = "采不到的那种";
        zero.total = 7;                                     // 埋着但拿不到
        br.ores.add(zero);
        br.buildable.free = 60;
        br.core.zone = 9;
        br.core.usable = 9;
        br.core.max = 1;
        String bdoc = MapStatsExport.jsonDoc(br,
                statsMeta("b.msav", "bb", MapStatsExport.MODE_BRIEF));
        Map<String, Object> bd = MapStats.jsonOf(bdoc);
        ok(bd != null && bd.size() == 9 && bd.get("map") instanceof Map
                        && bd.get("records") instanceof List
                        && bd.get("launcher") instanceof Map && bd.get("exportedAt") != null
                        && bd.get("mode") == null && keyCount(bdoc, "total") == 0,
                "简洁模式 = 瘦身声明（9 个键）+ records，且不写 total");
        ok(!bdoc.contains("采不到的那种"),
                "简洁模式：reachable==0 的行不写（「采不到的那种」不出现）");
        // 🔴 2026-10-27 用户：「简洁的可建造面积数据是不是导出成了总面积」——
        //   这一条**专门用"两个数不同"的夹具**（12×8 = 96 格，其中能放 60 格）：
        //   旧实现写的是六桶之和 = 96（总面积），新实现写 count = 60。60 ≠ 96 ⇒ 这条有分辨力。
        int bdCount = Integer.MIN_VALUE;
        for (Object oo : bd != null && bd.get("records") instanceof List
                ? (List<?>) bd.get("records") : new ArrayList<Object>()) {
            Map<?, ?> o = (Map<?, ?>) oo;
            if ("buildable".equals(String.valueOf(o.get("kind")))) bdCount = intOf(o, "count");
        }
        ok(bdCount == 60 && br.cells == 96,
                "★简洁模式的可建造 = 能放一般建筑的格数（60），**不是**总面积（96）—— 旧实现正是写 96");
        // 反方向：有真数（可建造 / 核心区）⇒ brief 里那两条必须在，且数与 Result 同源
        Map<String, Object> brd = MapStats.jsonOf(MapStatsExport.jsonDoc(xr,
                statsMeta("d.msav", "dd", MapStatsExport.MODE_BRIEF)));
        List<?> brs = brd != null && brd.get("records") instanceof List
                ? (List<?>) brd.get("records") : null;
        int bCount = Integer.MIN_VALUE, cZone = Integer.MIN_VALUE, cMax = Integer.MIN_VALUE;
        boolean bTotal = false;
        for (Object oo : brs == null ? new ArrayList<Object>() : brs) {
            Map<?, ?> o = (Map<?, ?>) oo;
            if (o.get("total") != null) bTotal = true;
            String k = String.valueOf(o.get("kind"));
            if ("buildable".equals(k)) bCount = intOf(o, "count");
            if ("core".equals(k)) {
                cZone = intOf(o, "zone");
                cMax = intOf(o, "max");
            }
        }
        // 🔴 2026-10-27 用户：「简洁的可建造面积数据是不是导出成了总面积」——
        //   旧断言钉的正是**错的**那个口径（`bSum == xr.cells`）⇒ 尺子跟着 bug 一起错，一直全绿。
        //   现在改成与 `count()` 对齐；**分辨力**由上面那条"60 vs 96"的夹具负责
        //   （这张 6×6 夹具整张都可建，count == cells 是**正常**的，不能拿它当判据）。
        ok(!bTotal && bCount == xr.buildable.count()
                        && cZone == xr.core.zone && cMax == xr.core.max,
                "简洁模式的反方向：可建造 count == 能放一般建筑 " + xr.buildable.count()
                        + " 格、核心区 zone/max 与 Result 同源");
    }

    // ---- ④ 导出：多张 = JSONL（一行一张图） -----------------------------------------

    private static void exportBatch() {
        MapStats.Table v = MapStats.vanilla();
        MapStats.Names nm = fakeNames();
        MapStats.Result a = MapStats.analyze(coreZoneGrid(), v, nm, "serpulo");
        MapStats.Result b = MapStats.analyze(coreZoneGrid(), v, nm, "erekir");
        MapStatsExport.Meta ma = statsMeta("a.msav", "aa", MapStatsExport.MODE_DETAIL);
        MapStatsExport.Meta mb = statsMeta("b.msav", "bb", MapStatsExport.MODE_DETAIL);
        String batch = MapStatsExport.jsonlBatch(Arrays.asList(a, b), Arrays.asList(ma, mb));
        String[] lines = batch.split("\n");
        ok(lines.length == 2, "两张地图 ⇒ JSONL 恰好 2 行（实际 " + lines.length + "）");
        if (lines.length == 2) {
            Map<String, Object> d0 = MapStats.jsonOf(lines[0]);
            Map<?, ?> m0 = d0 != null && d0.get("map") instanceof Map
                    ? (Map<?, ?>) d0.get("map") : null;
            ok(m0 != null && "a.msav".equals(String.valueOf(m0.get("name"))),
                    "第一行是第一张图（a.msav）");
            ok(lines[1].contains("\"b.msav\""), "第二行是第二张图（b.msav）");
        }
    }

    // ---- ⑤ 模组内容叠加 -----------------------------------------------------------

    private static void overlay() {
        MapStats.Table t = MapStats.copyOf(MapStats.vanilla());
        MapStats.Pack p = new MapStats.Pack();
        p.prefix = "x";
        MapStats.ModResult mr = new MapStats.ModResult();
        MapStats.applyModContent(t, p, "content/blocks/env/deep-tar.json",
                "{\n  type: Floor\n  drownTime: 100\n}", mr);
        MapStats.applyModContent(t, p, "content/blocks/env/void.json",
                "{\n  type: Floor\n  placeableOn: false\n}", mr);
        MapStats.Def dtar = t.row("x-deep-tar");
        MapStats.Def dvoid = t.row("x-void");
        ok(dtar != null && dtar.deep && dvoid != null && !dvoid.placeableOn,
                "模组 JSON：drownTime>0 ⇒ 深液体；placeableOn:false ⇒ 不让放");
    }

    // ---- ⑥ 译名兜底 ---------------------------------------------------------------

    private static void names() {
        ok("Dark Metal".equals(MapStats.pretty("dark-metal")), "内部名兜底 pretty()");
        labelFallbacks();
        depOrder();
        bundleOrder();
    }

    /** 显示名的兜底顺序：JSON `name:` → 液体前缀重试 → 属性词条缺席就不显示（第 463 轮） */
    private static void labelFallbacks() {
        MapStats.Def d = new MapStats.Def();
        d.name = "Miasma";
        d.jsonName = "Miasma";
        d.prefix = "exoprosopa";
        d.liquidDrop = "02b-04-miasma";
        d.attributes = "steam=1;elixir=1;tantraf=1;";
        MapStats.Names nm = new MapStats.Names() {
            @Override public String block(String i) {
                return "";
            }

            @Override public String item(String i) {
                return "";
            }

            @Override public String wallName(String base) {
                return base;
            }

            @Override public String attr(String key) {
                return "steam".equals(key) ? "蒸汽" : key;
            }

            @Override public String liquid(String i) {
                return "exoprosopa-02b-04-miasma".equals(i) ? "瘴液" : "";
            }
        };
        ok("Miasma".equals(MapStats.blockLabel(nm, "exoprosopa-miasma-pool", d, "exoprosopa-miasma-pool")),
                "没有 bundle 时用 JSON 的 name:（游戏把它注入 bundle 当显示名）");
        ok("瘴液".equals(MapStats.liquidLabel(nm, d)), "液体先按 <前缀>-<原样> 查，再原样");
        ok("蒸汽".equals(MapStats.attrWords(d, nm)), "没有词条的属性键不显示");
    }

    /** 依赖顺序：被依赖的排前面；成环 / 缺依赖都不许丢包（第 463 轮） */
    private static void depOrder() {
        MapStats.Pack base = new MapStats.Pack();
        base.internal = "exoprosopa";
        base.prefix = "exoprosopa";
        MapStats.Pack zh = new MapStats.Pack();
        zh.internal = "exoprosopa-zhcn";
        zh.prefix = "exoprosopa-zhcn";
        zh.deps.add("Exoprosopa");                 // 大小写无关（游戏 hasDep 就是这么比）
        List<MapStats.Pack> out = MapStats.orderPacks(Arrays.asList(zh, base));
        ok(out.size() == 2 && out.get(0) == base && out.get(1) == zh, "依赖顺序：被依赖的排在前面");

        MapStats.Pack a = new MapStats.Pack();
        a.internal = "a";
        a.prefix = "a";
        MapStats.Pack b = new MapStats.Pack();
        b.internal = "b";
        b.prefix = "b";
        a.deps.add("b");
        b.deps.add("a");
        ok(MapStats.orderPacks(Arrays.asList(a, b)).size() == 2, "依赖成环：包照样全留下（不死循环）");

        MapStats.Pack x = new MapStats.Pack();
        x.internal = "x";
        x.prefix = "x";
        x.deps.add("not-here");
        ok(MapStats.orderPacks(Arrays.asList(x)).size() == 1, "依赖指向本槽没有的包：照常排");
    }

    /** 两个包都带同一门语言的同名键 ⇒ **后读的覆盖先读的**，而顺序由依赖决定（第 463 轮） */
    private static void bundleOrder() {
        File tmp = new File(System.getProperty("java.io.tmpdir"), "mapstats-check-" + System.nanoTime());
        try {
            tmp.mkdirs();
            File baseZip = writeZip(new File(tmp, "base.zip"), "bundles/bundle_zh_CN.properties",
                    "liquid.exoprosopa-02b-04-miasma.name=Miasma\n");
            File zhZip = writeZip(new File(tmp, "zh.zip"), "bundles/bundle_zh_CN.properties",
                    "liquid.exoprosopa-02b-04-miasma.name=zhcn-liquid\n");
            MapStats.Pack base = new MapStats.Pack();
            base.internal = "exoprosopa";
            base.prefix = "exoprosopa";
            base.pkg = baseZip;
            MapStats.Pack zh = new MapStats.Pack();
            zh.internal = "exoprosopa-zhcn";
            zh.prefix = "exoprosopa-zhcn";
            zh.deps.add("exoprosopa");
            zh.pkg = zhZip;
            // 故意把汉化包排前面：依赖排序必须把它挪到后面，否则译名被本体盖掉
            MapStats.Bundles bs = MapStats.readBundles(Arrays.asList(zh, base),
                    MapStats.bundleLang("zh_CN"));
            String got = bs.locale.get("liquid.exoprosopa-02b-04-miasma.name");
            ok("zhcn-liquid".equals(got),
                    "同键同类 bundle：依赖方（汉化包）后读，译名才盖得住本体（实际 " + got
                            + "，键数 " + bs.keys() + "，顺序 " + MapStats.orderPacks(Arrays.asList(zh, base)).get(0).internal + " 在前）");
        } catch (Throwable t) {
            ok(false, "bundleOrder 夹具失败：" + t);
        } finally {
            File[] kids = tmp.listFiles();
            if (kids != null) for (File k : kids) k.delete();
            tmp.delete();
        }
    }

    private static File writeZip(File f, String entry, String text) throws Exception {
        ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f));
        try {
            z.putNextEntry(new ZipEntry(entry));
            z.write(text.getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        } finally {
            z.close();
        }
        return f;
    }

    // ---- 夹具 --------------------------------------------------------------------

    /** 12×8：地板石头，中间 6×6 是核心区（`blockNames` = air / stone / core-zone / stone-wall） */
    private static MsavTiles.Tiles coreZoneGrid() {
        MsavTiles.Tiles t = new MsavTiles.Tiles();
        t.width = 12;
        t.height = 8;
        for (String s : new String[]{"air", "stone", "core-zone", "stone-wall"}) {
            t.blockNames.add(s);
        }
        int n = 12 * 8;
        t.floors = new short[n];
        t.ores = new short[n];
        t.blocks = new short[n];
        for (int i = 0; i < n; i++) t.floors[i] = 1;
        for (int y = 1; y <= 6; y++) {
            for (int x = 1; x <= 6; x++) t.floors[y * 12 + x] = 2;
        }
        return t;
    }

    /** 假译名（真译名要读版本 APK）。 */
    private static MapStats.Names fakeNames() {
        return new MapStats.Names() {
            @Override public String block(String i) {
                return i;
            }

            @Override public String item(String i) {
                if ("copper".equals(i)) return "铜";
                if ("thorium".equals(i)) return "钍";
                if ("sand".equals(i)) return "沙";
                return i;
            }

            @Override public String wallName(String base) {
                return base + "（墙）";
            }

            @Override public String attr(String key) {
                if ("water".equals(key)) return "水";
                if ("oil".equals(key)) return "油";
                return key;
            }

            @Override public String liquid(String i) {
                if ("water".equals(i)) return "水";
                if ("oil".equals(i)) return "石油";
                return "";
            }
        };
    }

    private static MapStatsExport.Meta statsMeta(String name, String sha, int mode) {
        MapStatsExport.Meta m = new MapStatsExport.Meta();
        m.exportedAt = "2026-10-17T16:20:00+08:00";
        m.launcherVersion = "0.5-preview";
        m.launcherCode = 5;
        m.launcherPackage = "io.mdt.launcher";
        m.slot = "test";
        m.mapName = name;
        m.mapSource = "slot";
        m.mapWhere = name;
        m.mapBytes = 12345;
        m.mapSha256 = sha;
        m.planet = "serpulo";
        m.gameApk = "Mindustry-160.apk";
        m.gameVersion = "160.7";
        m.tableRows = 447;
        m.mods = 2;
        m.notice = "由 MDT 管理器导出 · " + MapStatsExport.SITE;
        m.mode = mode;
        return m;
    }

    /** JSON 里某个键出现几次（钉"每个事实只写一次"）。 */
    private static int keyCount(String json, String key) {
        if (json == null) return -1;
        String needle = "\"" + key + "\"";
        int c = 0, i = 0;
        while ((i = json.indexOf(needle, i)) >= 0) {
            c++;
            i += needle.length();
        }
        return c;
    }

    private static int intOf(Map<?, ?> m, String k) {
        Object v = m == null ? null : m.get(k);
        if (v instanceof Number) return (int) Math.round(((Number) v).doubleValue());
        if (v == null) return Integer.MIN_VALUE;
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (Throwable t) {
            return Integer.MIN_VALUE;
        }
    }

    private Check() {
    }
}
