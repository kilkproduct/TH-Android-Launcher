<div align="center">

<img src="android/app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" alt="TH Android Launcher icon" width="96" height="96" />

# TH Android Launcher

Native Android launcher and ARM64 game engines for **Touhou 06 through Touhou 20**.

<p>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22org.touhou.android%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fkilkproduct%2FTH-Android-Launcher%22%2C%22author%22%3A%22kilkproduct%22%2C%22name%22%3A%22TH%20Android%20Launcher%22%7D">
    <img src="docs/badges/get-it-on-obtainium.png" alt="Get it on Obtainium" height="58" />
  </a>
  <a href="https://github.com/kilkproduct/TH-Android-Launcher/releases/latest">
    <img src="docs/badges/get-it-on-github.png" alt="Get it on GitHub" height="58" />
  </a>
</p>

<p>
  <a href="https://github.com/kilkproduct/TH-Android-Launcher">
    <img src="https://img.shields.io/github/stars/kilkproduct/TH-Android-Launcher?style=flat&logo=github&label=Stars&color=B51F2C" alt="GitHub Stars" />
  </a>
  <a href="stats/downloads.json">
    <img src="https://img.shields.io/endpoint?url=https%3A%2F%2Fraw.githubusercontent.com%2Fkilkproduct%2FTH-Android-Launcher%2Fmain%2Fstats%2Fdownloads-badge.json" alt="Official universal APK downloads across stable releases" />
  </a>
</p>

</div>

---

TH Android Launcher (`org.touhou.android`) packages a Kotlin and Jetpack Compose launcher alongside 15 native `arm64-v8a` engines covering Touhou 06 (*Embodiment of Scarlet Devil*) through Touhou 20 (*Fossilized Wonders*). TH06 and TH07 run in the main app process; TH08 through TH20 each run in an isolated `:thXX` Android process so an engine exit leaves the launcher untouched.

No copyrighted Touhou game data, music, saves, replays, or derived assets are bundled in the APK or downloaded by the app. You supply your own legally obtained Windows game files through Android's folder picker.

## Download and installation

Official releases ship a single signed `arm64-v8a` APK from [GitHub Releases](https://github.com/kilkproduct/TH-Android-Launcher/releases).

<!-- DOWNLOAD_STATS_START -->
Cached release counter: **4 APK downloads** across 1 stable release ([breakdown](stats/downloads.json)). Counts official universal APK asset downloads only, not unique users or installations.
<!-- DOWNLOAD_STATS_END -->

To install manually:

1. Open the [latest stable release](https://github.com/kilkproduct/TH-Android-Launcher/releases/latest) and download `TH.Android.Launcher.apk`.
2. Optional: compare the file's SHA-256 digest against the `SHA256SUMS.txt` file attached to the same release.
3. Open the APK on your Android device and allow installing unknown apps for your browser or file manager if Android prompts you.

## Obtainium setup

[Obtainium](https://github.com/ImranR98/Obtainium) tracks this repository's GitHub Releases directly and installs signed updates in place without an app store.

- **One-tap import:** tap the **Get it on Obtainium** badge at the top of this page on your Android device, then confirm the pre-filled configuration (`org.touhou.android`). If Obtainium is not installed yet, the redirect page points you to Obtainium first.
- **Manual setup:** open Obtainium, tap **Add App**, paste `https://github.com/kilkproduct/TH-Android-Launcher`, and tap **Add**. Obtainium skips prereleases by default and picks up the stable release APK automatically.

## Features

- Native ARM64 execution across TH06 through TH20 with no Windows compatibility layer or x86 emulation.
- Isolated `:th08` through `:th20` Android processes so engine crashes or exits return cleanly to the launcher and write a copyable error report.
- Shared on-screen touch board with full-screen 360-degree analog steering, Shoot, Bomb, Focus latch, Auto-shoot latch, Pause, discrete pause-menu scrolling, and mirrored left- or right-handed layouts ([docs/on-screen-controls.md](docs/on-screen-controls.md)).
- Storage Access Framework folder import with native C++ archive validation (`PBG3`, `PBG4`, `PBGZ`, `T8PK`, `THA1`, `ZWAV`) and atomic directory swaps that keep an existing install intact if a re-import fails.
- Bundled open-licensed Japanese font ([M PLUS 1p](https://github.com/coz-m/MPLUS_FONTS), SIL OFL 1.1) so in-game Japanese text renders without requiring `msgothic.ttc`, plus optional font import if you prefer your own font file.
- Optional on-demand English translation downloads from [Touhou Patch Center](https://www.thpatch.net/) for supported titles, installed into private app storage only when you tap **Install English patch** ([docs/translations.md](docs/translations.md)).
- Built-in updater that checks GitHub Releases asynchronously and verifies SHA-256 checksums, package ID, `versionCode`, and signing certificate before invoking Android's package installer.
- Light (Washi Paper) and dark (Sumi Obsidian) Material 3 themes with TalkBack labels and external keyboard/gamepad support.

## System requirements

- **Android version:** Android 8.0 (API 26) or newer (`targetSdk 35`, `compileSdk 36`).
- **CPU architecture:** 64-bit ARM (`arm64-v8a`). 32-bit ARM and x86/x86_64 builds are not shipped.
- **Graphics:** OpenGL ES 3.0 hardware support.
- **Storage:** about 75 MB for the installed APK, plus space for the game archives and optional BGM files you import (typically 200 MB to 1 GB per title).
- **Game files:** legally obtained Windows copies of whichever Touhou titles you want to play.

## Importing legally obtained game files

Copy your Windows game folder onto your Android device (for example under `Downloads/Touhou/th07/`), then import it inside the launcher:

1. Select a title in the launcher and tap **Import**.
2. Pick the folder containing that game's files in Android's Storage Access Framework folder picker.
3. Wait for validation and copying to finish. Files are stored privately under the app's `filesDir/games/<gameId>` directory, while saves, replays, configs, and logs stay separated under `filesDir/saves/<gameId>`.

Required files vary slightly by game:

- **TH06:** the PBG3 archive set (`紅魔郷CM.dat` / `th06e_CM.dat` through `*TL.dat`).
- **TH07:** `th07.dat` (`thbgm.dat` is optional for music).
- **TH08:** `th08.dat` or `th08.pak` (`thbgm.dat` or `thbgm.pak` is optional).
- **TH12:** both `th12.dat` and `th12.exe` (Japanese v1.00b).
- **TH09, TH10, TH11, TH13–TH20:** the game's main archive (`th09.dat` through `th20.dat`). `thbgm.dat` is optional and streams BGM directly when present.

If an import is cancelled or fails validation, the temporary staging directory is cleaned up and any previous working install stays untouched.

## Updating the application

Official releases are signed with one persistent release keystore so updates install directly over an earlier release without wiping imported game files, saves, replays, fonts, or settings.

You can update in three ways:

1. **In-app updater:** the launcher checks [GitHub Releases](https://github.com/kilkproduct/TH-Android-Launcher/releases) in the background (at most once every 24 hours, or on demand in **Settings**). It considers only stable SemVer releases, downloads the verified APK over HTTPS from GitHub hosts, checks its SHA-256 digest, package ID (`org.touhou.android`), monotonic `versionCode`, and signing certificate match against the currently installed app, and then opens Android's system installer.
2. **Obtainium:** updates automatically whenever a new stable release is published on GitHub.
3. **Manual download:** install the newer `TH.Android.Launcher.apk` from [GitHub Releases](https://github.com/kilkproduct/TH-Android-Launcher/releases/latest) over your existing installation.

## Troubleshooting

- **Play stays disabled after importing a folder:** confirm the required archive for that title is inside the selected folder and is not corrupted. TH12 specifically requires both `th12.dat` and `th12.exe` (v1.00b).
- **Android refuses to install an update ("App not installed as package conflicts"):** the installed APK was signed with a different key (for example, an older unsigned/ephemeral CI build or a local debug build). Official releases from `v1.1.0` onward share one release key, but switching from an ephemeral CI build requires uninstalling the old build first (back up any saves before uninstalling).
- **No background music in game:** `thbgm.dat` (or `thbgm.pak` for TH08) is optional during import. Re-import the game folder with `thbgm.dat` present so the engine can stream BGM.
- **Game exits immediately back to the launcher:** open **Settings** to view and copy the captured launch error report and engine log, then attach it to a GitHub issue along with your Android version, device model, and title code.
- **Missing or broken Japanese glyphs:** the app bundles M PLUS 1p automatically. If a title still shows missing characters, check Font setup in **Settings** or provide a copy of `msgothic.ttc`.

## Licensing and third-party acknowledgements

This repository is licensed under the **GNU General Public License v3.0** ([LICENSE](LICENSE)), which governs the combined APK due to the linked GPL-3.0 native engines (TH06 and TH08).

Original Touhou Project games (TH06–TH20), characters, music, and official cover artwork belong to **Team Shanghai Alice (ZUN)**. This project is an independent open-source effort and does not distribute copyrighted game files.

License texts, pinned commits, and the machine-readable inventory for the third-party engines, libraries, fonts, patches, and badges in this repository are indexed in [THIRD_PARTY_LICENSES/README.md](THIRD_PARTY_LICENSES/README.md).

For copyright or licensing concerns, email `kilkproduct@protonmail.com` or follow [TAKEDOWN_REQUESTS.md](TAKEDOWN_REQUESTS.md).

## Contributing

Contributions are welcome, especially physical-device test reports for TH08 through TH20, audio playback checks, genuine device screenshots, and bug fixes for engine integration or touch controls.

- Build instructions for ARM64 Android: [docs/build-android.md](docs/build-android.md)
- Architecture and engine integration notes: [docs/android-native-architecture.md](docs/android-native-architecture.md) and [docs/engine-integration-guide.md](docs/engine-integration-guide.md)
- Release signing and publication process: [docs/release.md](docs/release.md)
- Device testing checklist: [docs/testing/th06.md](docs/testing/th06.md)

Never commit original game files, music, saves, signing keystores, or API tokens to the repository. Open an issue before starting large architectural changes so the approach can be discussed up front.
