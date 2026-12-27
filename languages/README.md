# Language repository

This directory holds the catalogue skeleton for the launcher's own language
repository: `manifest.json` with `"status": "catalogue"` (schema, upstream
attribution, the 16 languages this build offers; per-game packages empty).

The real packages — `lang_<code>-<game>.zip` plus a full
`"status": "published"` manifest with per-package SHA-256 hashes — are built
by `scripts/build_language_packages.py` from Touhou Patch Center (thpatch),
verified, and committed by CI to the **`language-data` branch** of this
repository under `languages/`. That branch is the distribution home: the app
discovers languages from its manifest and downloads packages from there
(verifying SHA-256 before installing) — never from thpatch.net, a GitHub
Release, or a CI artifact. This branch (source) intentionally carries no
translation binaries.

Full documentation: `docs/localization.md`, section *Language repository*
(layout, manifest format, packaging, signing setup, adding/updating
languages, troubleshooting, attribution).

Regenerate this skeleton after catalogue changes:

```
python3 scripts/build_language_packages.py --catalogue-only --out languages
```
