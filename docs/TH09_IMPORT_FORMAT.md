# Touhou 9 (TH09) On-Device Import Format

Original Touhou game files are **never** bundled with `TH-Android-Launcher`. Users supply their own legally owned copy of *Touhou 9: Phantasmagoria of Flower View* (v1.50a) via Android's Storage Access Framework (`OpenDocumentTree` folder picker).

## Expected User Files

| File | Required? | Source Location in Picked Folder | Private Destination | Validation Performed |
| :--- | :--- | :--- | :--- | :--- |
| `th09.dat` | **Required** | Folder root (case-insensitive) | `<filesDir>/games/th09/th09.dat` | Native C++17 `th09_archive_validator`: verifies `"PBGZ"` magic, decrypts biased 12-byte header (`0x1b, 0x37`), decrypts & LZSS-decompresses file index (`0x3e, 0x9b`), bounds-checks entry offsets, verifies `thbgm.fmt` + TH09-specific entries (`title01.anm`, `pl15.sht`, or `pl00_match.msg`), and rejects `th08.dat` (`th08_0100d.ver`). |
| `thbgm.dat` | Optional | Folder root or `BGM/` / `music/` subfolder | `<filesDir>/games/th09/thbgm.dat` | Native header check: verifies `"ZWAV"` magic and payload > 16 bytes. Corrupt or wrong-game `thbgm.dat` is skipped rather than blocking Play. |
| `msgothic.ttc` | Optional | Folder root | `<filesDir>/games/th09/msgothic.ttc` | TrueType/OpenType/TTC header check (`ttcf`, `OTTO`, `0x00010000`, etc.). When omitted, the launcher supplies its bundled SIL OFL 1.1 `MPLUS1p-Regular.ttf`. |
| `score.dat`, `th09.cfg` | Optional | Folder root | Copied into `<filesDir>/games/th09/` and seeded into `<filesDir>/saves/th09/` on first launch if no save exists yet. | Loaded safely by `PlayerRecords::load` and `GameConfiguration::load`. |

## Atomic Import & Repair

- All selected files are copied to `.incoming-*` temporary files inside `<filesDir>/games/th09/`, validated, and atomically renamed into place only after validation passes.
- Re-selecting the folder in the launcher safely updates or repairs missing/replaced files (such as adding `thbgm.dat` later) without rewriting unchanged files of identical size.
- No extraction of `th09.dat` or re-encoding of `thbgm.dat` is required: `libth09.so` reads both directly.

## Unconfirmed Variants

- Retail releases other than v1.50a (e.g., v1.00a) or third-party repacked archives have not been tested against real retail dumps and are marked unverified until tested with user-owned files.
