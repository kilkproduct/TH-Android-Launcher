package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The report is the only thing anyone can act on after a game stops, so its shape
 * is checked here rather than trusted to a phone.
 *
 * The two rules that matter: nothing is dropped silently (a missing log is stated,
 * not omitted), and the text stays small enough to paste.
 */
class LaunchReportTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val filesDir: File get() = temporaryFolder.root

    private fun compose(
        reason: String = "The engine could not start.",
        crashNote: String? = "SIGSEGV in GameThread at 0x0",
        logs: List<File> = emptyList()
    ): String = LaunchReport.compose(
        title = "TH06",
        reason = reason,
        crashNote = crashNote,
        appVersion = "v1.0 (7)",
        platform = "Google Pixel / Android 14 (API 34, arm64-v8a)",
        dataDirectory = File(filesDir, "games/th06"),
        saveDirectory = File(filesDir, "saves/th06"),
        logs = logs
    )

    @Test
    fun `the report names the title, the reason and the build`() {
        val report = compose()
        assertTrue(report.startsWith("TH06 could not start"))
        assertTrue(report.contains("The engine could not start."))
        assertTrue(report.contains("v1.0 (7)"))
        assertTrue(report.contains("API 34"))
    }

    @Test
    fun `a crash record is included when there is one`() {
        // The signal and the fault address are the most useful line for an engine
        // crash, so they must not be summarised away.
        assertTrue(compose().contains("SIGSEGV in GameThread at 0x0"))
    }

    @Test
    fun `no crash record means no empty section`() {
        // A section with a heading and nothing under it reads as "a crash was
        // detected and then lost".
        val report = compose(crashNote = null)
        assertFalse(report.contains("Crash record"))
        assertFalse(report.contains("(none recorded)"))
    }

    @Test
    fun `a missing log is stated rather than left out`() {
        // "No log" and "empty log" are different diagnoses, so silence is wrong.
        val report = compose(logs = emptyList())
        assertTrue(report.contains("no log file found"))
    }

    @Test
    fun `the log is included with its own heading`() {
        val log = File(filesDir, "log.txt").apply { writeText("error: could not open bgm") }
        val report = compose(logs = listOf(log))
        assertTrue(report.contains("Engine log: log.txt"))
        assertTrue(report.contains("error: could not open bgm"))
        assertFalse(report.contains("no log file found"))
    }

    @Test
    fun `an empty log says so instead of showing nothing`() {
        val log = File(filesDir, "log.txt").apply { writeText("") }
        assertTrue(LaunchReport.tailOf(log) == "(empty)")
    }

    @Test
    fun `a missing file is described by its path`() {
        val missing = File(filesDir, "absent.txt")
        assertEquals("(missing: ${missing.absolutePath})", LaunchReport.tailOf(missing))
    }

    @Test
    fun `an unreadable file does not throw`() {
        // A directory where a log is expected is the cheap stand-in for a read
        // failure; the point is that reporting never becomes a second crash.
        val directory = File(filesDir, "not-a-log").apply { mkdirs() }
        assertTrue(LaunchReport.tailOf(directory).startsWith("(missing"))
    }

    @Test
    fun `a long log keeps its tail, because that is what explains the crash`() {
        val log = File(filesDir, "log.txt")
        log.writeText((1..1000).joinToString("\n") { "line $it" })
        val tail = LaunchReport.tailOf(log)
        // A line limit, so the whole file cannot arrive on the clipboard.
        assertTrue("expected a trim notice, got: ${tail.take(80)}", tail.startsWith("(trimmed:"))
        assertTrue("the newest line must survive", tail.contains("line 1000"))
        assertFalse("the oldest lines must not", tail.contains("line 1\n"))
        assertTrue(tail.length < 40_000)
    }

    @Test
    fun `a short log is passed through unchanged`() {
        val log = File(filesDir, "log.txt").apply { writeText("a\nb\nc") }
        assertEquals("a\nb\nc", LaunchReport.tailOf(log))
    }

    @Test
    fun `the summary is one line taken from the report itself`() {
        // The screen gets the same reason the report holds, rather than a second,
        // differently-worded account of it.
        assertEquals("TH06 could not start. The engine could not start.", LaunchReport.summary(compose()))
    }

    @Test
    fun `a truncated report shows its title rather than a heading`() {
        // Never "Reason" on its own: that is structure, and it would be the only
        // thing the player saw about the failure.
        assertEquals("TH06 could not start", LaunchReport.summary("TH06 could not start\n=====\n"))
        assertEquals(
            "Something stopped. Tap Copy error log to get the details.",
            LaunchReport.summary("Reason\n------\n")
        )
    }

    @Test
    fun `a report with no reason heading still yields something to show`() {
        // Nothing here should ever produce an empty message: the button would then
        // sit under a blank line with no hint that anything failed.
        val summary = LaunchReport.summary("garbage")
        assertTrue(summary.isNotBlank())
        assertTrue(summary.contains("garbage"))
    }

    @Test
    fun `a stored report survives and is read back`() {
        val report = compose()
        LaunchReport.store(filesDir, report)
        assertEquals(report, LaunchReport.last(filesDir))
    }

    @Test
    fun `no stored report reads as null rather than an empty string`() {
        assertNull(LaunchReport.last(filesDir))
    }

    @Test
    fun `storing a second report replaces the first`() {
        LaunchReport.store(filesDir, "first")
        LaunchReport.store(filesDir, "second")
        assertEquals("second", LaunchReport.last(filesDir))
    }

    @Test
    fun `the copy button appears for the failure the report describes`() {
        val report = compose()
        val message = "TH06 could not start. The engine could not start."
        assertTrue(LaunchReport.shouldOffer(message, report))
    }

    @Test
    fun `no button over an ordinary message`() {
        // "TH06 installed" is not a fault, and a copy button beside it would imply
        // one.
        assertFalse(LaunchReport.shouldOffer("TH06 installed.", compose()))
        assertFalse(LaunchReport.shouldOffer("", compose()))
    }

    @Test
    fun `no button for a different failure than the one shown`() {
        // Reports are built in the background, so a late one can belong to a crash
        // the player is no longer looking at. Handing that over would be worse than
        // offering nothing.
        val older = compose(reason = "The engine needed th07.dat but could not open it.")
        val newer = "TH07 could not start. Something else entirely."
        assertFalse(LaunchReport.shouldOffer(newer, older))
    }

    @Test
    fun `no button without a report at all`() {
        assertFalse(LaunchReport.shouldOffer("TH06 could not start. Boom.", null))
        assertFalse(LaunchReport.shouldOffer("TH06 could not start. Boom.", ""))
    }

    @Test
    fun `logs are found by name and deduplicated`() {
        val saves = File(filesDir, "saves/th06").apply { mkdirs() }
        File(saves, "log.txt").writeText("engine")
        val extra = File(saves, "log.txt")
        val found = LaunchReport.logsFor(saves, extra)
        assertEquals(1, found.size)
        assertEquals("log.txt", found.single().name)
    }

    @Test
    fun `a title that renamed its log still gets it into the report`() {
        val saves = File(filesDir, "saves/th07").apply { mkdirs() }
        File(saves, "th07.log").writeText("something")
        assertEquals(listOf("th07.log"), LaunchReport.logsFor(saves, null).map { it.name })
    }

    @Test
    fun `no save directory is not a failure to find logs`() {
        assertTrue(LaunchReport.logsFor(null, null).isEmpty())
        assertTrue(LaunchReport.logsFor(File(filesDir, "absent"), null).isEmpty())
    }

    @Test
    fun `a report says which game it is about`() {
        // Which game a failure belongs to decides where its message is shown, so it is read
        // back from the report rather than kept beside it: the report is what survives a
        // crash, and a sidecar file could be missing or stale.
        assertEquals("th06", LaunchReport.gameOf(TH06_REPORT))
        assertEquals("th07", LaunchReport.gameOf(TH07_REPORT))
        assertEquals("th08", LaunchReport.gameOf(TH08_REPORT))
        assertEquals("th09", LaunchReport.gameOf(TH09_REPORT))
        assertEquals("th10", LaunchReport.gameOf(TH10_REPORT))
        assertEquals("th11", LaunchReport.gameOf(TH11_REPORT))
        assertEquals("th12", LaunchReport.gameOf(TH12_REPORT))
        assertEquals("th13", LaunchReport.gameOf(TH13_REPORT))
        assertEquals("th14", LaunchReport.gameOf(TH14_REPORT))
        assertEquals("th15", LaunchReport.gameOf(TH15_REPORT))
        assertEquals("th16", LaunchReport.gameOf(TH16_REPORT))
        assertEquals("th17", LaunchReport.gameOf(TH17_REPORT))
        assertEquals("th19", LaunchReport.gameOf(TH19_REPORT))
        assertEquals("th20", LaunchReport.gameOf(TH20_REPORT))
        assertEquals("th06", LaunchReport.gameOf("th06 could not start\n=====\n"))
    }

    @Test
    fun `a report that names no game is not attributed to one`() {
        // Better to show an unattributed message on the library than to pin it on the
        // wrong game, which is the bug this whole check exists to stop.
        assertNull("an empty report", LaunchReport.gameOf(""))
        assertNull("a report about the app", LaunchReport.gameOf("Import failed\n============\n"))
        assertNull("a title that merely starts with the name", LaunchReport.gameOf("TH060 notes\n"))
        assertNull("an engine this build does not know", LaunchReport.gameOf("TH99 could not start\n"))
    }

    private companion object {
        const val TH06_REPORT = "TH06 could not start\n====================\n\nApp:      v1\n"
        const val TH07_REPORT = "TH07 could not start\n====================\n\nApp:      v1\n"
        const val TH08_REPORT = "TH08 could not start\n====================\n\nApp:      v1\n"
        const val TH09_REPORT = "TH09 could not start\n====================\n\nApp:      v1\n"
        const val TH10_REPORT = "TH10 could not start\n====================\n\nApp:      v1\n"
        const val TH11_REPORT = "TH11 could not start\n====================\n\nApp:      v1\n"
        const val TH12_REPORT = "TH12 could not start\n====================\n\nApp:      v1\n"
        const val TH13_REPORT = "TH13 could not start\n====================\n\nApp:      v1\n"
        const val TH14_REPORT = "TH14 could not start\n====================\n\nApp:      v1\n"
        const val TH15_REPORT = "TH15 could not start\n====================\n\nApp:      v1\n"
        const val TH16_REPORT = "TH16 could not start\n====================\n\nApp:      v1\n"
        const val TH17_REPORT = "TH17 could not start\n====================\n\nApp:      v1\n"
        const val TH19_REPORT = "TH19 could not start\n====================\n\nApp:      v1\n"
        const val TH20_REPORT = "TH20 could not start\n====================\n\nApp:      v1\n"
    }
}
