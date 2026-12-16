<div align="center">

<img src="android/app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" alt="TH Android Launcher icon" width="96" height="96" />

# TH Android Launcher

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

## Overview

**TH Android Launcher** is a project that aims to make all Windows Touhou games playable on Android.
This project brings Touhou 6-20 to Android.
Instead of requiring a separate application for every game, TH Android Launcher provides one app for managing and launching supported titles.

## Screenshots

![Screenshot 1](screenshots/Untitled20.png)
![Screenshot 2](screenshots/Untitled20_20261209042939.png)
![Screenshot 3](screenshots/Untitled20_20261209043952.png)

## Supported Games

✅ = Fully playable
🚧 = Playable but has issues
❌ = Unplayable

| Game | Support |
| --- | --- |
| Touhou 6 | ✅ |
| Touhou 7 | ✅ |
| Touhou 7.5 | ❌ |
| Touhou 8 | ✅ |
| Touhou 9 | ✅ |
| Touhou 9.5 | ❌ |
| Touhou 10 | ✅ |
| Touhou 10.5 | ❌ |
| Touhou 11 | ✅ |
| Touhou 12 | ✅ |
| Touhou 12.3 | ❌ |
| Touhou 12.5 | ❌ |
| Touhou 12.8 | ❌ |
| Touhou 13 | ✅ |
| Touhou 13.5 | ❌ |
| Touhou 14 | ✅ |
| Touhou 14.3 | ❌ |
| Touhou 14.5 | ❌ |
| Touhou 15 | ✅ |
| Touhou 15.5 | ❌ |
| Touhou 16 | ✅ |
| Touhou 16.5 | ❌ |
| Touhou 17 | ✅ |
| Touhou 17.5 | ❌ |
| Touhou 18 | ✅ |
| Touhou 18.5 | ❌ |
| Touhou 19 | 🚧 |
| Touhou 20 | 🚧 |

## Installation

**Download the latest release**
1. Visit the [Github Releases](https://github.com/kilkproduct/th-android-launcher/releases/latest) page.
2. Download one of the three APKs based on your CPU Architecture. If you do not know your CPU Architecture, download the Universal APK.
3. Install the APK from your downloads.
4. Open the application and import your game files.

## Importing Games

Copy your game folder onto your Android device (for example under `Downloads/Touhou/th07/`), then import it inside the launcher:

1. Transfer your game files to your Android device.
2. Open TH Android Launcher.
3. Select the game you want to import.
4. Tap Import.
5. Select the corresponding game folder.
6. Wait for validation and importing to finish.

Required files vary slightly by game:

- **TH06:** the PBG3 archive set (`紅魔郷CM.dat` / `th06e_CM.dat` through `*TL.dat`).
- **TH07:** `th07.dat` (`thbgm.dat` is optional for music).
- **TH08:** `th08.dat` or `th08.pak` (`thbgm.dat` or `thbgm.pak` is optional).
- **TH12:** both `th12.dat` and `th12.exe` (Japanese v1.00b).
- **TH09, TH10, TH11, TH13–TH20:** the game's main archive (`th09.dat` through `th20.dat`). `thbgm.dat` is optional and streams BGM directly when present.

## Updating

This application allows the app to be updated in several ways.

You can update in three ways:

1. **In-app Updater:** Tracks and downloads releases from Github Releases. (Sometimes unreliable)
2. **Obtainium:** Tracks and downloads releases from Github Releases.
3. **Manual Installation:** Download a newer APK from Github Releases manually.

## Troubleshooting

- **Play stays disabled after importing a folder:** confirm the required archive for that title is inside the selected folder and is not corrupted. TH12 specifically requires both `th12.dat` and `th12.exe` (v1.00b).
- **Android refuses to install an update ("App not installed as package conflicts"):** the installed APK was signed with a different key (for example, an older unsigned/ephemeral CI build or a local debug build). Official releases from `v1.1.0` onward share one release key, but switching from an ephemeral CI build requires uninstalling the old build first (back up any saves before uninstalling).
- **No background music in game:** `thbgm.dat` (or `thbgm.pak` for TH08) is optional during import. Re-import the game folder with `thbgm.dat` present so the engine can stream BGM.
- **Game exits immediately back to the launcher:** open **Settings** to view and copy the captured launch error report and engine log, then attach it to a GitHub issue along with your Android version, device model, and title code.
- **Missing or broken Japanese glyphs:** the app bundles M PLUS 1p automatically. If a title still shows missing characters, check Font setup in **Settings** or provide a copy of `msgothic.ttc`.

## Contributions
![lookatmydevbro](screenshots/caption-10.jpg)

## Licensing and third-party acknowledgements

This repository is licensed under the **GNU General Public License v3.0** ([LICENSE](LICENSE)).

Original Touhou Project games (TH06–TH20), characters, music, and official cover artwork belong to **Team Shanghai Alice (ZUN)**. This project is an independent open-source effort and does not distribute copyrighted game files.

License texts, pinned commits, and the machine-readable inventory for the third-party engines, libraries, fonts, patches, and badges in this repository are indexed in [THIRD_PARTY_LICENSES/README.md](THIRD_PARTY_LICENSES/README.md).

For copyright or licensing concerns, email `kilkproduct@protonmail.com` or follow [TAKEDOWN_REQUESTS.md](TAKEDOWN_REQUESTS.md).
