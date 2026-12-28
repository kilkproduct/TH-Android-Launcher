#!/usr/bin/env python3
"""Memory-growth cache contracts (TH09 font, TH13/TH15/TH17 resource, TH19 font).

Bug class: process-lifetime caches that only ever insert. Four engines ship a
memoization cache with no eviction, so RAM climbs for the whole session and
never comes back down (visible in Android Settings' per-app memory figure):

1. TH09's Android font host (th09_android_font.cpp, ours) retains every
   rendered glyph's coverage bitmap forever; heights accumulate over a
   session on top of the prewarmed set.
2. TH19's upstream `g_font_cache` never evicts: every distinct dialogue
   line / spell name ever shown keeps its CPU pixels and GPU texture.
3. TH13/TH15/TH17's upstream `resource_cache` memoizes every small file
   ever read (scripts, configs, message files) with a per-item size cap
   but no total bound.

The fixes bound each cache (TH09: byte budget with wholesale clear on miss;
TH19: entry cap evicted at frame start, when no draw command can still
reference the handles; TH13/TH15/TH17: entry cap cleared at insert — the
cache is pure memoization and read() returns copies, so clearing is always
safe). TH19/TH13/TH15/TH17 land as staging patches in their engine CMake
files, so upstream file edits are not needed and anchors are pinned here.

These are source-contract checks, not a device test; the CI Android build
exercises the anchors (the patch helpers FATAL_ERROR when an anchor
disappears upstream) and device RAM confirmation remains manual.
Run with: python3 -m unittest -v scripts/test_memory_cache_contracts.py
"""

import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CPP = ROOT / "android" / "app" / "src" / "main" / "cpp"


def read(rel):
    return (CPP / rel).read_text(encoding="utf-8", errors="replace")


class Th09GlyphCacheTest(unittest.TestCase):
    def setUp(self):
        self.src = read("th09_android_font.cpp")

    def test_glyph_bytes_tracked(self):
        self.assertIn("std::size_t glyph_bytes = 0;", self.src)
        self.assertIn("glyph_bytes += g.coverage.size();", self.src)

    def test_eviction_budget_and_clear(self):
        self.assertIn("glyph_bytes > 16u * 1024u * 1024u", self.src)
        self.assertIn("glyphs.clear();", self.src)
        self.assertIn("glyph_bytes = 0;", self.src)

    def test_eviction_runs_on_miss_before_render(self):
        # Eviction must happen after the cache-miss return and before the
        # glyph is rendered/inserted, so no live Glyph* can be cleared
        # out from under a caller.
        miss = self.src.index("if (known != glyphs.end())")
        evict = self.src.index("glyphs.clear();")
        render = self.src.index("auto& font = faces[height];")
        self.assertLess(miss, evict)
        self.assertLess(evict, render)
        insert = self.src.index("glyph_bytes += g.coverage.size();")
        self.assertLess(render, insert)


class Th19FontCacheTest(unittest.TestCase):
    def setUp(self):
        self.cmake = read("th19_engine.cmake")

    def test_font_cache_bound_patch_present(self):
        self.assertIn("bound font texture cache", self.cmake)
        self.assertIn("g_font_cache.size()>256", self.cmake)
        self.assertIn("g_font_cache.clear();", self.cmake)
        self.assertIn("gfx.destroy(kv.second.tex.handle)", self.cmake)

    def test_eviction_anchored_at_frame_start(self):
        # The anchor is render()'s frame-start clear sequence: evicting
        # there is safe because the previous frame was presented and
        # flush_draw() already consumed its commands.
        self.assertIn(
            '"    if(!g_skip_present)gfx.clear(0xff000000);\\n    g_draw.clear();"',
            self.cmake,
        )
        self.assertLess(
            self.cmake.index("bound font texture cache"),
            self.cmake.index('file(WRITE "${TH19_STAGE_SDL_DIR}/Application.cpp"'),
        )


class Th13ResourceCacheTest(unittest.TestCase):
    def setUp(self):
        self.cmake = read("th13_engine.cmake")

    def test_both_insert_sites_capped(self):
        self.assertIn("bound resource cache (language path)", self.cmake)
        self.assertIn("bound resource cache (archive path)", self.cmake)
        self.assertEqual(self.cmake.count("resource_cache.size() > 256"), 2)
        self.assertEqual(self.cmake.count("resource_cache.clear();"), 2)

    def test_caps_apply_after_overlay_patch(self):
        # The overlay patch rewrites the archive read; the caps must be
        # applied to the post-overlay text (anchors include the emplaces).
        overlay = self.cmake.index("Application.cpp th13.dat asset loader")
        cap = self.cmake.index("bound resource cache (language path)")
        self.assertLess(overlay, cap)


class Th15ResourceCacheTest(unittest.TestCase):
    def setUp(self):
        self.cmake = read("th15_engine.cmake")

    def test_cap_replacement_present(self):
        self.assertIn("bound resource cache", self.cmake)
        self.assertIn(
            "(resource_cache.size()>256?resource_cache.clear():(void)0,"
            "resource_cache.emplace(base,bytes))",
            self.cmake,
        )

    def test_cap_applies_after_overlay_patch(self):
        # The overlay patch adds four more emplace sites; the cap replaces
        # every emplace in the post-overlay text, so it must come second.
        overlay = self.cmake.index("Application.cpp thpatch overlay read")
        cap = self.cmake.index("bound resource cache")
        self.assertLess(overlay, cap)


class Th17ResourceCacheTest(unittest.TestCase):
    def setUp(self):
        self.cmake = read("th17_engine.cmake")

    def test_cap_replacement_present(self):
        self.assertIn("bound resource cache", self.cmake)
        self.assertIn(
            "(resource_cache.size()>256?resource_cache.clear():(void)0,"
            "resource_cache.emplace(name,bytes))",
            self.cmake,
        )

    def test_cap_applies_after_overlay_patch(self):
        overlay = self.cmake.index("Application.cpp thpatch overlay read")
        cap = self.cmake.index("bound resource cache")
        self.assertLess(overlay, cap)


if __name__ == "__main__":
    unittest.main()
