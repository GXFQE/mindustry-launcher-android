package io.mdt.launcher;

import java.util.ArrayList;
import java.util.List;

/**
 * 更新线路（GitHub 镜像前缀）与候选顺序。**纯逻辑，不 import android** ——
 * 这样它能在 PC 上直接编跑（与 {@link UpdateManifest} / {@link UpdateClient} 同一条纪律）。
 *
 * <p>四个预设与桌面版 `launcher/config.py` 的 `DEFAULT_MIRROR_PRESETS` 对齐：
 * <ol>
 *   <li>{@link #TINYLAKE} —— 生态默认（桌面版默认；MindustryX 自更新也用这个域名）；</li>
 *   <li>{@link #GHFAST}；</li>
 *   <li>{@link #GH_PROXY}；</li>
 *   <li>{@link #GH_PROXY_NET}。</li>
 * </ol>
 *
 * <p>★ 顺序只是**候选**，不是可用性承诺：2026-10-30 实测里 ghfast / ghproxy.net 都不稳，
 * 所以正常下载只按顺序试、失败换下一个、直连永远最后；要挑最快得靠设置页的手动测速
 * （{@link MirrorTest}）。
 *
 * <p>配置里的取值：
 * <ul>
 *   <li>{@link #AUTO}（空串）—— 四个预设按顺序，最后直连；</li>
 *   <li>{@link #DIRECT} —— 只走直连（用户明确不要镜像时用）；</li>
 *   <li>某个预设前缀 —— 它排第一，其余预设 + 直连兜底；</li>
 *   <li>**用户自己填的 https 前缀**（v43）—— 同样排第一，其余预设 + 直连兜底。</li>
 * </ul>
 */
final class Mirrors {

    static final String AUTO = "";
    static final String DIRECT = "direct";

    static final String TINYLAKE = "https://gh.tinylake.top/";
    static final String GHFAST = "https://ghfast.top/";
    static final String GH_PROXY = "https://gh-proxy.com/";
    static final String GH_PROXY_NET = "https://ghproxy.net/";

    /** 与桌面版一致的四个预设（顺序也一致）。 */
    static final String[] PRESETS = {TINYLAKE, GHFAST, GH_PROXY, GH_PROXY_NET};

    private Mirrors() {}

    /**
     * 把用户/配置里的写法整理成「前缀」：补 scheme、补结尾斜杠。
     *
     * <p>认得：空串（自动）、{@code direct}、四个预设、以及**用户自定义的 https 前缀**
     * （v43；必须是 https、带 host、不带 query / fragment / 空格，最长 400）。
     * 认不出来返回 null —— 调用方据此退回默认，别把一个打错的地址拼进下载 URL。
     */
    static String normalize(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return AUTO;
        if (DIRECT.equalsIgnoreCase(s)) return DIRECT;
        if (!s.contains("://")) s = "https://" + s;
        if (!s.endsWith("/")) s = s + "/";
        for (String p : PRESETS) {
            if (p.equalsIgnoreCase(s)) return p;
        }
        return normalizeCustom(s);
    }

    /** 自定义前缀的闸门：只认干净的 https 前缀（不许 query / fragment / 空格）。 */
    private static String normalizeCustom(String s) {
        if (s.length() > 400) return null;
        if (s.indexOf(' ') >= 0 || s.indexOf('\t') >= 0 || s.indexOf('\n') >= 0) return null;
        try {
            java.net.URI u = java.net.URI.create(s);
            if (!"https".equalsIgnoreCase(u.getScheme())) return null;
            String host = u.getHost();
            if (host == null || host.isEmpty()) return null;
            if (u.getUserInfo() != null) return null;
            if (u.getQuery() != null || u.getFragment() != null) return null;
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 配置读写的口径：认不出来一律当 AUTO（坏值不许让下载没路走）。 */
    static String stored(String raw) {
        String n = normalize(raw);
        return n == null ? AUTO : n;
    }

    static boolean isPreset(String prefix) {
        for (String p : PRESETS) {
            if (p.equals(prefix)) return true;
        }
        return false;
    }

    // ── 镜像表（第 450 轮：内置 + 用户新增，像证书表那样可增可删）────────────────

    /**
     * 用户新增的镜像（**表的唯一清洗口径**）：只留合法的自定义 https 前缀，
     * 去重、保持原顺序；自动 / 直连 / 四个预设本身 / 拼不出下载 URL 的坏值一律不进表。
     */
    static List<String> customs(List<String> raw) {
        List<String> out = new ArrayList<String>();
        if (raw == null) return out;
        for (String s : raw) {
            String n = normalize(s);
            if (n == null || AUTO.equals(n) || DIRECT.equals(n) || isPreset(n)) continue;
            if (!out.contains(n)) out.add(n);
        }
        return out;
    }

    /**
     * 把"当前用着的那条自定义镜像"补进表里。
     *
     * <p>★ 旧版本只存一个 `update_mirror`（自定义前缀）；升级后表是空的，
     * 这里补进来用户才不会"设置里明明在用、表里却没有"。
     */
    static List<String> withSelected(List<String> raw, String selected) {
        List<String> out = customs(raw);
        String s = stored(selected);
        if (!AUTO.equals(s) && !DIRECT.equals(s) && !isPreset(s) && !out.contains(s)) out.add(s);
        return out;
    }

    /** 加一条进表（重复 / 内置 / 坏值 ⇒ 原表返回）。 */
    static List<String> addCustom(List<String> raw, String prefix) {
        List<String> out = customs(raw);
        String n = normalize(prefix);
        if (n == null || AUTO.equals(n) || DIRECT.equals(n) || isPreset(n)) return out;
        if (!out.contains(n)) out.add(n);
        return out;
    }

    /** 从表里删一条（内置不在表里，删不动；返回删除后的表）。 */
    static List<String> removeCustom(List<String> raw, String prefix) {
        List<String> out = customs(raw);
        out.remove(normalize(prefix));
        return out;
    }

    /** 这个 URL 是不是已经套过某个预设前缀（避免二次拼接）。 */
    static boolean isMirrorUrl(String url) {
        if (url == null) return false;
        for (String p : PRESETS) {
            if (url.startsWith(p)) return true;
        }
        return false;
    }

    // ── 下载链（第 450 轮：勾选顺序 = 尝试顺序）──────────────────────────────

    /**
     * 有序链的清洗（**链的唯一口径**）：只留合法值（`direct` 也合法 —— 它是可勾的兜底行），
     * 空串（= 原来的"自动"）丢掉；去重、保持勾选顺序。
     */
    static List<String> chain(List<String> raw) {
        List<String> out = new ArrayList<String>();
        if (raw == null) return out;
        for (String s : raw) {
            String n = normalize(s);
            if (n == null || AUTO.equals(n)) continue;
            if (!out.contains(n)) out.add(n);
        }
        return out;
    }

    /**
     * 旧配置（只存一个 `update_mirror`）→ 新链。
     *
     * <p>旧语义是"选中的排第一、其余预设与直连兜底"，所以：
     * 空（自动）→ 四个预设 + 直连；`direct` → 只有直连；某个预设 / 自定义 →
     * 它排第一 + 其余四个预设 + 直连。
     */
    static List<String> chainOf(String legacy) {
        String s = stored(legacy);
        List<String> out = new ArrayList<String>();
        if (DIRECT.equals(s)) {
            out.add(DIRECT);
            return out;
        }
        if (!AUTO.equals(s)) out.add(s);
        for (String p : PRESETS) {
            if (!out.contains(p)) out.add(p);
        }
        out.add(DIRECT);
        return chain(out);
    }

    /** 勾上 / 取消（返回新链）：已经有就去掉，没有就排到队尾；`direct` 也能勾。 */
    static List<String> toggle(List<String> raw, String prefix) {
        List<String> out = chain(raw);
        String n = normalize(prefix);
        if (n == null || AUTO.equals(n)) return out;
        if (!out.remove(n)) out.add(n);
        return out;
    }

    /** 从链里去掉一条（删镜像时用；返回删除后的链）。 */
    static List<String> chainRemove(List<String> raw, String prefix) {
        List<String> out = chain(raw);
        out.remove(normalize(prefix));
        return out;
    }

    /** 这一条在链里排第几（1 起）；没勾 = 0。 */
    static int orderOf(List<String> raw, String prefix) {
        String n = normalize(prefix);
        if (n == null) return 0;
        return chain(raw).indexOf(n) + 1;
    }

    /**
     * 正常下载的候选顺序 = 勾选顺序（`direct` 换成空串）。
     * 一条都没勾时退回"只走直连"——界面上关卡片时会把直连勾上，这里只是防御。
     */
    static List<String> downloadCandidates(List<String> raw) {
        List<String> out = new ArrayList<String>();
        for (String p : chain(raw)) out.add(DIRECT.equals(p) ? "" : p);
        if (out.isEmpty()) out.add("");
        return out;
    }

    /** 手动测速的候选 = 勾选顺序（勾上直连才测它；口径与下载一致）。 */
    static List<String> testCandidates(List<String> raw) {
        List<String> out = new ArrayList<String>();
        for (String p : chain(raw)) out.add(DIRECT.equals(p) ? "" : p);
        return out;
    }

    /**
     * 把一个 GitHub 资产 URL 展开成候选 URL 列表（按勾选顺序，最后直连）。
     *
     * <p>只给 `github.com` / `api.github.com` / `raw.githubusercontent.com` 加前缀：
     * 别的地址（本地夹具、用户自定义源）原样返回，绝不硬拼。
     * 已经是镜像前缀的也原样返回，避免 `https://镜像/https://镜像/...`。
     */
    static List<String> assetUrls(String url, List<String> chain) {
        List<String> out = new ArrayList<String>();
        if (url == null) return out;
        String u = url.trim();
        if (u.isEmpty()) return out;
        if (u.startsWith("http://127.0.0.1:") || u.startsWith("http://localhost:")) {
            out.add(u);
            return out;
        }
        if (isMirrorUrl(u) || !isGithubUrl(u)) {
            out.add(u);
            return out;
        }
        for (String prefix : downloadCandidates(chain)) {
            String full = prefix.isEmpty() ? u : prefix + u;
            if (!out.contains(full)) out.add(full);
        }
        return out;
    }

    static boolean isGithubUrl(String url) {
        String host = hostOf(url);
        return "github.com".equals(host)
                || "api.github.com".equals(host)
                || "raw.githubusercontent.com".equals(host)
                || "objects.githubusercontent.com".equals(host)
                || "release-assets.githubusercontent.com".equals(host);
    }

    private static String hostOf(String url) {
        try {
            return java.net.URI.create(url).getHost();
        } catch (Throwable t) {
            return null;
        }
    }
}
