<div align="center">

<img src="android/app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" alt="TH Android Launcher icon" width="96" height="96" />

# TH Android Launcher

Native Android launcher and native game engines for **Touhou 06 through Touhou 20**.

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
    <img src="https://img.shields.io/endpoint?url=https%3A%2F%2Fraw.githubusercontent.com%2Fkilkproduct%2FTH-Android-Launcher%2Fmain%2Fstats%2Fdownloads-badge.json" alt="Official APK downloads across stable releases" />
  </a>
</p>

</div>

---

TH Android Launcher (`org.touhou.android`) packages a Kotlin and Jetpack Compose launcher alongside 15 native engines built for `arm64-v8a` and `armeabi-v7a`, covering Touhou 06 (*Embodiment of Scarlet Devil*) through Touhou 20 (*Fossilized Wonders*).

No copyrighted Touhou game data, music, saves, replays, or derived assets are bundled in the APK or downloaded by the app. You supply your own legally obtained game files through Android's folder picker.

## Download and installation

Signed APKs are built from this repository for `arm64-v8a` and `armeabi-v7a`, plus a universal APK containing both ABIs (no x86/x86_64); [GitHub Releases](https://github.com/kilkproduct/TH-Android-Launcher/releases) hosts the published builds. Note that the v1.1.0 release predates the ARMv7 variant and ships ARM64 only; check the latest release for the ARMv7 and universal APKs.

To install manually:

1. Open the [latest stable release](https://github.com/kilkproduct/TH-Android-Launcher/releases/latest) and download the APK for your architecture (`THAL.ARM64-v8a.apk`, `THAL.ARMv7.apk`, or `THAL.Universal.apk`). Release assets use dots, not spaces, because GitHub rewrites spaces in uploaded filenames.
2. Optional: compare the file's SHA-256 digest against the `SHA256SUMS.txt` file attached to the same release.
3. Open the APK on your Android device and allow installing unknown apps for your browser or file manager if Android prompts you.

## Screenshots

![Screenshot 1](screenshots/Untitled20.png)
![Screenshot 2](screenshots/Untitled20_20261209042939.png)
![Screenshot 3](screenshots/Untitled20_20261209043952.png)

## System requirements

- **Android version:** Android 8.0 (API 26) or newer (`targetSdk 35`, `compileSdk 36`).
- **CPU architecture:** 64-bit ARM (`arm64-v8a`) and 32-bit ARM (`armeabi-v7a`). The universal APK bundles both. x86/x86_64 builds are not made and no plans on creating suppoort for them.
- **Graphics:** OpenGL ES 3.0 hardware support.
- **Storage:** about 75 MB for the installed APK, plus space for the game archives and optional BGM files you import (typically 200 MB to 1 GB per title).
- **Game files:** legally obtained copies of whichever Touhou titles you want to play.

## Importing game files

Copy your game folder onto your Android device (for example under `Downloads/Touhou/th07/`), then import it inside the launcher:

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
3. **Manual download:** install the newer APK from [GitHub Releases](https://github.com/kilkproduct/TH-Android-Launcher/releases/latest) over your existing installation.

## Troubleshooting

- **Play stays disabled after importing a folder:** confirm the required archive for that title is inside the selected folder and is not corrupted. TH12 specifically requires both `th12.dat` and `th12.exe` (v1.00b).
- **Android refuses to install an update ("App not installed as package conflicts"):** the installed APK was signed with a different key (for example, an older unsigned/ephemeral CI build or a local debug build). Official releases from `v1.1.0` onward share one release key, but switching from an ephemeral CI build requires uninstalling the old build first (back up any saves before uninstalling).
- **No background music in game:** `thbgm.dat` (or `thbgm.pak` for TH08) is optional during import. Re-import the game folder with `thbgm.dat` present so the engine can stream BGM.
- **Game exits immediately back to the launcher:** open **Settings** to view and copy the captured launch error report and engine log, then attach it to a GitHub issue along with your Android version, device model, and title code.
- **Missing or broken Japanese glyphs:** the app bundles M PLUS 1p automatically. If a title still shows missing characters, check Font setup in **Settings** or provide a copy of `msgothic.ttc`.

## Developer Mode: inspecting an import

Developer Mode changes what **Play** does on TH07.5, TH19 and TH20. Instead of starting the
game it asks that title's engine to describe the import it just read — archives, entry names
and sizes, resource counts, animation and audio metadata, and what an engine would still have
to implement — and writes one versioned JSON document (`tha-game-inspection`, never more than
10 MiB). Every launch also writes a diagnostic report for the same title, so one Play leaves
both documents. The launcher shows what was found and offers to save either of them wherever
you choose, and **Settings → Developer → Reports** keeps one export row per title — TH07.5,
TH19 and TH20, each with its inspection document and its diagnostic report — while the mode is
on. Nothing is uploaded and no game content is included. With Developer Mode off, Play starts
the game exactly as before.

Every entry and resource carries one of five evidence classes — verified, inferred, unknown,
unsupported, failed — and the document states how much of the import it actually read
(`completeness`), what that title's engine has to implement (`engine_blueprint`, different for
each of the three titles) and what to build next (`engine_development_notes`). The fields, the
evidence classes, the truncation rules and the privacy guarantees are documented in
[`docs/inspection-report.md`](docs/inspection-report.md), with the machine-readable schema in
[`docs/inspection-schema-v2.json`](docs/inspection-schema-v2.json).

## Engines written for this repository (TH07.5, TH19, TH20)

Three of the fifteen engines are not ports: they are Rust engines written here, against
the documented mechanics of their titles. They run in their own process and they read
**your own copy of the game** — import it as you would for the original titles, and the
engine unpacks sprites, soundtracks and the font from the archives you supplied. No game
data is bundled: the APK ships none, and nothing is downloaded.

If the game archive is not usable the engine names the missing files in the launch error
report and stops, rather than running a look-alike without them; a missing soundtrack is
reported the same way and the game runs without it.

| title | engine | notes |
|---|---|---|
| TH07.5 *Immaterial and Missing Power* | `libtha075.so` | arcade / versus / training, eleven characters, spirit gauge and spell declarations |
| TH19 *Unfinished Dream of All Living Ghost* | `libtha19.so` | four charge levels, nineteen characters, ability cards, and the launcher's own two-device multiplayer |
| TH20 *Fossilized Wonders* | `libtha20.so` | six stages, four shot modes, eight anomaly stones |

## Contributions
![lookatmydevbro](screenshots/caption-10.jpg)

## Licensing and third-party acknowledgements

This repository is licensed under the **GNU General Public License v3.0** ([LICENSE](LICENSE)).

Original Touhou Project games (TH06–TH20), characters, music, and official cover artwork belong to **Team Shanghai Alice (ZUN)**. This project is an independent open-source effort and does not distribute copyrighted game files.

License texts, pinned commits, and the machine-readable inventory for the third-party engines, libraries, fonts, patches, and badges in this repository are indexed in [THIRD_PARTY_LICENSES/README.md](THIRD_PARTY_LICENSES/README.md).

For copyright or licensing concerns, email `kilkproduct@protonmail.com` or follow [TAKEDOWN_REQUESTS.md](TAKEDOWN_REQUESTS.md).
