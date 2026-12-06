English · [简体中文](README.zh.md)

# Mindustry Manager

Keep several versions of Mindustry installed side by side, each with its own saves, maps, blueprints, mods and settings. The app loads the game APK as-is — no repacking, no re-signing, no change to its package name. Official and community builds such as MindustryX both work; only one game can run at a time.

> **Looking for the desktop build?** It is a separate project → [Mindustry Launcher (Windows)](https://github.com/GXFQE/mindustry-launcher).
>
> **Status:** [v1.0.0-rc2](https://github.com/GXFQE/mindustry-launcher-android/releases) is a release candidate, not a stable release. The APK is on Releases (marked Pre-release); to build it yourself, see [Building](docs/DEVELOPING.md#构建) *(Chinese only for now)*. The feature list below describes the repository source, which may be ahead of the RC APK.

## Why

The official Android build has one package name and one data directory: installing a second version replaces the first, and every version shares the same saves. A **slot** is an independent data directory; give each version its own slot and their progress stays separate. Two versions can also share one slot, in which case their saves overwrite each other — the app warns on the row and before launch.

## Getting started

1. **Bring your own game APK.** This repository does not ship the game, and official GitHub releases contain desktop/server jars rather than an APK. Use an official build you already have, a community build such as [MindustryX](https://github.com/TinyLake/MindustryX), or a prebuilt stable package from [GXFQE/MindustryAPK](https://github.com/GXFQE/MindustryAPK) (built from the release tag and signed with that repository's own key, not the official one — import it, do not install it over the official app). Heavily modified packages may not load.
2. **Install the app.** Download the Pre-release APK from [Releases](https://github.com/GXFQE/mindustry-launcher-android/releases) or build it yourself. Requires Android 8.0 (API 26) or newer.
3. **Add a game.** Choose **Import APK** (copies it into the app's private storage) or **Add package name** (scans versions already installed), assign a slot, then tap the launch entry to start. **Continue** reopens the launch entry (version + slot) you used last.

Opening a `.msav`, `.msch`, mod zip or `.jar`, whole-slot zip, game APK or patch package from a file manager or chat app hands it to the app. The interface follows the system language (English / 简体中文); **Settings → Language** overrides it, and a `.properties` translation file imported in Settings takes priority over the built-in languages.

## What it does

- **Versions and slots.** Scan or import game APKs, bind one version to several slots, reorder launch entries and archive a slot you no longer play. With deduplication on, files shared by several versions are stored once.
- **Saves, maps and blueprints.** Search, sort, preview and batch import/export; deleted items go first to the transfer station, a recoverable holding area (20 items by default, 3 whole slots/versions, configurable), and can be put back. Automatic per-slot backups share content by hash: 3 slots × 20 backups, 9.1 GB of data in 448 MB. Whole-slot zips support three merge modes; shareable packages strip account and server records, logs, crash reports and other personal-only files.
- **Mods and crashes.** Enable mods in bulk and see why one fails to load. The built-in `mods-health` plug-in checks dependencies, duplicates, blacklists, version thresholds and conflicting overrides. Crash analysis names the likely culprit when the evidence allows and says so when it cannot; reports can be exported with the verdict, optionally scrubbed first.
- **Built-in plug-ins.** `mapstats` (map resources and JSON/JSONL export), `mods-health` and `usagestats` (playtime) ship with the app and can be disabled. Other plug-ins are installed as APKs; they can add rows, cards and actions to most pages, read slots, content, settings and logs, and update themselves from the address in `plugin.json` (compared by sha256). A crashing plug-in is retried, rolled back or quarantined instead of taking the app down.
- **Game patches.** A patch package replaces classes or assets for one exact APK, matched by the base APK's sha256 and injected at launch. A whole-build patch (`role: "game"`) also replaces native libraries and takes over that launch entry. The original game file is untouched.
- **Also included.** Signature checks on import (log / ask / refuse, with trusted certificates for official and MindustryX builds), itemised storage usage, log export (unchanged or scrubbed), themes, screen orientation, self-update and an in-app glossary.

> Further reading:
>
> - Competitor comparison (source-based, as of 2026-11-11) → [FEATURE.md](FEATURE.md) (Chinese)
> - Plug-in contract → [docs/PLUGIN-API.md](docs/PLUGIN-API.md) (Chinese)
> - Documentation index (build, design, glossary) → [docs/README.md](docs/README.md) (Chinese)
> - Pull request and translation rules → [CONTRIBUTING.md](CONTRIBUTING.md) ([简体中文](CONTRIBUTING.zh.md))

## Limits

Not yet: a plug-in store, and plug-in access to data inside the running game (computed stats can already be shown on host pages, e.g. playtime). Not planned: in-app downloads of maps, blueprints, mods or forum content; a patch generator; a built-in file manager; a plug-in sandbox; or a Google Play release (loading another APK as a plug-in does not fit its policies). Plug-ins share the app's process, so install only ones you trust.

## Credits

Built on [Mindustry](https://github.com/Anuken/Mindustry) (GPL-3.0), [arc](https://github.com/Anuken/Arc) and [libGDX](https://libgdx.com/) (Apache-2.0), [Material Design Icons](https://github.com/google/material-design-icons) (Apache-2.0), and [MindustryX](https://github.com/TinyLake/MindustryX) (GPL-3.0, a supported build and behaviour reference; none of its code is bundled). `Hjson.java` is a hand port of arc's `Jval` (Apache-2.0; only the HJSON read branch and the plain writer); the game-data tables (`BlockTable`, `ClassRotateTable`, `MschConfigTable`) follow Mindustry's licence, with generators and versions recorded in the source comments.

The app itself does not bundle the game: game APKs come from the user or from [GXFQE/MindustryAPK](https://github.com/GXFQE/MindustryAPK), which redistributes GPL-3.0 builds. Rules and history for external references are in [docs/REFERENCES.md](docs/REFERENCES.md).

---

Released under [GPL-3.0](LICENSE). Copyright (C) 2026 GXFQE.
