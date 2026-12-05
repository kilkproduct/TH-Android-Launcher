# Android release signing and publication

`.github/workflows/android-release.yml` (**TH Android Launcher Release**) runs either when a SemVer tag matching `v*` (for example `v1.1.0`) is pushed or manually from the GitHub **Actions → TH Android Launcher Release → Run workflow** button. `.github/workflows/android.yml` (**TH Android Launcher CI**) also uses the same persistent keystore whenever it is configured in GitHub Secrets so CI artifacts and GitHub Releases share one signing certificate and update cleanly in place on Android.

## Signing secrets

Provision one persistent release keystore (preferred) in GitHub Actions secrets for `kilkproduct/TH-Android-Launcher`:

- `ANDROID_KEYSTORE_BASE64`: base64-encoded JKS/PKCS12 keystore
- `ANDROID_KEYSTORE_PASSWORD`: keystore password
- `ANDROID_KEY_ALIAS`: signing key alias
- `ANDROID_KEY_PASSWORD`: key password

Generate a long-lived release key once on a trusted machine, back it up securely, and stream it to GitHub Secrets without printing it:

```sh
umask 077
keytool -genkeypair -v -keystore th-android-launcher-release.jks \
  -alias th-android-launcher -keyalg RSA -keysize 4096 -validity 10000 \
  -dname 'CN=TH Android Launcher,O=kilkproduct'
base64 -w 0 th-android-launcher-release.jks | gh secret set ANDROID_KEYSTORE_BASE64 --repo kilkproduct/TH-Android-Launcher
```

Alternatively, if only `ANDROID_DEBUG_KEYSTORE_BASE64` is provisioned (alias `touhou-debug`, password `android`), both workflows fall back to that persistent keystore automatically. Never commit any keystore file, never print secret values in logs, and do not rotate the key after publishing unless performing an explicit Android signing-key migration (changing keys prevents Android in-place upgrades).

## APK naming, versioning, and publication

- Gradle builds **`TH Android Launcher.apk`** (`arm64-v8a`) with both v1 and v2 APK signatures enabled and monotonic `versionCode = MAJOR * 10000 + MINOR * 100 + PATCH`.
- Every release verifies the APK with `scripts/check-apk.sh` (ABI, 16 KiB ELF page alignment, JNI/`SDL_main` exports for TH06-TH20, and data-exclusion rules) and checks `apksigner verify` plus exact SHA-256 certificate match against the configured keystore.
- Publication runs in two phases:
  1. Upload `TH Android Launcher.apk` and `SHA256SUMS.txt` to the GitHub Release.
  2. Read back the live GitHub Release asset name and HTTPS URL, update `SHA256SUMS.txt` and `update-manifest.json`, and upload `update-manifest.json` last so the in-app updater only sees complete, verified releases.
- No copyrighted Touhou game data is bundled. Distributing signed APKs triggers GPL-3.0 corresponding-source obligations for the linked TH06 and TH08 engines.
