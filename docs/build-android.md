# Android build

## Pinned toolchain

CI uses JDK 17, Gradle 8.13, Android SDK Platform 36, Build Tools 36.0.0, NDK `28.2.13676358`, and CMake 3.22.1. The only configured ABI is `arm64-v8a`. The TH07 engine is pinned in the Android submodule path and depends on its SDL, SDL_image, SDL_ttf, and FreeType source submodules.

## Checkout and build

```sh
git submodule update --init --depth 1 android/app/src/main/cpp/th07-upstream
git -C android/app/src/main/cpp/th07-upstream submodule update --init --depth 1 \
  vendored/SDL vendored/SDL_image vendored/SDL_ttf
git -C android/app/src/main/cpp/th07-upstream/vendored/SDL_ttf \
  submodule update --init --depth 1 external/freetype

cd android
gradle --no-daemon testDebugUnitTest lintDebug assembleDebug
```

The CI debug output is `android/app/build/outputs/apk/debug/TH Android Launcher.apk`. From the repository root, check it with:

```sh
cd ..
bash scripts/check-apk.sh "android/app/build/outputs/apk/debug/TH Android Launcher.apk" arm64-v8a
```

The APK checker requires the configured ABI/native libraries, AArch64 ELF type, 16 KiB PT_LOAD alignment, no game-data-like files, and Android `zipalign` page alignment. It does not test installation, game data, gameplay, audio, device lifecycle, signing, or publication. No game data is included.
