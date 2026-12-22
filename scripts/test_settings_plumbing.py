#!/usr/bin/env python3
"""Static contracts for the launcher's settings plumbing.

Two bugs motivated this file, and neither is visible to a compiler:

1. The settings screen kept `rememberSaveable { mutableStateOf(setting) }` copies of
   values the activity owned. They seeded once, so a tap stored the preference but
   drew nothing, and a slider snapped back under the finger. Every setting only
   looked applied after the screen was reopened.
2. Only TH07.5 handed the control method to its touch board, so "Control method"
   changed a value that fourteen other games never read.
3. The same thing happened again with the arrow pad's side: the setting was stored,
   drawn in the settings screen, and read by one board out of sixteen.

Both are wiring, spread over sixteen activities and seventeen boards, which is
exactly the kind of thing that silently rots. These checks read the real files.
They are not a substitute for `testDebugUnitTest` or a device.

Run with: python3 -m unittest -v scripts/test_settings_plumbing.py
"""

from __future__ import annotations

import re
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
MAIN = REPO_ROOT / "android" / "app" / "src" / "main" / "java" / "org" / "touhou" / "android"
SCREENS = MAIN / "LauncherScreens.kt"
ACTIVITY = MAIN / "MainActivity.kt"

# Every game activity that builds a board, in either language.
ACTIVITY_GLOBS = ("Th*GameActivity.kt", "Th*GameActivity.java")

# The touch settings a game activity must read when it builds a board.
SETTINGS_READS = (
    "TouchPreferences.buttonSize(prefs)",
    "TouchPreferences.buttonOpacity(prefs)",
    "TouchPreferences.joystickDeadZone(prefs)",
    "TouchPreferences.controlMethod(prefs)",
    "TouchPreferences.arrowPadSide(prefs)",
)


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def game_activities() -> list[Path]:
    found: list[Path] = []
    for pattern in ACTIVITY_GLOBS:
        found += sorted(MAIN.glob(pattern))
    return found


def board_construction(path: Path) -> str:
    """The text around the `ThXXTouchBoard(...)` construction in an activity.

    TH06/TH07.5 build the board in `attachTouchBoard()`; TH08 builds it in
    `ensureTouchBoardShown()`; the Java titles differ again. Anchor on the
    construction itself rather than on the name of the function holding it.
    """
    text = read(path)
    match = re.search(r"new Th\d+TouchBoard\(", text) or re.search(r"= Th\d+TouchBoard\(", text)
    if not match:
        return ""
    start = max(0, match.start() - 600)
    end = min(len(text), text.find(");", match.start()) if ");" in text[match.start():] else len(text))
    if end <= match.start():
        end = min(len(text), match.start() + 600)
    return text[start:end]


class SettingsPlumbingTest(unittest.TestCase):

    def test_every_game_activity_reads_all_touch_settings(self) -> None:
        # A board built without one of these is a setting that game ignores.
        activities = game_activities()
        self.assertGreaterEqual(len(activities), 16, f"expected every title, found {len(activities)}")
        missing: list[str] = []
        for path in activities:
            block = board_construction(path)
            self.assertTrue(block, f"{path.name}: no attachTouchBoard() to inspect")
            for read_call in SETTINGS_READS:
                # TH07.5 runs its own board whatever the shared movement setting
                # says: a fighter's pad is not one of the danmaku schemes, and the
                # setting chooses between schemes this game does not have. Every
                # other game still owes the setting its read.
                if path.name == "Th075GameActivity.kt" and "controlMethod" in read_call:
                    continue
                if read_call not in block:
                    missing.append(f"{path.name} -> {read_call}")
        self.assertEqual([], missing, "these boards ignore a stored setting:\n" + "\n".join(missing))

    def test_th075_activity_always_builds_its_own_board(self) -> None:
        # TH07.5's controls are a fighter's, not the shared board's movement schemes,
        # so its activity pins the TH075 method instead of forwarding the stored one.
        # If this fires, someone reattached the shared board to the game.
        path = MAIN / "Th075GameActivity.kt"
        self.assertIn("TouchBoard.CONTROL_METHOD_TH075", board_construction(path))
        self.assertNotIn("TouchPreferences.controlMethod(prefs)", read(path))

    def test_every_board_forwards_the_control_method(self) -> None:
        # The property is that the argument reaches the shared view, not that the call
        # is written on one line: this used to match the whole `: TouchBoardView(...)`
        # call as a single formatted string, so adding an argument to the super call --
        # a change with nothing to do with the control method -- failed the test.
        boards = sorted(MAIN.glob("Th*TouchBoard.kt"))
        self.assertGreaterEqual(len(boards), 16, f"expected every board, found {len(boards)}")
        missing = []
        for path in boards:
            text = read(path)
            call = re.search(r":\s*TouchBoardView\((.*?)\)\s*\{", text, re.S)
            if call is None or "controlMethod" not in call.group(1):
                missing.append(path.name)
        self.assertEqual([], missing, f"boards that drop the control method: {missing}")

    def test_every_board_forwards_the_arrow_pad_side(self) -> None:
        # Every board can draw the pad -- which scheme to draw is the control method's
        # job -- so every board has to forward the side the player chose. This is the
        # check that was missing when only TH07.5 had a pad side: TH06, the game the
        # setting is for, ignored it.
        boards = sorted(MAIN.glob("Th*TouchBoard.kt"))
        self.assertGreaterEqual(len(boards), 16, f"expected every board, found {len(boards)}")
        missing: list[str] = []
        for path in boards:
            text = read(path)
            call = re.search(r":\s*TouchBoardView\((.*?)\)\s*\{", text, re.S)
            if call is None:
                missing.append(f"{path.name} (no TouchBoardView super call)")
            elif "arrowPadSide" not in call.group(1):
                missing.append(f"{path.name} (super call drops the pad side)")
            elif "arrowPadSide: TouchBoard.Handedness? = null" not in text:
                missing.append(f"{path.name} (no arrowPadSide parameter)")
        self.assertEqual([], missing, "boards that drop the pad side:\n" + "\n".join(missing))

    def test_arrow_key_mode_cannot_drive_the_stick_as_well(self) -> None:
        # Two fingers on two inputs would move the player twice; the guard belongs in
        # the shared view, not in each game's board.
        text = read(MAIN / "TouchBoardView.kt")
        self.assertIn("if (controlMethod == TouchBoard.CONTROL_METHOD_ARROW_KEYS) return", text)
        self.assertNotIn("FLAG_WATCH_OUTSIDE_TOUCH", read(MAIN / "SystemMonitorManager.kt"))

    def test_settings_are_not_shadowed_in_a_local_remember(self) -> None:
        # The exact shape of the bug: a local copy that the setter never writes back.
        text = read(SCREENS)
        shadowed = re.findall(
            r"var (\w+) by rememberSaveable \{ mutableStateOf\(\1\) \}",
            text,
        )
        self.assertEqual([], shadowed, f"settings shadowed by a rememberSaveable: {shadowed}")

    def test_each_setting_is_activity_state_and_persisted_by_its_setter(self) -> None:
        text = read(ACTIVITY)
        expected = {
            "gpuMode": "TouchPreferences.GPU_MODE",
            "touchControlMethod": "TouchPreferences.CONTROL_METHOD",
            "touchButtonSize": "TouchPreferences.BUTTON_SIZE",
            "touchButtonOpacity": "TouchPreferences.BUTTON_OPACITY",
            "touchJoystickDeadZone": "TouchPreferences.JOYSTICK_DEAD_ZONE",
            "translationLanguage": "TouchPreferences.TRANSLATION_LANGUAGE",
        }
        for field, key in expected.items():
            self.assertTrue(
                f"private var {field} by mutableStateOf" in text,
                f"{field} must be observable state or the UI cannot follow it",
            )
            # The setter writes the state and then the store, so the assignment has
            # to sit just above the putString that stores it.
            store_at = text.find(f"putString({key}")
            self.assertGreater(store_at, 0, f"nothing persists {key}")
            window = text[max(0, store_at - 400) : store_at]
            self.assertTrue(
                f"{field} =" in window,
                f"{field}'s setter persists {key} without assigning the state first",
            )

    def test_the_settings_screen_installs_for_a_game_not_a_language(self) -> None:
        # The old call passed the language code where a game id belonged, which is
        # why "Install translation" never installed anything.
        text = read(SCREENS)
        self.assertTrue(
            "onInstallTranslation(translationLanguage)" not in text,
            "the settings screen is still passing a language code where a game id belongs",
        )
        self.assertIn("onInstallTranslation(title.id, translationLanguage)", text)

    def test_the_install_targets_are_the_imported_patchable_titles(self) -> None:
        # Game Languages now lists every imported patch-supported title and
        # gates each row on the discovered patch metadata, instead of hiding
        # titles the selected language cannot cover. The targets are still
        # exactly the imported, patchable titles; availability is per row.
        text = read(SCREENS)
        self.assertIn("installedMap[title.id] == true && PatchInstallPlan.supportedFor(title.id)", text)
        self.assertIn("TranslationLanguages.availability(", text)
        self.assertIn("TranslationLanguages.Availability.AVAILABLE", text)

    def test_the_monitor_is_draggable_and_pinchable(self) -> None:
        view = read(MAIN / "SystemMonitorView.kt")
        self.assertIn("override fun onTouchEvent(event: MotionEvent): Boolean", view)
        self.assertIn("onDrag?.invoke(dx, dy)", view)
        self.assertIn("SystemMonitorLayout.pinchedScale(", view)
        self.assertIn("choreographer?.postFrameCallback(frameCallback)", view)

        manager = read(MAIN / "SystemMonitorManager.kt")
        self.assertIn("monitorView.onDrag =", manager)
        self.assertIn("monitorView.onGestureFinished =", manager)
        self.assertIn("TouchPreferences.developerMonitorScale(preferences)", manager)

    def test_segmented_button_rows_share_their_width(self) -> None:
        # Sized by content, "Performance" took twice the room of its neighbours and
        # the row stopped reading as one control.
        text = read(SCREENS)
        rows = text.count("SingleChoiceSegmentedButtonRow(")
        weights = text.count("modifier = Modifier.weight(1f)")
        self.assertGreaterEqual(weights, rows * 2, f"{rows} segmented rows but only {weights} weighted cells")


if __name__ == "__main__":
    unittest.main()
