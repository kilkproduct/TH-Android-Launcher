package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * Regression tests for the TH07 import validation that ran on every install.
 *
 * Real installs were rejected because validation re-parsed the entire PBG4
 * archive (and every entry inside it), which is far stricter than the pinned
 * engine's own loader. These tests pin the correct contract: accept anything
 * the engine itself accepts, reject a wrong version, and report an actionable
 * message.
 */
class Th07InstallValidationTest {

    private fun tempDir(): File = Files.createTempDirectory("th07-validate-test").toFile()

    /**
     * Minimal but plausible PBG4 file: the fixed 16-byte header followed by
     * enough filler that the entry-table offset genuinely lands inside the
     * file, which is what the engine's own open check requires.
     */
    private fun pbg4Header(): ByteArray {
        val header = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .put("PBG4".toByteArray(Charsets.US_ASCII))
            .putInt(3)          // entry count
            .putInt(0x40)       // file table offset
            .putInt(0x20)       // decompressed table size
            .array()
        return header + ByteArray(0x100 - header.size)
    }

    private fun bgmArchive(): ByteArray =
        ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x5641575a).putInt(1).putInt(0x700).putInt(0)
            .array()

    private fun fontFile(): ByteArray = byteArrayOf(0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)

    private fun installArchive(magic: ByteArray): File {
        val root = tempDir()
        File(root, "th07.dat").writeBytes(magic)
        File(root, "thbgm.dat").writeBytes(bgmArchive())
        File(root, "msgothic.ttc").writeBytes(fontFile())
        return root
    }

    @Test fun acceptsAPbg4FileWithoutParsingEveryEntry() {
        // The header alone is what the engine needs for version/shape checks.
        // Validation must not require a fully decodable entry table here.
        val root = installArchive(pbg4Header())
        assertEquals(Th07InstallValidation.Outcome.Ready, Th07InstallValidation.inspect(root))
    }

    @Test fun rejectsAFileThatIsNotPbg4() {
        val root = installArchive("NOPE".toByteArray(Charsets.US_ASCII) + ByteArray(0x100 - 4))
        val outcome = Th07InstallValidation.inspect(root)
        assertTrue("expected a rejection, got $outcome", outcome is Th07InstallValidation.Outcome.Rejected)
        assertTrue(
            (outcome as Th07InstallValidation.Outcome.Rejected).reason.contains("th07.dat")
        )
    }

    @Test fun rejectsAMissingBgmArchiveHeader() {
        val root = installArchive(pbg4Header())
        File(root, "thbgm.dat").writeBytes(ByteArray(16))
        val outcome = Th07InstallValidation.inspect(root)
        assertTrue(outcome is Th07InstallValidation.Outcome.Rejected)
    }

    @Test fun rejectsAMissingFontFile() {
        val root = installArchive(pbg4Header())
        File(root, "msgothic.ttc").delete()
        val outcome = Th07InstallValidation.inspect(root)
        assertTrue(outcome is Th07InstallValidation.Outcome.Rejected)
        assertTrue((outcome as Th07InstallValidation.Outcome.Rejected).reason.contains("msgothic.ttc"))
    }

    @Test fun reasonIsActionableAndNamesTheFolderProblem() {
        val root = installArchive(pbg4Header())
        File(root, "thbgm.dat").writeBytes(ByteArray(4))
        val outcome = Th07InstallValidation.inspect(root) as Th07InstallValidation.Outcome.Rejected
        // The message must tell the user what file was wrong and what was expected.
        assertTrue(outcome.reason.contains("thbgm.dat"))
        assertTrue(outcome.reason.contains("TH07 1.00b"))
    }
}
