#!/usr/bin/env bash
set -euo pipefail
apk=${1:?usage: check-apk.sh path/to/app.apk}
command -v zipinfo >/dev/null
command -v unzip >/dev/null
command -v readelf >/dev/null
libs=$(zipinfo -1 "$apk" | grep '^lib/arm64-v8a/.*\.so$' || true)
[[ -n "$libs" ]] || { echo 'APK contains no arm64-v8a native libraries' >&2; exit 1; }
if zipinfo -1 "$apk" | grep -E '^lib/.+[.]so$' | grep -qv '^lib/arm64-v8a/'; then
  echo 'Unexpected non-arm64 native library in APK' >&2; exit 1
fi
if zipinfo -1 "$apk" | grep -qiE '\.(dat|ecl|anm|std|end|rpy|ogg|wav|mid|midi|ttc|ttf|otf)$'; then
  echo 'APK contains a game-data/archive/audio/font file; user-owned data must not be bundled' >&2; exit 1
fi
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
while IFS= read -r entry; do
  mkdir -p "$work/$(dirname "$entry")"
  unzip -p "$apk" "$entry" > "$work/$entry"
  file="$work/$entry"
  readelf -h "$file" | grep -q 'AArch64' || { echo "Wrong ELF machine: $entry" >&2; exit 1; }
  aligns=$(readelf -lW "$file" | awk '$1 == "LOAD" {print $NF}')
  [[ -n "$aligns" ]] || { echo "No PT_LOAD segments: $entry" >&2; exit 1; }
  while IFS= read -r align; do
    value=$((align))
    (( value >= 16384 )) || { echo "PT_LOAD alignment below 16 KiB in $entry: $align" >&2; exit 1; }
  done <<< "$aligns"
done <<< "$libs"
sdk_root=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
[[ -n "$sdk_root" ]] || { echo 'ANDROID_HOME/ANDROID_SDK_ROOT is not set' >&2; exit 1; }
zipalign=$(find "$sdk_root/build-tools" -type f -name zipalign | sort -V | tail -1)
[[ -x "$zipalign" ]] || { echo 'zipalign not found in Android SDK build-tools' >&2; exit 1; }
"$zipalign" -c -P 16 -v 4 "$apk"
echo "Verified arm64-v8a ELF and 16 KiB alignment: $apk"
