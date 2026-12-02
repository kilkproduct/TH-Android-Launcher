package org.touhou.android

import java.io.File

/**
 * The record a native crash leaves behind, and the rules for turning it into a
 * message.
 *
 * The engine runs as one process: a segfault inside it takes the activity with
 * it, before `onDestroy` can report anything, so a failed launch is
 * indistinguishable from a successful one that was closed. The C++ side
 * (`th06_android_crash.cpp`) writes a note for exactly that case, and this reads
 * it on the next start.
 *
 * Two files, both in the private save directory:
 *  - `launch.crash.txt` — written by the crash handler, deleted once shown;
 *  - `launch.in-progress` — created when a session starts and removed when it
 *    ends cleanly, so a note is only trusted when a session was in fact starting.
 *
 * These names must match the ones the C++ side builds.
 */
internal object LaunchCrashNote {

    const val CRASH_FILE = "launch.crash.txt"
    const val SESSION_FILE = "launch.in-progress"

    /**
     * Reads and clears the crash note for [saveRoot].
     *
     * Returns null when there is nothing to report. A note is only returned while
     * the in-progress marker exists too: without it the note is from a session
     * that has already been explained, and showing it again on every later start
     * would be worse than showing nothing.
     *
     * Deleting as part of reading is deliberate — a crash message that reappears
     * on every launch reads as a fault in the launcher rather than a report of a
     * fault in the engine.
     */
    fun consume(saveRoot: File): String? {
        val crash = File(saveRoot, CRASH_FILE)
        val session = File(saveRoot, SESSION_FILE)
        if (!crash.isFile) return null
        val text = runCatching { crash.readText().trim() }.getOrNull().orEmpty()
        // Both files are cleared whichever way this goes: a stale marker with no
        // note would otherwise suppress a real crash later.
        crash.delete()
        session.delete()
        if (text.isEmpty()) return null
        return text
    }

    /**
     * Whether a game session was starting and never ended.
     *
     * Read before [consume], which clears the marker: a launch that dies without
     * the signal handler running still leaves this behind, which is how that case
     * is told apart from an ordinary start.
     */
    fun sessionWasStarting(saveRoot: File): Boolean = File(saveRoot, SESSION_FILE).isFile

    /**
     * The sentence shown to the player for [note].
     *
     * Says what happened and, where the crash makes it likely, what to do about
     * it. A null address almost always means a pointer that was never set, which
     * in this engine means data that did not load, so the advice points there
     * instead of at the crash itself.
     */
    fun describe(note: String): String {
        // A null fault address is the one case worth advising on: in this engine a
        // pointer that was never set almost always means data that did not load.
        // Matched exactly so a real address such as "at 0x0f31" is not mistaken
        // for it.
        val hint = when {
            note.endsWith(" at 0x0") || note.contains("at null") ->
                " That usually means a game file did not load. Re-import the game folder, and " +
                    "install the font if you have not already."
            else -> " The details above are what the engine was doing when it stopped."
        }
        return "The game stopped unexpectedly. $note$hint"
    }
}
