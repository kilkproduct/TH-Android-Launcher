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
required_libraries=(th06_validation main th06main SDL2 SDL2_image SDL2_ttf SDL3 SDL3_image SDL3_ttf)
for abi in "${expected_abis[@]}"; do
  for library in "${required_libraries[@]}"; do
    grep -q "^lib/$abi/lib$library.so$" <<< "$libs" || {
      echo "Missing required native library lib$library.so for $abi" >&2
      exit 1
    }
  done
done
if zipinfo -1 "$apk" | grep -qiE '\.(dat|pak|ecl|anm|std|end|rpy|ogg|wav|mid|midi|ttc|ttf|otf)$'; then
  echo 'APK contains a game-data/archive/audio/font file; user-owned data must not be bundled' >&2; exit 1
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
sdk_root=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
[[ -n "$sdk_root" ]] || { echo 'ANDROID_HOME/ANDROID_SDK_ROOT is not set' >&2; exit 1; }
zipalign=$(find "$sdk_root/build-tools" -type f -name zipalign | sort -V | tail -1)
[[ -x "$zipalign" ]] || { echo 'zipalign not found in Android SDK build-tools' >&2; exit 1; }
"$zipalign" -c -P 16 -v 4 "$apk"
echo "Verified ABI set [$(tr '\n' ' ' <<< "$actual_abis")], native ELF architecture and 16 KiB alignment: $apk"
