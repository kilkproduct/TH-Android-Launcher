#!/usr/bin/env bash
set -euo pipefail
apk=${1:?usage: check-apk.sh path/to/app.apk [comma-separated-abis]}
expected_csv=${2:-arm64-v8a}
command -v zipinfo >/dev/null
command -v unzip >/dev/null
command -v readelf >/dev/null
IFS=, read -r -a expected_abis <<< "$expected_csv"
[[ ${#expected_abis[@]} -gt 0 ]] || { echo 'No expected Android ABI was specified' >&2; exit 1; }
libs=$(zipinfo -1 "$apk" | grep '^lib/[^/].*/[^/]*\.so$' || true)
[[ -n "$libs" ]] || { echo 'APK contains no native libraries' >&2; exit 1; }
actual_abis=$(printf '%s\n' "$libs" | sed -n 's#^lib/\([^/]*\)/.*\.so$#\1#p' | sort -u)
expected_sorted=$(printf '%s\n' "${expected_abis[@]}" | sort -u)
[[ "$actual_abis" == "$expected_sorted" ]] || {
  echo "APK ABI set differs: expected [$(tr '\n' ' ' <<< "$expected_sorted")], found [$(tr '\n' ' ' <<< "$actual_abis")]" >&2
  exit 1
}
# The app promises a working font out of the box. That promise is only true if the
# file and its licence are really in the APK, so both are checked here rather than
# trusted to the build.
required_assets=(
  assets/font/MPLUS1p-Regular.ttf
  assets/licenses/MPLUS1p-OFL-1.1.txt
)
entries=$(zipinfo -1 "$apk")
for asset in "${required_assets[@]}"; do
  grep -qxF "$asset" <<< "$entries" || { echo "APK is missing $asset" >&2; exit 1; }
done
# A zero-byte or truncated font would install and then fail exactly like a missing
# one, which is the failure this font exists to prevent.
font_size=$(unzip -l "$apk" assets/font/MPLUS1p-Regular.ttf | awk '/MPLUS1p-Regular.ttf/ {print $1}' | head -n 1)
[[ "$font_size" =~ ^[0-9]+$ ]] || {
  echo "Could not read the bundled font's size from the APK ($font_size)" >&2
  exit 1
}
(( font_size > 100000 )) || {
  echo "Bundled font looks truncated ($font_size bytes)" >&2
  exit 1
}

required_libraries=(th06_validation main th06main th08 th09 th10 th11 th12 th13 th14 th15 th16 th17 th18 th19 th20 SDL2 SDL2_image SDL2_ttf SDL3 SDL3_image SDL3_ttf)
for abi in "${expected_abis[@]}"; do
  for library in "${required_libraries[@]}"; do
    grep -q "^lib/$abi/lib$library.so$" <<< "$libs" || {
      echo "Missing required native library lib$library.so for $abi" >&2
      exit 1
    }
  done
done
# Nothing the player must supply may be bundled: game data, archives, executables,
# audio, or any font other than the one open-licensed font this app ships on purpose.
# That font is named explicitly rather than exempted by extension, so a second font
# cannot slip in unnoticed.
stray_data=$(zipinfo -1 "$apk" | grep -iE '\.(dat|exe|pak|ecl|anm|std|end|rpy|ogg|wav|mid|midi|ttc|ttf|otf)$' |
  grep -vxF 'assets/font/MPLUS1p-Regular.ttf' || true)
if [[ -n "$stray_data" ]]; then
  echo 'APK contains a game-data/archive/audio/font file; user-owned data must not be bundled:' >&2
  echo "$stray_data" >&2
  exit 1
fi
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
while IFS= read -r entry; do
  abi=${entry#lib/}; abi=${abi%%/*}
  mkdir -p "$work/$(dirname "$entry")"
  unzip -p "$apk" "$entry" > "$work/$entry"
  file="$work/$entry"
  machine=$(readelf -h "$file" | sed -n 's/^[[:space:]]*Machine:[[:space:]]*//p')
  case "$abi:$machine" in
    arm64-v8a:AArch64) ;;
    *) echo "ELF machine $machine does not match ABI $abi: $entry" >&2; exit 1 ;;
  esac
  aligns=$(readelf -lW "$file" | awk '$1 == "LOAD" {print $NF}')
  [[ -n "$aligns" ]] || { echo "No PT_LOAD segments: $entry" >&2; exit 1; }
  while IFS= read -r align; do
    value=$((align))
    (( value >= 16384 )) || { echo "PT_LOAD alignment below 16 KiB in $entry: $align" >&2; exit 1; }
  done <<< "$aligns"
done <<< "$libs"
# A JNI method is only found if the library the app *names* exports it. This app
# has four libraries and a JNI surface spread across two of them, so "the library
# is packaged" is not the same claim as "the symbol is where it is looked for" --
# a mismatch here throws UnsatisfiedLinkError, which on a phone means Play closes
# with nothing on screen. Each entry is: Kotlin/Java class, its declared JNI
# method, and the library that must implement it.
#
# The class -> library mapping mirrors the loadLibrary() calls in the Kotlin: it is
# the only place that knows which .so to ask, and it is not derivable from the
# build, so it is written out here and checked against the APK.
jni_expectations=(
  # libth06_validation.so holds the bridge (jni_bridge.cpp) and the crash records.
  "org/touhou/android/Th06Native.setStoragePaths:th06_validation"
  "org/touhou/android/Th06Native.lastLaunchFailure:th06_validation"
  "org/touhou/android/Th06Native.lastFatalMessage:th06_validation"
  "org/touhou/android/Th06Native.beginSession:th06_validation"
  "org/touhou/android/Th06Native.endSession:th06_validation"
  "org/touhou/android/Th06Native.isInPauseMenu:th06_validation"
  "org/touhou/android/Th07GameActivity.nativeIsInPauseMenu:main"
  "org/touhou/android/Th07Native.hasSupportedGameVersion:th06_validation"
  "org/touhou/android/Th08Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th08Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th09Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th09Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th09GameActivity.nativeSetPaths:th09"
  "org/touhou/android/Th09GameActivity.nativeSetAudioFocus:th09"
  "org/touhou/android/Th09GameActivity.nativeSetTouchVector:th09"
  "org/touhou/android/Th09GameActivity.nativeIsInPauseMenu:th09"
  "org/touhou/android/Th09GameActivity.nativeNetworkBegin:th09"
  "org/touhou/android/Th09GameActivity.nativeNetworkReceive:th09"
  "org/touhou/android/Th09GameActivity.nativeNetworkEnd:th09"
  "org/touhou/android/Th09GameActivity.nativeNetworkInfo:th09"
  "org/touhou/android/Th10Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th10Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th10GameActivity.nativeSetPaths:th10"
  "org/touhou/android/Th10GameActivity.nativeSetAudioFocus:th10"
  "org/touhou/android/Th10GameActivity.nativeSetTouchVector:th10"
  "org/touhou/android/Th10GameActivity.nativeIsInPauseMenu:th10"
  "org/touhou/android/Th10GameActivity.nativeIsInGameplay:th10"
  "org/touhou/android/Th11Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th11Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th11GameActivity.nativeSetPaths:th11"
  "org/touhou/android/Th11GameActivity.nativeSetAudioFocus:th11"
  "org/touhou/android/Th11GameActivity.nativeSetTouchVector:th11"
  "org/touhou/android/Th11GameActivity.nativeIsInPauseMenu:th11"
  "org/touhou/android/Th11GameActivity.nativeIsInGameplay:th11"
  "org/touhou/android/Th12Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th12Native.isValidExecutable:th06_validation"
  "org/touhou/android/Th12Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th12GameActivity.nativeSetPaths:th12"
  "org/touhou/android/Th12GameActivity.nativeSetAudioFocus:th12"
  "org/touhou/android/Th12GameActivity.nativeSetTouchVector:th12"
  "org/touhou/android/Th12GameActivity.nativeIsInPauseMenu:th12"
  "org/touhou/android/Th12GameActivity.nativeIsInGameplay:th12"
  "org/touhou/android/Th13Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th13Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th13GameActivity.nativeSetPaths:th13"
  "org/touhou/android/Th13GameActivity.nativeSetAudioFocus:th13"
  "org/touhou/android/Th13GameActivity.nativeSetTouchVector:th13"
  "org/touhou/android/Th13GameActivity.nativeIsInPauseMenu:th13"
  "org/touhou/android/Th13GameActivity.nativeIsInGameplay:th13"
  "org/touhou/android/Th14Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th14Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th14GameActivity.nativeSetPaths:th14"
  "org/touhou/android/Th14GameActivity.nativeSetAudioFocus:th14"
  "org/touhou/android/Th14GameActivity.nativeSetTouchVector:th14"
  "org/touhou/android/Th14GameActivity.nativeIsInPauseMenu:th14"
  "org/touhou/android/Th14GameActivity.nativeIsInGameplay:th14"
  "org/touhou/android/Th15Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th15Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th15GameActivity.nativeSetPaths:th15"
  "org/touhou/android/Th15GameActivity.nativeSetAudioFocus:th15"
  "org/touhou/android/Th15GameActivity.nativeSetTouchVector:th15"
  "org/touhou/android/Th15GameActivity.nativeIsInPauseMenu:th15"
  "org/touhou/android/Th15GameActivity.nativeIsInGameplay:th15"
  "org/touhou/android/Th16Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th16Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th16GameActivity.nativeSetPaths:th16"
  "org/touhou/android/Th16GameActivity.nativeSetAudioFocus:th16"
  "org/touhou/android/Th16GameActivity.nativeSetTouchVector:th16"
  "org/touhou/android/Th16GameActivity.nativeIsInPauseMenu:th16"
  "org/touhou/android/Th16GameActivity.nativeIsInGameplay:th16"
  "org/touhou/android/Th17Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th17Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th17GameActivity.nativeSetPaths:th17"
  "org/touhou/android/Th17GameActivity.nativeSetAudioFocus:th17"
  "org/touhou/android/Th17GameActivity.nativeSetTouchVector:th17"
  "org/touhou/android/Th17GameActivity.nativeIsInPauseMenu:th17"
  "org/touhou/android/Th17GameActivity.nativeIsInGameplay:th17"
  "org/touhou/android/Th18Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th18Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th18GameActivity.nativeSetPaths:th18"
  "org/touhou/android/Th18GameActivity.nativeSetAudioFocus:th18"
  "org/touhou/android/Th18GameActivity.nativeSetTouchVector:th18"
  "org/touhou/android/Th18GameActivity.nativeIsInPauseMenu:th18"
  "org/touhou/android/Th18GameActivity.nativeIsInGameplay:th18"
  "org/touhou/android/Th19Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th19Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th19GameActivity.nativeSetPaths:th19"
  "org/touhou/android/Th19GameActivity.nativeSetAudioFocus:th19"
  "org/touhou/android/Th19GameActivity.nativeSetTouchVector:th19"
  "org/touhou/android/Th19GameActivity.nativeIsInPauseMenu:th19"
  "org/touhou/android/Th19GameActivity.nativeIsInGameplay:th19"
  "org/touhou/android/Th20Native.isValidContentArchive:th06_validation"
  "org/touhou/android/Th20Native.isValidBgmArchive:th06_validation"
  "org/touhou/android/Th20GameActivity.nativeSetPaths:th20"
  "org/touhou/android/Th20GameActivity.nativeSetAudioFocus:th20"
  "org/touhou/android/Th20GameActivity.nativeSetTouchVector:th20"
  "org/touhou/android/Th08BoardNative.setKey:th08"
  "org/touhou/android/Th08BoardNative.setStick:th08"
  "org/touhou/android/Th08BoardNative.clearInput:th08"
  "org/touhou/android/Th08BoardNative.isPauseMenu:th08"
  "org/touhou/android/Th08PatchNative.call:th08"
  "org/touhou/android/Pbg3Native.hasVersionEntry:th06_validation"
  "org/touhou/android/Pbg3Native.indexEntryNames:th06_validation"
)
for expectation in "${jni_expectations[@]}"; do
  owner=${expectation##*:}
  member=${expectation%%:*}
  class_path=${member%.*}
  method=${member##*.}
  # JNI name mangling for this surface is just "/" -> "_": no underscores and no
  # "$" appear in these class names, so the escaped forms do not apply.
  symbol="Java_${class_path//\//_}_$method"
  for abi in "${expected_abis[@]}"; do
    library="$work/lib/$abi/lib$owner.so"
    # The symbol must be defined (T) and exported, not merely referenced.
    #
    # This is one awk pass over the whole table, not "readelf | awk | grep -q".
    # A real .so exports enough symbols to overflow a pipe buffer, so a "grep -q"
    # consumer stops at the first match while the producer still has bytes to write;
    # the producer then dies of SIGPIPE and "set -o pipefail" reports the pipeline
    # as failed for a symbol that was found. That is a false negative -- it fails a
    # correct APK, and it does so intermittently depending on buffering. Reading the
    # whole table removes both the race and the dependency on table size.
    #
    # The name is compared with any "@version" suffix stripped, so a toolchain that
    # emits versioned dynamic symbols cannot hide a symbol that is really there.
    if ! readelf --wide --dyn-syms "$library" 2>/dev/null |
      awk -v want="$symbol" '
        { name = $8; sub(/@.*/, "", name) }
        $4 == "FUNC" && $7 != "UND" { exported++; if (name == want) found = 1 }
        END { exit(found ? 0 : 1) }
      '; then
      echo "lib$owner.so for $abi does not export $symbol" >&2
      echo "  $class_path.$method would throw UnsatisfiedLinkError at runtime." >&2
      # Show which JNI entry points this library *does* export. That is the whole
      # question at stake here, and it is small enough to read in a CI log.
      seen=$(readelf --wide --dyn-syms "$library" 2>/dev/null |
        awk '$4 == "FUNC" && $7 != "UND" { sub(/@.*/, "", $8); if ($8 ~ /^Java_/) print $8 }' |
        sort || true)
      if [[ -n "$seen" ]]; then
        echo "  JNI entry points this library does export:" >&2
        printf '    %s\n' $seen >&2
      else
        echo "  This library exports no JNI entry points at all." >&2
      fi
      exit 1
    fi
  done
done

# Verify libth08.so exports NativeActivity's ANativeActivity_onCreate / android_main entry.
for abi in "${expected_abis[@]}"; do
  th08_lib="$work/lib/$abi/libth08.so"
  if ! readelf --wide --dyn-syms "$th08_lib" 2>/dev/null |
    awk '
      { name = $8; sub(/@.*/, "", name) }
      $4 == "FUNC" && $7 != "UND" && (name == "ANativeActivity_onCreate" || name == "android_main") { found = 1 }
      END { exit(found ? 0 : 1) }
    '; then
    echo "libth08.so for $abi does not export ANativeActivity_onCreate or android_main" >&2
    exit 1
  fi
  th09_lib="$work/lib/$abi/libth09.so"
  if ! readelf --wide --dyn-syms "$th09_lib" 2>/dev/null |
    awk '
      { name = $8; sub(/@.*/, "", name) }
      $4 == "FUNC" && $7 != "UND" && name == "SDL_main" { found = 1 }
      END { exit(found ? 0 : 1) }
    '; then
    echo "libth09.so for $abi does not export SDL_main" >&2
    exit 1
  fi
  th12_lib="$work/lib/$abi/libth12.so"
  if ! readelf --wide --dyn-syms "$th12_lib" 2>/dev/null |
    awk '
      { name = $8; sub(/@.*/, "", name) }
      $4 == "FUNC" && $7 != "UND" && name == "SDL_main" { found = 1 }
      END { exit(found ? 0 : 1) }
    '; then
    echo "libth12.so for $abi does not export SDL_main" >&2
    exit 1
  fi
  th18_lib="$work/lib/$abi/libth18.so"
  if ! readelf --wide --dyn-syms "$th18_lib" 2>/dev/null |
    awk '
      { name = $8; sub(/@.*/, "", name) }
      $4 == "FUNC" && $7 != "UND" && name == "SDL_main" { found = 1 }
      END { exit(found ? 0 : 1) }
    '; then
    echo "libth18.so for $abi does not export SDL_main" >&2
    exit 1
  fi
done

sdk_root=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
[[ -n "$sdk_root" ]] || { echo 'ANDROID_HOME/ANDROID_SDK_ROOT is not set' >&2; exit 1; }
zipalign=$(find "$sdk_root/build-tools" -type f -name zipalign | sort -V | tail -1)
[[ -x "$zipalign" ]] || { echo 'zipalign not found in Android SDK build-tools' >&2; exit 1; }
"$zipalign" -c -P 16 -v 4 "$apk"
echo "Verified ABI set [$(tr '\n' ' ' <<< "$actual_abis")], native ELF architecture and 16 KiB alignment: $apk"
