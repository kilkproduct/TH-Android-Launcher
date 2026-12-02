package org.touhou.android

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
        // The stale marker is cleared anyway: leaving it could suppress a real
        // crash recorded before the next launch.
        assertTrue(!File(root, LaunchCrashNote.SESSION_FILE).exists())
    }

    @Test
    fun `an empty note is not reported`() {
        sessionStarted()
        crash("   \n ")
        assertNull(LaunchCrashNote.consume(root))
    }

    @Test
    fun `a null address is explained rather than just printed`() {
        val text = LaunchCrashNote.describe("engine crashed: SIGSEGV at 0x0")
        assertTrue(text.contains("file did not load") || text.contains("Re-import"))
    }

    @Test
    fun `other crashes are passed through with their detail`() {
        val text = LaunchCrashNote.describe("engine crashed: SIGABRT at 0x7f31")
        assertTrue(text.contains("SIGABRT at 0x7f31"))
    }
}
