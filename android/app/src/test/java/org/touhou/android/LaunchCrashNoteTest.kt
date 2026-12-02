package org.touhou.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The crash note is the only way a native crash reaches the screen, so the rules
 * for trusting it matter: a note that is shown again after it has been explained
 * reads as a fault in the launcher, and a note that is dropped leaves the player
 * with the original silent close.
 */
class LaunchCrashNoteTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val root: File get() = temporaryFolder.root

    private fun sessionStarted() = File(root, LaunchCrashNote.SESSION_FILE).writeText("")

    private fun crash(message: String) = File(root, LaunchCrashNote.CRASH_FILE).writeText(message)

    @Test
    fun `a note from a session that was starting is returned`() {
        sessionStarted()
        crash("engine crashed: SIGSEGV at 0x0")
        val note = LaunchCrashNote.consume(root)
        assertNotNull(note)
        assertTrue(note == "engine crashed: SIGSEGV at 0x0")
    }

    @Test
    fun `the note is consumed so it is shown once`() {
        sessionStarted()
        crash("engine crashed: SIGSEGV at 0x0")
        LaunchCrashNote.consume(root)
        assertNull(LaunchCrashNote.consume(root))
        assertTrue(!File(root, LaunchCrashNote.CRASH_FILE).exists())
        assertTrue(!File(root, LaunchCrashNote.SESSION_FILE).exists())
    }

    @Test
    fun `nothing is reported when there is no note`() {
        sessionStarted()
        assertNull(LaunchCrashNote.consume(root))
        // Without a note there is nothing to explain, so the marker is left alone:
        // a clean exit removes it, and a crash writes a note before anything else.
        assertTrue(File(root, LaunchCrashNote.SESSION_FILE).exists())
    }

    @Test
    fun `an empty note is not reported`() {
        sessionStarted()
        crash("   \n ")
        assertNull(LaunchCrashNote.consume(root))
    }

    @Test
    fun `a marker left behind means a session never finished`() {
        // This is how a death no signal handler saw is told apart from an ordinary
        // start: the marker is only written when a game session begins, and only
        // removed when it ends cleanly.
        assertFalse(LaunchCrashNote.sessionWasStarting(root))
        sessionStarted()
        assertTrue(LaunchCrashNote.sessionWasStarting(root))
    }

    @Test
    fun `consuming a note clears the marker as well`() {
        // A stale marker with no note would suppress the next report, so both go
        // together.
        sessionStarted()
        crash("engine crashed: SIGSEGV at 0x0")
        LaunchCrashNote.consume(root)
        assertFalse(LaunchCrashNote.sessionWasStarting(root))
    }

    @Test
    fun `a null address is explained rather than just printed`() {
        val text = LaunchCrashNote.describe("engine crashed: SIGSEGV at 0x0")
        assertTrue(text.contains("file did not load") || text.contains("Re-import"))
    }

    @Test
    fun `a real address is not mistaken for a null one`() {
        // "0x0f31" starts with 0x0 but is a real fault address; advising a
        // re-import there would send the player after the wrong problem.
        val text = LaunchCrashNote.describe("engine crashed: SIGSEGV at 0x0f31")
        assertTrue(!text.contains("file did not load"))
    }

    @Test
    fun `other crashes are passed through with their detail`() {
        val text = LaunchCrashNote.describe("engine crashed: SIGABRT at 0x7f31")
        assertTrue(text.contains("SIGABRT at 0x7f31"))
    }
}
