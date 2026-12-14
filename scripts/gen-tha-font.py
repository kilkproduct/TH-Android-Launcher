#!/usr/bin/env python3
"""Generate the 5x7 bitmap font used by the launcher's Rust engines.

The Rust engines draw all text with this font so they need no font file at runtime
(the launcher's own bundled font is a Japanese typeface for the pinned engines; the
Rust engines' UI is ASCII). Authoring the glyphs here keeps them reviewable as
pictures rather than hex, and lets this script prove the table by rendering sample
strings to the terminal before writing the Rust source.

Usage:
    python3 scripts/gen-tha-font.py            # rewrite the Rust table
    python3 scripts/gen-tha-font.py --preview  # only print the preview

Nothing here reads or writes game data.
"""

from __future__ import annotations

import pathlib
import sys

GLYPH_WIDTH = 5
GLYPH_HEIGHT = 7

# Each glyph is seven rows of five columns. '#' is ink, '.' is background.
GLYPHS: dict[str, list[str]] = {
    " ": [".....", ".....", ".....", ".....", ".....", ".....", "....."],
    "!": ["..#..", "..#..", "..#..", "..#..", "..#..", ".....", "..#.."],
    '"': [".#.#.", ".#.#.", ".....", ".....", ".....", ".....", "....."],
    "#": [".#.#.", ".#.#.", "#####", ".#.#.", "#####", ".#.#.", ".#.#."],
    "$": ["..#..", ".####", "#.#..", ".###.", "..#.#", "####.", "..#.."],
    "%": ["##..#", "##..#", "...#.", "..#..", ".#...", "#..##", "#..##"],
    "&": [".##..", "#..#.", ".##..", "#.#.#", "#..#.", ".##.#", "....."],
    "'": ["..#..", "..#..", ".....", ".....", ".....", ".....", "....."],
    "(": ["...#.", "..#..", ".#...", ".#...", ".#...", "..#..", "...#."],
    ")": [".#...", "..#..", "...#.", "...#.", "...#.", "..#..", ".#..."],
    "*": [".....", "#.#.#", ".###.", "#####", ".###.", "#.#.#", "....."],
    "+": [".....", "..#..", "..#..", "#####", "..#..", "..#..", "....."],
    ",": [".....", ".....", ".....", ".....", "..#..", "..#..", ".#..."],
    "-": [".....", ".....", ".....", "#####", ".....", ".....", "....."],
    ".": [".....", ".....", ".....", ".....", ".....", ".##..", ".##.."],
    "/": ["....#", "...#.", "...#.", "..#..", ".#...", ".#...", "#...."],
    "0": [".###.", "#...#", "#..##", "#.#.#", "##..#", "#...#", ".###."],
    "1": ["..#..", ".##..", "..#..", "..#..", "..#..", "..#..", ".###."],
    "2": [".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####"],
    "3": ["####.", "....#", "....#", ".###.", "....#", "....#", "####."],
    "4": ["...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#."],
    "5": ["#####", "#....", "####.", "....#", "....#", "#...#", ".###."],
    "6": ["..##.", ".#...", "#....", "####.", "#...#", "#...#", ".###."],
    "7": ["#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#..."],
    "8": [".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###."],
    "9": [".###.", "#...#", "#...#", ".####", "....#", "...#.", ".##.."],
    ":": [".....", ".##..", ".##..", ".....", ".##..", ".##..", "....."],
    ";": [".....", ".##..", ".##..", ".....", ".##..", "..#..", ".#..."],
    "<": ["...#.", "..#..", ".#...", "#....", ".#...", "..#..", "...#."],
    "=": [".....", ".....", "#####", ".....", "#####", ".....", "....."],
    ">": [".#...", "..#..", "...#.", "....#", "...#.", "..#..", ".#..."],
    "?": [".###.", "#...#", "....#", "...#.", "..#..", ".....", "..#.."],
    "@": [".###.", "#...#", "....#", ".##.#", "#.#.#", "#.#.#", ".###."],
    "A": [".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"],
    "B": ["####.", "#...#", "#...#", "####.", "#...#", "#...#", "####."],
    "C": [".###.", "#...#", "#....", "#....", "#....", "#...#", ".###."],
    "D": ["####.", "#...#", "#...#", "#...#", "#...#", "#...#", "####."],
    "E": ["#####", "#....", "#....", "####.", "#....", "#....", "#####"],
    "F": ["#####", "#....", "#....", "####.", "#....", "#....", "#...."],
    "G": [".###.", "#...#", "#....", "#.###", "#...#", "#...#", ".###."],
    "H": ["#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"],
    "I": [".###.", "..#..", "..#..", "..#..", "..#..", "..#..", ".###."],
    "J": ["..###", "...#.", "...#.", "...#.", "...#.", "#..#.", ".##.."],
    "K": ["#...#", "#..#.", "#.#..", "##...", "#.#..", "#..#.", "#...#"],
    "L": ["#....", "#....", "#....", "#....", "#....", "#....", "#####"],
    "M": ["#...#", "##.##", "#.#.#", "#.#.#", "#...#", "#...#", "#...#"],
    "N": ["#...#", "##..#", "#.#.#", "#..##", "#...#", "#...#", "#...#"],
    "O": [".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."],
    "P": ["####.", "#...#", "#...#", "####.", "#....", "#....", "#...."],
    "Q": [".###.", "#...#", "#...#", "#...#", "#.#.#", "#..#.", ".##.#"],
    "R": ["####.", "#...#", "#...#", "####.", "#.#..", "#..#.", "#...#"],
    "S": [".###.", "#...#", "#....", ".###.", "....#", "#...#", ".###."],
    "T": ["#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."],
    "U": ["#...#", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."],
    "V": ["#...#", "#...#", "#...#", "#...#", "#...#", ".#.#.", "..#.."],
    "W": ["#...#", "#...#", "#...#", "#.#.#", "#.#.#", "##.##", "#...#"],
    "X": ["#...#", "#...#", ".#.#.", "..#..", ".#.#.", "#...#", "#...#"],
    "Y": ["#...#", "#...#", ".#.#.", "..#..", "..#..", "..#..", "..#.."],
    "Z": ["#####", "....#", "...#.", "..#..", ".#...", "#....", "#####"],
    "[": [".###.", ".#...", ".#...", ".#...", ".#...", ".#...", ".###."],
    "\\": ["#....", ".#...", ".#...", "..#..", "...#.", "...#.", "....#"],
    "]": [".###.", "...#.", "...#.", "...#.", "...#.", "...#.", ".###."],
    "^": ["..#..", ".#.#.", "#...#", ".....", ".....", ".....", "....."],
    "_": [".....", ".....", ".....", ".....", ".....", ".....", "#####"],
    "`": [".#...", "..#..", ".....", ".....", ".....", ".....", "....."],
    "{": ["...#.", "..#..", "..#..", ".#...", "..#..", "..#..", "...#."],
    "|": ["..#..", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."],
    "}": [".#...", "..#..", "..#..", "...#.", "..#..", "..#..", ".#..."],
    "~": [".....", ".....", ".#..#", "#.#.#", "#..#.", ".....", "....."],
}

# Lowercase is drawn as uppercase: at 5x7 a real lowercase set is illegible on a
# phone screen, and the original games' menus are set in a similar small capital face.
LOWERCASE_TO_UPPERCASE = {
    chr(code): chr(code).upper() for code in range(ord("a"), ord("z") + 1)
}


def glyph_rows(char: str) -> list[str] | None:
    """Rows for `char`, or None when the font has no glyph."""
    if char in GLYPHS:
        return GLYPHS[char]
    upper = LOWERCASE_TO_UPPERCASE.get(char)
    if upper is not None:
        return GLYPHS[upper]
    return None


def encode(rows: list[str]) -> list[int]:
    """Packs five columns per row into the low five bits of a byte, leftmost first."""
    packed = []
    for row in rows:
        value = 0
        for column, cell in enumerate(row):
            if cell == "#":
                value |= 1 << (GLYPH_WIDTH - 1 - column)
        packed.append(value)
    return packed


def preview(text: str) -> str:
    """Renders `text` as ASCII art, one text line at a time."""
    out: list[str] = []
    for line in text.split("\n"):
        rows = ["  " for _ in range(GLYPH_HEIGHT)]
        for char in line:
            glyph = glyph_rows(char)
            if glyph is None:
                glyph = GLYPHS["?"]
            for index in range(GLYPH_HEIGHT):
                cell = glyph[index].replace("#", "@").replace(".", " ")
                rows[index] += cell + " "
        out.extend(rows)
    return "\n".join(out)


def render_rust() -> str:
    missing = [char for char in range(32, 127) if glyph_rows(chr(char)) is None]
    if missing:
        names = ", ".join(repr(chr(code)) for code in missing)
        raise SystemExit(f"font has no glyph for: {names}")

    lines: list[str] = []
    lines.append("//! 5x7 bitmap font, generated by `scripts/gen-tha-font.py`. Do not edit by hand.")
    lines.append("//!")
    lines.append("//! Rows are packed five bits wide, leftmost column in bit 4. Printable ASCII")
    lines.append("//! 32..=126 is covered; lowercase letters are drawn as uppercase because a real")
    lines.append("//! lowercase set is illegible at this size on a phone screen.")
    lines.append("")
    lines.append(f"pub const GLYPH_WIDTH: u32 = {GLYPH_WIDTH};")
    lines.append(f"pub const GLYPH_HEIGHT: u32 = {GLYPH_HEIGHT};")
    lines.append("/// First and last code point covered by [`GLYPHS`].")
    lines.append("pub const FIRST_CHAR: u8 = 32;")
    lines.append("pub const LAST_CHAR: u8 = 126;")
    lines.append("")
    lines.append("/// One entry per code point from [`FIRST_CHAR`] to [`LAST_CHAR`].")
    lines.append("pub static GLYPHS: [[u8; 7]; 95] = [")
    for code in range(32, 127):
        rows = glyph_rows(chr(code)) or GLYPHS["?"]
        packed = encode(rows)
        cells = ", ".join(f"0b{value:05b}" for value in packed)
        comment = "space" if code == 32 else chr(code).replace("\\", "\\\\")
        lines.append(f"    [{cells}], // {code} {comment}")
    lines.append("];")
    lines.append("")
    lines.append("/// Glyph for `char`, or the `?` glyph when the font has none.")
    lines.append("pub fn glyph(char: char) -> &'static [u8; 7] {")
    lines.append("    let code = char as u32;")
    lines.append("    if code < FIRST_CHAR as u32 || code > LAST_CHAR as u32 {")
    lines.append("        return &GLYPHS[(b'?' - FIRST_CHAR) as usize];")
    lines.append("    }")
    lines.append("    &GLYPHS[(code as u8 - FIRST_CHAR) as usize]")
    lines.append("}")
    lines.append("")
    lines.append("/// Whether the font can draw `char`.")
    lines.append("pub fn has_glyph(char: char) -> bool {")
    lines.append("    let code = char as u32;")
    lines.append("    code >= FIRST_CHAR as u32 && code <= LAST_CHAR as u32")
    lines.append("}")
    lines.append("")
    lines.append("/// Width of `text` in font pixels before scaling.")
    lines.append("pub fn text_width(text: &str) -> u32 {")
    lines.append("    let mut width = 0;")
    lines.append("    for char in text.chars() {")
    lines.append("        if width > 0 {")
    lines.append("            width += 1;")
    lines.append("        }")
    lines.append("        width += GLYPH_WIDTH;")
    lines.append("        let _ = char;")
    lines.append("    }")
    lines.append("    width")
    lines.append("}")
    lines.append("")
    lines.append("#[cfg(test)]")
    lines.append("mod tests {")
    lines.append("    use super::*;")
    lines.append("")
    lines.append("    #[test]")
    lines.append("    fn table_covers_printable_ascii() {")
    lines.append("        assert_eq!(GLYPHS.len(), 95);")
    lines.append("        assert!(has_glyph('A'));")
    lines.append("        assert!(has_glyph('~'));")
    lines.append("        assert!(!has_glyph('\\u{3042}'));")
    lines.append("    }")
    lines.append("")
    lines.append("    #[test]")
    lines.append("    fn letters_have_ink_and_space_has_none() {")
    lines.append("        assert!(glyph('A').iter().any(|row| *row != 0));")
    lines.append("        assert!(glyph(' ').iter().all(|row| *row == 0));")
    lines.append("    }")
    lines.append("")
    lines.append("    #[test]")
    lines.append("    fn unknown_characters_render_as_question_mark() {")
    lines.append("        assert_eq!(glyph('\\u{3042}'), glyph('?'));")
    lines.append("    }")
    lines.append("")
    lines.append("    #[test]")
    lines.append("    fn width_matches_columns_plus_gaps() {")
    lines.append("        assert_eq!(text_width(\"\"), 0);")
    lines.append("        assert_eq!(text_width(\"A\"), GLYPH_WIDTH);")
    lines.append("        assert_eq!(text_width(\"AB\"), GLYPH_WIDTH * 2 + 1);")
    lines.append("    }")
    lines.append("}")
    lines.append("")
    return "\n".join(lines)


def main(argv: list[str]) -> int:
    root = pathlib.Path(__file__).resolve().parent.parent
    target = root / "android/app/src/main/rust/tha-engines/crates/tha-core/src/font.rs"

    sample = "TOUHOU 07.5 19 20\nTHE QUICK BROWN FOX\n0123456789 :;<=>?@\nABCDEFGHIJKLMNOPQRSTUVWXYZ\n!\"#$%&'()*+,-./ [\\]^_`{|}~"
    print(preview(sample))
    if "--preview" in argv:
        return 0

    target.write_text(render_rust(), encoding="utf-8")
    print(f"wrote {target}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
