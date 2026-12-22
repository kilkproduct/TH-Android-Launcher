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

[Download](https://github.com/kilkproduct/th-android-launcher/releases/latest) • [Report a Bug](https://github.com/kilkproduct/TH-Android-Launcher/issues) • [Credits](https://github.com/kilkproduct/TH-Android-Launcher/tree/main/THIRD_PARTY_LICENSES)

## Screenshots

![Screenshot 1](screenshots/Untitled20.png)
![Screenshot 2](screenshots/Untitled20_20261209042939.png)
![Screenshot 3](screenshots/Untitled20_20261209043952.png)

## Supported Games

✅ = Fully playable
🚧 = Playable but has issues
❌ = Unplayable but planned to be supported
❌❌ = Not planned to be supported

| Game | Support |
| --- | --- |
| Touhou 1 | ❌ |
| Touhou 2 | ❌ |
| Touhou 3 | ❌ |
| Touhou 4 | ❌ |
| Touhou 5 | ❌ |
| Touhou 6 | ✅ |
| Touhou 7 | ✅ |
| Touhou 7.5 | ❌ |
| Touhou 8 | ✅ |
| Touhou 9 | ✅ |
| Touhou 9.5 | ❌ * |
| Touhou 10 | ✅ |
| Touhou 10.5 | ❌❌ |
| Touhou 11 | ✅ |
| Touhou 12 | ✅ |
| Touhou 12.3 | ❌❌ |
| Touhou 12.5 | ❌❌ |
| Touhou 12.8 | ❌❌ |
| Touhou 13 | ✅ |
| Touhou 13.5 | ❌❌ |
| Touhou 14 | ✅ |
| Touhou 14.3 | ❌❌ |
| Touhou 14.5 | ❌❌ |
| Touhou 15 | ✅ |
| Touhou 15.5 | ❌❌ |
| Touhou 16 | ✅ |
| Touhou 16.5 | ❌❌ |
| Touhou 17 | ✅ |
| Touhou 17.5 | ❌❌ |
| Touhou 18 | ❌❌ |
| Touhou 18.5 | ❌❌ |
| Touhou 19 | 🚧 |
| Touhou 20 | 🚧 |

\* TH09.5 (Shoot the Bullet) ships a native SDL2 / OpenGL ES 2 port in this
build, but it has not yet been verified on a device — see
[docs/th095-port.md](docs/th095-port.md) for what was tested and what was not.

## Installation

**Download the latest release**
1. Visit the [Github Releases](https://github.com/kilkproduct/th-android-launcher/releases/latest) page.
2. Download one of the three APKs based on your CPU Architecture: `THAL.ARM64-v8a.apk` for most modern devices, `THAL.ARMv7.apk` for older 32-bit devices, or `THAL.Universal.apk` if you do not know your CPU Architecture.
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
- **TH09.5:** both `th095.dat` and `thbgm.dat` (Japanese Shoot the Bullet v1.02a); `th095.cfg` and `scoreth095.dat` are copied when present. See [docs/th095-port.md](docs/th095-port.md).
- **TH09, TH10, TH11, TH13–TH20:** the game's main archive (`th09.dat` through `th20.dat`). `thbgm.dat` is optional and streams BGM directly when present.

## Updating The Application

**This application allows the app to be updated in several ways.**

You can update in three ways:

1. **In-app Updater:** Tracks and downloads releases from Github Releases. (Sometimes unreliable)
2. **Obtainium:** Tracks and downloads releases from Github Releases.
3. **Manual Installation:** Download a newer APK from Github Releases manually.

## Troubleshooting

**The button says Import files even after I imported.**
- Make sure you have the necessary game files in the file you import.

**The game immediately exits or is unable to launch.**
- Check the app settings for error logs and create a [Github Issue](https://github.com/kilkproduct/TH-Android-Launcher/issues) with the error log if you are unable to fix the issue.

**There is no background music.**
- Make sure your imported file has BGM files.

**The in-app installer cannot download an update.**
- Make sure you enabled allow unknown sources for the app to install the update, or alternatively, go to the Github Releases page and download the latest release.

For additional help, create a [Github Issue](https://github.com/kilkproduct/TH-Android-Launcher/issues)

## Support the project
If you find TH Android Launcher useful, consider:
- Starring the project
- Reporting bugs and issues
- Sharing the project with others

Every contribution helps improve the project.

## Contributions

Contributions, bug reports, and suggestions are welcome!

**If you would like to contribute:**

- Fork this repository.
- Create a branch for your changes.
- Make your changes and test them.
- Submit a Pull Request with a clear description.

**For bugs, please include:**

- Your Android version.
- Your device model.
- The affected Touhou game.
- Steps to reproduce the issue.
- Relevant error reports or logs.

You can submit bug reports through GitHub Issues.

## Licensing and third-party acknowledgements

This repository is licensed under the **GNU General Public License v3.0** ([LICENSE](LICENSE)).

Touhou Project, its games, characters, music, and associated intellectual property belong to their respective rights holders, and Team Shanghai Alice (ZUN).

TH Android Launcher is an independent open-source project and is not affiliated with or endorsed by Team Shanghai Alice (ZUN).

This project does not distribute copyrighted games or contain copyrighted material except for cover images.

Third-party engine and library licenses are documented in [THIRD_PARTY_LICENSES](THIRD_PARTY_LICENSES/README.md).

For copyright or licensing concerns, please refer to [TAKEDOWN_REQUESTS](TAKEDOWN_REQUESTS.md).

---

![lookatmydevbro](screenshots/caption-10.jpg)
