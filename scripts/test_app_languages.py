#!/usr/bin/env python3
"""Every language the launcher offers, checked against the files that ship it.

`AppLanguageTest` already asserts this, and it is the better test — it runs the real
Kotlin object. It also only runs inside the Gradle step, ten minutes into a release
run, and the failure it produced there was a list mismatch that a text check would
have caught before the toolchain was even installed:

    res/xml/locales_config.xml and AppLanguage.supported disagree
    expected:<[en, zh-CN, ... it, tr, vi, id, pl, zh-TW]>   # AppLanguage.supported
    but was:<[en, zh-CN, es, hi, ar, pt-BR, ... zh-TW]>     # locales_config.xml

`hi` and `ar` had been added to the XML and never to the picker, and no
`values-hi/` or `values-ar/` folder existed, so Android's per-app language screen
offered two languages that drew the launcher in English. Nothing compiled wrong;
the build failed only because the Kotlin test ran.

This is the JDK-free half of the same contract, checked in the release workflow's
first step, before anything is built:

  1. `AppLanguage.supported` names exactly the languages with a `res/values-*/`
     folder (plus `values/` itself, which is English);
  2. `res/xml/locales_config.xml` names exactly the same set;
  3. every translation carries exactly the keys `res/values/strings.xml` has;
  4. every translation keeps English's format placeholders (`%1$s`), because a
     dropped one silently loses an argument and an invented one throws.

Run with: python3 -m unittest -v scripts/test_app_languages.py
"""

from __future__ import annotations

import re
import unittest
import xml.etree.ElementTree as ElementTree
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
RES = REPO_ROOT / "android" / "app" / "src" / "main" / "res"
APP_LANGUAGE = (
    REPO_ROOT / "android" / "app" / "src" / "main" / "java" / "org" / "touhou" / "android"
    / "AppLanguage.kt"
)
LOCALES_CONFIG = RES / "xml" / "locales_config.xml"
STRINGS = RES / "values" / "strings.xml"
ANDROID_NS = "http://schemas.android.com/apk/res/android"

PLACEHOLDER = re.compile(r"%\d+\$[sd]")


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def strings_in(directory: Path) -> dict[str, str]:
    """`<string name="...">` entries of one strings.xml, without dropping duplicates."""
    entries: list[tuple[str, str]] = []
    for element in ElementTree.parse(directory / "strings.xml").getroot().iter("string"):
        name = element.get("name")
        if name is not None:
            entries.append((name, "".join(element.itertext())))
    names = [name for name, _ in entries]
    if len(names) != len(set(names)):
        duplicates = sorted({n for n in names if names.count(n) > 1})
        raise AssertionError(f"{directory.name}/strings.xml defines {duplicates} twice")
    return dict(entries)


def qualifier_of_folder(folder: str) -> str:
    """`values-zh-rCN` is the qualifier `zh-CN`; `values-night` is not a language."""
    parts = folder.removeprefix("values-").split("-")
    fixed = [
        part[1:] if index > 0 and part.startswith("r") and len(part) > 1 else part
        for index, part in enumerate(parts)
    ]
    return "-".join(fixed)


def is_language_folder(directory: Path) -> bool:
    # values-night, values-sw600dp and friends carry no strings.xml of their own, so
    # "has strings.xml" is what separates a translation from a theming folder.
    return directory.name.startswith("values-") and (directory / "strings.xml").is_file()


def supported_qualifiers() -> list[str]:
    """The qualifiers of `AppLanguage.supported`, in menu order."""
    text = read(APP_LANGUAGE)
    block = re.search(r"val supported: List<Option> = listOf\((.*?)\n    \)", text, re.S)
    if block is None:
        raise AssertionError("cannot find `val supported: List<Option> = listOf(` in AppLanguage.kt")
    default = re.search(r'const val DEFAULT_QUALIFIER = "([^"]+)"', text)
    if default is None:
        raise AssertionError("cannot find DEFAULT_QUALIFIER in AppLanguage.kt")
    qualifiers: list[str] = []
    for match in re.finditer(r'Option\(\s*(?:DEFAULT_QUALIFIER|"([^"]+)")\s*,', block.group(1)):
        qualifiers.append(match.group(1) or default.group(1))
    if not qualifiers:
        raise AssertionError("AppLanguage.supported parsed as empty; the check would pass silently")
    return qualifiers


def configured_qualifiers() -> list[str]:
    """The `<locale android:name>` entries of locales_config.xml, in file order."""
    names: list[str] = []
    for element in ElementTree.parse(LOCALES_CONFIG).getroot().iter("locale"):
        name = element.get(f"{{{ANDROID_NS}}}name") or element.get("name")
        if not name:
            raise AssertionError("locales_config.xml has a <locale> with no android:name")
        names.append(name)
    return names


class AppLanguagesTest(unittest.TestCase):
    def test_every_offered_language_has_a_folder_and_back(self) -> None:
        supported = supported_qualifiers()
        self.assertEqual(
            len(supported), len(set(supported)),
            f"AppLanguage.supported lists a language twice: {supported}",
        )
        folders = {
            qualifier_of_folder(directory.name)
            for directory in RES.iterdir()
            if directory.is_dir() and is_language_folder(directory)
        }
        # values/ *is* English, so no values-en/ exists to be listed.
        self.assertEqual(
            set(supported), folders | {"en"},
            "AppLanguage.supported and res/values-*/strings.xml disagree: a language is "
            "offered with no translations, or translated with no way to choose it",
        )

    def test_locales_config_lists_exactly_the_picker(self) -> None:
        configured = configured_qualifiers()
        self.assertTrue(configured, "locales_config.xml lists no <locale> at all")
        self.assertEqual(
            len(configured), len(set(configured)),
            f"locales_config.xml lists a language twice: {configured}",
        )
        supported = supported_qualifiers()
        missing_from_config = sorted(set(supported) - set(configured))
        extra_in_config = sorted(set(configured) - set(supported))
        self.assertEqual(
            ([], []), (missing_from_config, extra_in_config),
            "locales_config.xml and AppLanguage.supported disagree. "
            f"Only in the picker: {missing_from_config}. Only in the XML: {extra_in_config}. "
            "A language in the XML but not the picker appears in Android's own per-app "
            "language screen and then draws the launcher in English.",
        )

    def test_every_translation_has_english_s_keys(self) -> None:
        english = strings_in(RES / "values")
        self.assertTrue(english, "res/values/strings.xml has no strings")
        for directory in sorted(RES.iterdir()):
            if not (directory.is_dir() and is_language_folder(directory)):
                continue
            with self.subTest(locale=qualifier_of_folder(directory.name)):
                translated = strings_in(directory)
                self.assertEqual(
                    sorted(english), sorted(translated),
                    f"{directory.name}/strings.xml does not have exactly the keys of "
                    f"res/values/strings.xml (missing: {sorted(set(english) - set(translated))}, "
                    f"unexpected: {sorted(set(translated) - set(english))})",
                )
                for key, english_text in english.items():
                    self.assertEqual(
                        sorted(PLACEHOLDER.findall(english_text)),
                        sorted(PLACEHOLDER.findall(translated[key])),
                        f"{directory.name}/strings.xml: '{key}' has different format "
                        "placeholders than English",
                    )

    def test_no_translation_is_blank(self) -> None:
        for directory in sorted(RES.iterdir()):
            if not (directory.is_dir() and is_language_folder(directory)):
                continue
            for key, value in strings_in(directory).items():
                self.assertTrue(
                    value.strip(),
                    f"{directory.name}/strings.xml: '{key}' is empty, so the screen "
                    "shows a blank line instead of the English fallback",
                )


if __name__ == "__main__":
    unittest.main()
