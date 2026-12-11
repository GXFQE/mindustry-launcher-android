package io.mdt.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 地图预览用的**模组配色表**：方块内部名 → 地图色（第 463 轮）。
 *
 * <h3>为什么需要它</h3>
 * 预览的配色只来自版本 APK 的 `assets/sprites/block_colors.png`，那张表只有**原版方块**那么多列
 * （v160 = 447）。模组方块的地图色其实在**贴图里**：游戏 `Block.createIcons()` 取 `fullIcon` 的
 * **中心像素**赋给 `mapColor`（`Block.java:1561~1564`）。模组作者一般只给贴图、不给配色表，
 * 所以含模组内容的地图在原版配色体系里就是"无颜色"（整张落兜底色）。
 *
 * <h3>这里怎么做</h3>
 * 按游戏自己的贴图注册规则（复用 {@link ModSprites#regionOf}，那是逐条照 `Mods.packSprites` 的）
 * 建一张「注册名 → PNG」索引，再按 `UnlockableContent.loadIcon()` 的查找顺序取第一张解得开的：
 * `<名>-full` → `<名>` → `<名>1` → `block-<名>-full` → `block-<名>`，取中心像素。
 *
 * <p>包顺序用 {@link Mods#resolveDependencies} 的游戏顺序（同名贴图**后加载的覆盖先加载的**）；
 * 只算**启用**的包；一个包读不动不影响别的包。中心像素 alpha = 0（模组矿层常见）⇒ 当"没有颜色"。</p>
 *
 * <p>按槽缓存：索引只建一次，查到的颜色记住；解不开的也记住（下次不再试）。</p>
 */
final class MapColors {

    private static final class Hit {
        final File pack;
        final String entry;
        final boolean dir;

        Hit(File pack, String entry, boolean dir) {
            this.pack = pack;
            this.entry = entry;
            this.dir = dir;
        }
    }

    private final Map<String, Hit> index = new HashMap<>();
    private final Map<String, Integer> colors = new HashMap<>();
    private static final Map<String, MapColors> BY_SLOT = new HashMap<>();

    private MapColors() {
    }

    /**
     * 某个槽的配色表（懒建、按槽缓存）。
     *
     * @return 槽名为空时返回 null；否则总是非 null（没有模组时是一张空表）
     */
    static synchronized MapColors forSlot(Context ctx, String slot) {
        if (slot == null || slot.isEmpty()) return null;
        MapColors mc = BY_SLOT.get(slot);
        if (mc != null) return mc;
        mc = new MapColors();
        try {
            mc.build(ctx, slot);
        } catch (Throwable ignored) {
            // 建不出索引就当这个槽没有模组配色（地图照样画，只是全用兜底色）
        }
        BY_SLOT.put(slot, mc);
        return mc;
    }

    /** 方块内部名 → 地图色（`0xAARRGGBB`）；查不到返回 0 */
    int color(String blockName) {
        if (blockName == null || blockName.isEmpty()) return 0;
        if (colors.containsKey(blockName)) return colors.get(blockName);
        int c = 0;
        for (String cand : candidates(blockName)) {
            Hit h = index.get(cand);
            if (h == null) continue;
            c = center(h);
            if (c != 0) break;
        }
        colors.put(blockName, c);
        return c;
    }

    /** 游戏 `loadIcon()` 的查找顺序（`UnlockableContent.java:110~121`） */
    private static String[] candidates(String n) {
        return new String[]{n + "-full", n, n + "1", "block-" + n + "-full", "block-" + n};
    }

    private void build(Context ctx, String slot) {
        Mods.Scan scan = Mods.scan(ctx, slot);
        if (scan == null || scan.mods.isEmpty()) return;
        Map<String, Mods.Info> byInternal = new HashMap<>();
        for (Mods.Info m : scan.mods) {
            if (m != null && m.internalName != null && !byInternal.containsKey(m.internalName)) {
                byInternal.put(m.internalName, m);
            }
        }
        // 游戏加载顺序（先依赖后本体）；同名贴图后加载的覆盖先加载的
        List<String> ordered = Mods.resolveDependencies(scan.mods).ordered;
        for (String internal : ordered) {
            Mods.Info m = byInternal.get(internal);
            if (m == null || !m.enabled) continue;
            String prefix = m.internalName == null || m.internalName.isEmpty()
                    ? (m.name == null ? "" : m.name) : m.internalName;
            try {
                if (m.rootDir != null) {
                    indexDir(m.rootDir, prefix);
                } else if (m.file != null) {
                    indexZip(m.file, m.rootPrefix, prefix);
                }
            } catch (Throwable ignored) {
                // 一个包读不动不影响别的包（坏包本来就会被游戏跳过）
            }
        }
    }

    private void indexZip(File zip, String rootPrefix, String prefix) throws Exception {
        ZipFile zf = new ZipFile(zip);
        try {
            Enumeration<? extends ZipEntry> es = zf.entries();
            while (es.hasMoreElements()) {
                ZipEntry e = es.nextElement();
                if (e.isDirectory()) continue;
                String name = e.getName();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".png")) continue;
                String region = ModSprites.regionOf(rel(name, rootPrefix), prefix);
                if (region != null && !index.containsKey(region)) {
                    index.put(region, new Hit(zip, name, false));
                }
            }
        } finally {
            try {
                zf.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void indexDir(File dir, String prefix) {
        walk(new File(dir, "sprites"), "sprites", prefix, dir);
        walk(new File(dir, "sprites-override"), "sprites-override", prefix, dir);
    }

    private void walk(File d, String relDir, String prefix, File pack) {
        if (d == null || !d.isDirectory()) return;
        File[] kids = d.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            String rel = relDir + "/" + f.getName();
            if (f.isDirectory()) {
                walk(f, rel, prefix, pack);
            } else if (f.getName().toLowerCase(Locale.ROOT).endsWith(".png")) {
                String region = ModSprites.regionOf(rel, prefix);
                if (region != null && !index.containsKey(region)) {
                    index.put(region, new Hit(pack, f.getAbsolutePath(), true));
                }
            }
        }
    }

    /** 去掉包内的包裹目录（`Exoprosopa-0.96/sprites/…` ⇒ `sprites/…`） */
    private static String rel(String path, String rootPrefix) {
        String p = path.replace('\\', '/');
        String root = rootPrefix == null ? "" : rootPrefix;
        if (!root.isEmpty() && p.startsWith(root)) return p.substring(root.length());
        return p;
    }

    /** 取中心像素；解不开 / alpha = 0 ⇒ 0 */
    private static int center(Hit h) {
        if (h == null) return 0;
        InputStream in = null;
        ZipFile zf = null;
        try {
            if (h.dir) {
                in = new FileInputStream(h.entry);
            } else {
                zf = new ZipFile(h.pack);
                ZipEntry e = zf.getEntry(h.entry);
                if (e == null) return 0;
                in = zf.getInputStream(e);
            }
            Bitmap bm = BitmapFactory.decodeStream(in);
            if (bm == null) return 0;
            try {
                int argb = bm.getPixel(bm.getWidth() / 2, bm.getHeight() / 2);
                return (argb & 0xFF000000) == 0 ? 0 : argb;
            } finally {
                bm.recycle();
            }
        } catch (Throwable t) {
            return 0;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            if (zf != null) {
                try {
                    zf.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
