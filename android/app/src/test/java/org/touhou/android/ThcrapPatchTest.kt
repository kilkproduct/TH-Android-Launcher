package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Manifest parsing is the part that decides whether a translation installs
 * correctly or scribbles files the engine never reads, so it is pinned here with
 * realistic thcrap shapes rather than invented ones.
 */
class ThcrapPatchTest {

    @Test
    fun `parses a patch manifest with game and dependency declarations`() {
        val patch = ThcrapPatch.parse(
            "thpatch",
            "lang_en",
            """
            {
              "id": "lang_en",
              "title": "English",
              "games": ["th06", "th07"],
              "dependencies": ["nmlgc/base_tsa"],
              "files": ["紅魔郷TL.dat", "KOUMAKYO_ED.dat"]
            }
            """.trimIndent()
        )

        assertNotNull(patch)
        patch!!
        assertEquals("lang_en", patch.id)
        assertEquals("thpatch", patch.repository)
        assertEquals("English", patch.title)
        assertTrue(patch.supports("th06"))
        assertTrue(patch.supports("TH07"))
        assertEquals(listOf("nmlgc/base_tsa"), patch.dependencies)
        assertEquals(listOf("紅魔郷TL.dat", "KOUMAKYO_ED.dat"), patch.files)
    }

    @Test
    fun `a patch that declares no games is assumed to apply`() {
        // Plenty of manifests omit "games" and rely on the files they ship.
        val patch = ThcrapPatch.parse("nmlgc", "base_tsa", """{"id":"base_tsa"}""")
        assertNotNull(patch)
        assertTrue(patch!!.supports("th06"))
    }

    @Test
    fun `a patch declaring other games is not applied`() {
        val patch = ThcrapPatch.parse("x", "y", """{"id":"y","games":["th10"]}""")!!
        assertFalse(patch.supports("th06"))
    }

    @Test
    fun `anything that is not a JSON object is rejected instead of guessed at`() {
        // The manifest must be an object. Invalid JSON *inside* an object is not
        // exercised here: unit tests run against the Android SDK's org.json stub,
        // which returns defaults rather than throwing, and a networked org.json
        // dependency made the build fail whenever its download hiccuped. The
        // guard below is what both cases fall through to.
        assertNull(ThcrapPatch.parse("x", "y", "this is not json"))
        assertNull(ThcrapPatch.parse("x", "y", "<html><body>404</body></html>"))
        assertNull(ThcrapPatch.parse("x", "y", "[1, 2, 3]"))
        assertNull(ThcrapPatch.parseFileList("<html>not a listing</html>"))
    }

    @Test
    fun `a manifest without an id falls back to the folder name`() {
        val patch = ThcrapPatch.parse("thpatch", "lang_en", """{"title":"English"}""")!!
        assertEquals("lang_en", patch.id)
    }

    @Test
    fun `only archive files the engine opens are installable`() {
        val patch = ThcrapPatch.parse(
            "thpatch", "lang_en",
            """{"id":"lang_en","files":["紅魔郷TL.dat","patch.js","th06.png","readme.txt","KOUMAKYO_ED.dat"]}"""
        )!!
        assertEquals(
            listOf("紅魔郷TL.dat", "KOUMAKYO_ED.dat"),
            PatchInstallPlan.installableFiles("th06", patch)
        )
    }

    @Test
    fun `a patch file takes the name of the archive already installed`() {
        val installed = listOf("紅魔郷CM.dat", "紅魔郷TL.dat")
        // The patch ships the English spelling; the install uses the Japanese one.
        assertEquals(
            "紅魔郷TL.dat",
            PatchInstallPlan.installedNameFor("th06", "KOUMAKYO_TL.dat", installed)
        )
        // A role with nothing installed keeps the patch's own name.
        assertEquals(
            "KOUMAKYO_ED.dat",
            PatchInstallPlan.installedNameFor("th06", "KOUMAKYO_ED.dat", installed)
        )
        // The engine's loose suffix table reads ".DAT" as a role of its own, which
        // would leave a patch's ED archive unmapped; the role must win instead.
        assertEquals(
            "紅魔郷ED.DAT",
            PatchInstallPlan.installedNameFor("th06", "KOUMAKYO_ED.dat", listOf("紅魔郷ED.DAT"))
        )
        // Non-archive files have no role, so there is nowhere safe to put them.
        assertNull(PatchInstallPlan.installedNameFor("th06", "patch.js", installed))
        assertNull(PatchInstallPlan.installedNameFor("th06", "th06.png", installed))
    }

    @Test
    fun `the server file listing names what a patch ships`() {
        // The shape a thcrap server generates: name -> [size, crc32] or crc32 integer.
        // Directories ("") and deletions (null) are skipped.
        val listing = ThcrapPatch.parseFileList(
            """{"紅魔郷TL.dat":[1234,5678],"th06/title02.png":991122,"bgm":"","th06/deleted.png":null}"""
        )
        assertEquals(setOf("紅魔郷TL.dat", "th06/title02.png"), listing!!.toSet())
        assertNull(ThcrapPatch.parseFileList("<html>not a listing</html>"))
    }

    @Test
    fun `a patch that only has a listing still knows its files`() {
        val manifest = ThcrapPatch.parse("thpatch", "lang_en", """{"id":"lang_en","games":["th06"]}""")!!
        assertNull(manifest.files)
        val resolved = manifest.withFiles(listOf("KOUMAKYO_TL.dat"))
        assertEquals(listOf("KOUMAKYO_TL.dat"), PatchInstallPlan.installableFiles("th06", resolved))
    }

    @Test
    fun `a manifest that lists no files has nothing to install`() {
        // null means "the whole folder is the patch" in thcrap terms, which this
        // app cannot interpret: fetching a folder is not something HTTP offers.
        // Reporting nothing loadable is the honest answer, and it is reported
        // rather than treated as an empty successful install.
        val patch = ThcrapPatch.parse("thpatch", "lang_en", """{"id":"lang_en"}""")!!
        assertNull(patch.files)
        assertTrue(PatchInstallPlan.installableFiles("th06", patch).isEmpty())
    }

    @Test
    fun `every role is recognised in both the dat spellings`() {
        // The engine accepts CM.dat and ED.DAT style names; a patch may ship
        // either, so installation must not depend on which the author chose.
        for (role in listOf("CM", "ED", "IN", "MD", "ST", "TL")) {
            assertEquals(role, PatchInstallPlan.roleOfArchive("game_${role}.dat"))
            assertEquals(role, PatchInstallPlan.roleOfArchive("game_${role}.DAT"))
            assertEquals(role, PatchInstallPlan.roleOfArchive("folder/game_${role.lowercase()}.Dat"))
        }
        assertNull(PatchInstallPlan.roleOfArchive("thbgm.dat"))
        assertNull(PatchInstallPlan.roleOfArchive("th06_01.pbg3"))
    }

    @Test
    fun `all playable titles support thpatch English installation`() {
        for (gameId in listOf("th06", "th07", "th08", "th09", "th10", "th11", "th12", "th13", "th14", "th15", "th16", "th17", "th19", "th20")) {
            assertTrue("Expected thpatch support for $gameId", PatchInstallPlan.supportedFor(gameId))
        }
        assertFalse(PatchInstallPlan.supportedFor("th99"))
    }

    @Test
    fun `plans per-game thpatch overlay files and rejects traversal`() {
        val patch = ThcrapPatch.parse(
            "",
            "lang_en",
            """{
              "id":"lang_en",
              "files":[
                "stringdefs.js",
                "th06/title02.png",
                "th06/msg1.dat.jdiff",
                "th07/th07logo.jpg",
                "th07/musiccmt.js",
                "th07/../escape.png",
                "th08/spells.js",
                "th10/msg01.msg",
                "th11/st01.msg",
                "th12/st01a.msg",
                "th12/e00.end"
              ]
            }""".trimIndent()
        )!!
        // stringdefs.js is NOT installable (thcrap script data); the .jdiff
        // IS: engine hosts apply dialogue diffs at load time.
        assertEquals(
            listOf("th06/title02.png", "th06/msg1.dat.jdiff"),
            PatchInstallPlan.installableFiles("th06", patch)
        )
        assertEquals(
            listOf("stringdefs.js"),
            PatchInstallPlan.unsupportedFiles("th06", patch)
        )
        assertEquals(
            listOf("th07/th07logo.jpg", "th07/musiccmt.js"),
            PatchInstallPlan.installableFiles("th07", patch)
        )
        // TH08's own install path is the native pack; its loose scripts are
        // unsupported entries here.
        assertEquals(
            emptyList<String>(),
            PatchInstallPlan.installableFiles("th08", patch)
        )
        assertEquals(
            listOf("stringdefs.js", "th08/spells.js"),
            PatchInstallPlan.unsupportedFiles("th08", patch)
        )
        assertEquals(
            listOf("th10/msg01.msg"),
            PatchInstallPlan.installableFiles("th10", patch)
        )
        assertEquals(
            listOf("th11/st01.msg"),
            PatchInstallPlan.installableFiles("th11", patch)
        )
        assertEquals(
            listOf("th12/st01a.msg", "th12/e00.end"),
            PatchInstallPlan.installableFiles("th12", patch)
        )
        assertEquals("title02.png", PatchInstallPlan.overlayRelativePath("th06", "th06/title02.png"))
        assertEquals("th07logo.jpg", PatchInstallPlan.overlayRelativePath("th07", "th07/th07logo.jpg"))
        assertEquals("st01a.msg", PatchInstallPlan.overlayRelativePath("th12", "th12/st01a.msg"))
        assertNull(PatchInstallPlan.overlayRelativePath("th07", "th07/../escape.png"))
    }

    @Test
    fun `jdiff dialogue installs as diffs while scripts stay unsupported`() {
        // Modern games carry most dialogue as .jdiff (thcrap hook data) and
        // the rest as verbatim images. Images and appliable dialogue diffs
        // must install; scripts must be reported unsupported instead of
        // landing as inert files under a success marker.
        val patch = ThcrapPatch.parse(
            "",
            "lang_en",
            """{"id":"lang_en","files":["th19/pl00st.msg.jdiff","th19/title/title_logo.png","th19/trophy.js","th19/end00.msg.jdiff"]}"""
        )!!
        assertEquals(
            listOf("th19/pl00st.msg.jdiff", "th19/title/title_logo.png", "th19/end00.msg.jdiff"),
            PatchInstallPlan.installableFiles("th19", patch)
        )
        assertEquals(
            listOf("th19/trophy.js"),
            PatchInstallPlan.unsupportedFiles("th19", patch)
        )
    }

    @Test
    fun `the detailed listing keeps size and unsigned crc32`() {
        // servers publish three shapes: bare crc32 (often > Int.MAX_VALUE,
        // hence unsigned), [size, crc32], and null for server-side deletes.
        val detailed = ThcrapPatch.parseFileListDetailed(
            """{"th06/title02.png":3165434208,"th07/a.jpg":[2048,3408355045],"th06/deleted.png":null,"bgm":""}"""
        )!!
        assertEquals(FileIntegrity(null, 3165434208L), detailed["th06/title02.png"])
        assertEquals(FileIntegrity(2048L, 3408355045L), detailed["th07/a.jpg"])
        assertFalse("deleted entries stay out", "th06/deleted.png" in detailed)
        assertFalse("empty-string entries stay out, mirroring the name parse", "bgm" in detailed)
        assertNull(ThcrapPatch.parseFileListDetailed("<html>not a listing</html>"))
    }

    private fun patchWithFiles(vararg files: String): ThcrapPatch =
        ThcrapPatch.parse("", "lang_x", """{"id":"lang_x"}""")!!.withFiles(files.toList())

    @Test
    fun `coverage is full when every listed file loads`() {
        val patch = patchWithFiles("th14/title.png", "th14/st01.msg")
        assertEquals(PatchInstallPlan.Coverage.FULL, PatchInstallPlan.coverage("th14", patch))
    }

    @Test
    fun `coverage is full when dialogue diffs ride along`() {
        // The verified lang_pt shape for TH14: menu images load and the
        // ~30 msg/e jdiffs are appliable dialogue diffs, so nothing the
        // listing carries is refused.
        val patch = patchWithFiles("th14/title.png", "th14/st01.msg.jdiff", "th14/e00.end.jdiff")
        assertEquals(PatchInstallPlan.Coverage.FULL, PatchInstallPlan.coverage("th14", patch))
    }

    @Test
    fun `coverage is partial when an unhandled diff rides along`() {
        // ANM header diffs have no launcher-side applier: they stay
        // unsupported, so the patch reports PARTIAL, never FULL.
        val patch = patchWithFiles("th14/title.png", "th14/text.anm.jdiff")
        assertEquals(PatchInstallPlan.Coverage.PARTIAL, PatchInstallPlan.coverage("th14", patch))
    }

    @Test
    fun `coverage is scripts only for the verified th20 lang_pt shape`() {
        // lang_pt ships th20/musiccmt.js + spells.js + stonetext.js and
        // nothing else: every entry is thcrap script data this launcher
        // cannot apply, so the honest answer is unavailable, not partial.
        val patch = patchWithFiles("th20/musiccmt.js", "th20/spells.js", "th20/stonetext.js")
        assertEquals(PatchInstallPlan.Coverage.UNSUPPORTED_ONLY, PatchInstallPlan.coverage("th20", patch))
    }

    @Test
    fun `coverage is none when the patch lists nothing for the game`() {
        // lang_pt has no th19/ prefix at all: Portuguese for TH19 is
        // unavailable upstream, and NONE says so instead of guessing.
        val patch = patchWithFiles("th06/title02.png")
        assertEquals(PatchInstallPlan.Coverage.NONE, PatchInstallPlan.coverage("th19", patch))
        assertEquals(PatchInstallPlan.Coverage.NONE, PatchInstallPlan.coverage("th075", patch))
    }
}
