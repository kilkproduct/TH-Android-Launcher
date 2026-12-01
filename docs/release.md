# Android release signing and publication

`.github/workflows/android-release.yml` runs only for pushed version tags matching `v*`. It requires one persistent Actions secret, `ANDROID_DEBUG_KEYSTORE_BASE64`, containing the dedicated debug keystore. The keystore alias and passwords are fixed in the workflow/build configuration (`touhou-debug` / `android`). To provision the one secret, generate a long-lived key once on a trusted machine (do not regenerate it for each release), then stream its base64 encoding directly into GitHub CLI without printing it:

```sh
umask 077
keytool -genkeypair -v -keystore touhou-debug.jks -storepass android -keypass android \
  -alias touhou-debug -keyalg RSA -keysize 2048 -validity 10000 \
  -dname 'CN=Touhou Native Android Debug,O=Personal Debug Signing'
base64 touhou-debug.jks | gh secret set ANDROID_DEBUG_KEYSTORE_BASE64 --repo kilkproduct/TouhouAndroidNative
```

Securely back up the keystore; never commit it or regenerate it after a release. The workflow fails early if the secret is absent, decodes it only into the runner's temporary directory, and verifies that the built APK certificate matches that keystore. `gh secret list` was attempted but GitHub returned HTTP 403, so secret presence/configuration is unknown; do not claim it is configured.

The workflow initializes the pinned TH07 engine and dependencies, runs native regression tests and Android unit tests/lint, and builds one unsplit debug APK with only the currently supported `arm64-v8a` ABI. The artifact is named exactly `Touhou-Native-Android-Universal.apk` for release compatibility; “universal” means the single unsplit APK artifact, **not** a multi-ABI APK. No ABI-specific variants and no AAB are published. It checks package contents/alignment/signature, creates `SHA256SUMS.txt`, and publishes both assets directly to a GitHub Release.

This deliberately uses a stable dedicated **debug-level** signing identity, not production signing. It is not production-grade publisher identity verification. Keep the keystore stable and restrict access to the secret: replacing it breaks update installation for users of earlier APKs unless an explicit Android signing-key migration is performed. Never commit the keystore or print its contents. Before tagging, review the commit, protect release tags, and provision/test the Actions secret through repository settings. The workflow has not run on this branch; no APK, checksum, or Release has been produced here.

A prior CI result for the pinned TH07 integration established an ARM64 package build/static checks, but the present launcher edits have not been rebuilt. TH07 device launch, gameplay, BGM/SFX, transitions, volume, pause/resume, and cleanup remain unverified. TH06 now links the real decompilation's portable fork (`GensokyoClub/th06`, GPL-3.0) and the ARM64 APK builds with `libth06main.so` packaged; a simulation previously described as a TH06 engine was removed because it rendered invented content rather than the imported game. TH06 device launch, gameplay and audio are unverified, so build success must not be described as playability. Publishing a binary also triggers GPL-3.0 corresponding-source obligations. TH08 remains blocked until all pre-Phase-3 gates pass and is not integrated. No original game data is bundled. Build/package checks and documentation are not evidence of playability or audio acceptance; do not publish a stable tag until required acceptance evidence is actually reviewed.
