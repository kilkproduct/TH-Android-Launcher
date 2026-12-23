package org.touhou.android

import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The diagnostics contract, on the JVM: classification is honest, the store
 * respects its byte cap, and every export parses as schemaVersion-2 JSON
 * within the 10 MB written-file cap. (Both caps are asserted, not assumed.)
 */
class DiagnosticsTest {

    private fun incident(
        category: IncidentCategory = IncidentCategory.APP_EXCEPTION,
        timestampMs: Long = 1_700_000_000_000L,
        summary: String = "boom",
        stackTrace: List<String> = listOf("at com.example.Foo.bar(Foo.kt:1)"),
    ) = DiagnosticIncident(
        id = DiagnosticIncident.newId(),
        timestampMs = timestampMs,
        category = category,
        confidence = "high",
        summary = summary,
        exceptionType = "java.lang.RuntimeException",
        message = summary,
        stackTrace = stackTrace,
        gameId = "th095",
        gameTitle = "TH09.5",
        engineId = "th095-sdl2",
        appVersion = "1.1.0",
        versionCode = 10100L,
        buildType = "release",
        androidVersion = "14",
        apiLevel = 34,
        manufacturer = "Google",
        model = "Pixel 8",
        architecture = "arm64-v8a",
    )

    @Test
    fun `unsatisfied link error classifies as JNI failure`() {
        val (category, confidence) = IncidentClassifier.fromThrowable(
            RuntimeException("wrapper", UnsatisfiedLinkError("dlopen failed")),
            stage = null,
        )
        assertEquals(IncidentCategory.JNI_FAILURE, category)
        assertEquals("high", confidence)
    }

    @Test
    fun `plain throwable classifies as app exception`() {
        val (category, _) = IncidentClassifier.fromThrowable(
            IllegalStateException("broken"),
            stage = "settings-open",
        )
        assertEquals(IncidentCategory.APP_EXCEPTION, category)
    }

    @Test
    fun `missing native library reason classifies as JNI failure`() {
        val (category, confidence) = IncidentClassifier.fromLaunchFailure(
            "Its native libraries could not be loaded: dlopen failed"
        )
        assertEquals(IncidentCategory.JNI_FAILURE, category)
        assertEquals("high", confidence)
    }

    @Test
    fun `stub engine reason classifies as engine initialization failure`() {
        val (category, _) = IncidentClassifier.fromLaunchFailure(
            "This build carries no TH09.5 engine, so there is nothing to start."
        )
        assertEquals(IncidentCategory.ENGINE_INITIALIZATION_FAILURE, category)
    }

    @Test
    fun `could-not-open reason classifies as resource loading failure`() {
        val (category, _) = IncidentClassifier.fromLaunchFailure(
            "The engine needed th095.dat but could not open it. Re-import that file."
        )
        assertEquals(IncidentCategory.RESOURCE_LOADING_FAILURE, category)
    }

    @Test
    fun `native crash lines classify as native crash`() {
        val (category, confidence) = IncidentClassifier.fromNativeCrash(
            listOf("signal=11 fault-address=0x0 pid=42", "#00 pc 0001 libth095.so")
        )
        assertEquals(IncidentCategory.NATIVE_CRASH, category)
        assertEquals("high", confidence)
    }

    @Test
    fun `export document parses and carries the schema`() {
        val text = DiagnosticsJson.exportDocument(
            incidents = listOf(incident(summary = "quote \" and newline\nand backslash \\")),
            appName = "TH Android Launcher",
            appVersion = "1.1.0",
            versionCode = 10100L,
            buildType = "release",
            device = DeviceSnapshot("Google", "Pixel 8", "14", 34, "arm64-v8a", 4000L, 8000L, 123L),
            generatedAtMs = 1_700_000_000_000L,
        )
        val json = JSONObject(text)
        assertEquals(2, json.optInt("schemaVersion"))
        assertEquals(DiagnosticsJson.SCHEMA_VERSION, json.optInt("schemaVersion"))
        assertTrue(json.has("report"))
        assertTrue(json.has("application"))
        assertTrue(json.has("device"))
        val incidents = json.getJSONArray("incidents")
        assertEquals(1, incidents.length())
        val first = incidents.getJSONObject(0)
        assertEquals("APP_EXCEPTION", first.getString("category"))
        assertEquals("th095", first.getJSONObject("game").getString("id"))
        assertTrue(json.has("recentLogs"))
        // Escaping survived the round trip exactly.
        assertEquals(
            "quote \" and newline\nand backslash \\",
            first.getJSONObject("failure").getString("message"),
        )
    }

    @Test
    fun `export truncates long stacks with a marker instead of cutting JSON`() {
        val lines = (1..260).map { "frame $it " + "x".repeat(50) }
        val text = DiagnosticsJson.exportDocument(
            incidents = listOf(incident(stackTrace = lines)),
            appName = "TH Android Launcher",
            appVersion = null,
            versionCode = null,
            buildType = null,
            device = null,
            generatedAtMs = 1_700_000_000_000L,
        )
        val json = JSONObject(text)
        val stack = json.getJSONArray("incidents").getJSONObject(0)
            .getJSONObject("failure").getJSONArray("stackTrace")
        assertEquals(DiagnosticsJson.MAX_STACK_LINES + 1, stack.length())
        assertTrue(stack.getString(stack.length() - 1).contains("truncated"))
    }

    @Test
    fun `store round-trips incidents through disk`() {
        val root = Files.createTempDirectory("diag-store").toFile()
        val store = DiagnosticStore(root)
        val saved = incident(summary = "persisted")
        assertTrue(store.record(saved))
        val loaded = store.loadAll()
        assertEquals(1, loaded.size)
        assertEquals(saved.id, loaded[0].id)
        assertEquals(saved.summary, loaded[0].summary)
        assertEquals("th095", loaded[0].gameId)
        assertEquals(IncidentCategory.APP_EXCEPTION, loaded[0].category)
    }

    @Test
    fun `store never exceeds its byte cap and keeps the newest`() {
        val root = Files.createTempDirectory("diag-cap").toFile()
        val cap = 6_000L
        val store = DiagnosticStore(root, maxBytes = cap)
        val fat = (1..8).map { "frame $it " + "y".repeat(200) }
        val recorded = mutableListOf<DiagnosticIncident>()
        for (index in 0 until 12) {
            val item = incident(
                category = IncidentCategory.UNKNOWN_FAILURE,
                timestampMs = 1_700_000_000_000L + index,
                summary = "incident-$index",
                stackTrace = fat,
            )
            if (store.record(item)) recorded += item
        }
        assertTrue(
            "store holds ${store.totalBytes()} bytes over a $cap cap",
            store.totalBytes() <= cap,
        )
        val loaded = store.loadAll()
        assertTrue(loaded.isNotEmpty())
        assertEquals(recorded.last().id, loaded.first().id)
    }

    @Test
    fun `a single incident larger than the cap is refused, not stored over`() {
        val root = Files.createTempDirectory("diag-refuse").toFile()
        val store = DiagnosticStore(root, maxBytes = 512L)
        val fat = (1..60).map { "frame $it " + "z".repeat(400) }
        assertFalse(store.record(incident(stackTrace = fat)))
        assertEquals(0L, store.totalBytes())
    }

    @Test
    fun `pending launch marker round-trips and clears`() {
        val root = Files.createTempDirectory("diag-pending").toFile()
        val store = DiagnosticStore(root)
        assertEquals(null, store.readPending())
        store.writePending(
            PendingLaunch(
                "th095", "TH09.5", "th095-sdl2", "winmain", 42L,
                processUptimeMs = 1234L, availableMemoryMb = 2048L, totalMemoryMb = 8192L,
            )
        )
        val pending = store.readPending()
        assertNotNull(pending)
        assertEquals("th095", pending!!.gameId)
        assertEquals("winmain", pending.stage)
        // The launch-time snapshot rides along: a watchdog incident finalized
        // by the next process must describe the dying launch, not the relaunch.
        assertEquals(1234L, pending.processUptimeMs)
        assertEquals(2048L, pending.availableMemoryMb)
        assertEquals(8192L, pending.totalMemoryMb)
        assertEquals(42L, pending.startedAtMs)
        store.clearPending()
        assertEquals(null, store.readPending())
    }

    @Test
    fun `pending stage updates in place and keeps the snapshot`() {
        val root = Files.createTempDirectory("diag-pending-stage").toFile()
        val store = DiagnosticStore(root)
        // No marker: advancing a stage must not resurrect one.
        store.updatePendingStage("validated")
        assertEquals(null, store.readPending())
        store.writePending(
            PendingLaunch(
                "th095", "TH09.5", "th095-sdl2", "validation", 42L,
                processUptimeMs = 99L, availableMemoryMb = 1000L, totalMemoryMb = 8000L,
            )
        )
        store.updatePendingStage("winmain-entered")
        val pending = store.readPending()
        assertNotNull(pending)
        assertEquals("winmain-entered", pending!!.stage)
        assertEquals("th095", pending.gameId)
        assertEquals(99L, pending.processUptimeMs)
        assertEquals(42L, pending.startedAtMs)
    }

    @Test
    fun `scrubber removes install paths from exported text`() {
        val cleaned = DiagnosticScrubber.scrub(
            "open failed: /data/user/0/org.touhou.android/files/games/th095/th095.dat",
            listOf("/data/user/0/org.touhou.android/files"),
        )
        assertFalse(cleaned.contains("/data/user/0"))
        assertTrue(cleaned.contains("<app-files>/games/th095/th095.dat"))
    }

    @Test
    fun `timestamps are ISO-8601 with an offset`() {
        val text = DiagnosticsJson.iso8601(1_700_000_000_000L)
        assertTrue(
            "unexpected timestamp shape: $text",
            text.matches(Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}(Z|[+-]\\d{2}:\\d{2})")),
        )
    }

    @Test
    fun `export carries build sha device extras and recent logs`() {
        val text = DiagnosticsJson.exportDocument(
            incidents = listOf(incident(summary = "boom").copy(buildSha = "abc1234")),
            appName = "TH Android Launcher",
            appVersion = "1.1.0",
            versionCode = 10100L,
            buildType = "release",
            buildSha = "abc1234",
            device = DeviceSnapshot(
                "Google", "Pixel 8", "14", 34, "arm64-v8a", 4000L, 8000L, 123L,
                board = "board-x", brand = "google", displayWidthPx = 1080,
                displayHeightPx = 2400, densityDpi = 420, debuggable = false,
            ),
            generatedAtMs = 1_700_000_000_000L,
            recentLogs = listOf("2026-01-01T00:00:00.000Z op: launch"),
            liveLaunch = listOf(
                LiveLaunch("th095", "update-scene-state", "validation", 42000L),
            ),
        )
        val json = JSONObject(text)
        assertEquals("abc1234", json.getJSONObject("application").getString("buildSha"))
        val device = json.getJSONObject("device")
        assertEquals("board-x", device.getString("board"))
        assertEquals(1080, device.getInt("displayWidthPx"))
        assertEquals(1, json.getJSONArray("recentLogs").length())
        val first = json.getJSONArray("incidents").getJSONObject(0)
        assertEquals("abc1234", first.getJSONObject("application").getString("buildSha"))
        val live = json.getJSONArray("liveLaunch").getJSONObject(0)
        assertEquals("th095", live.getString("gameId"))
        assertEquals("update-scene-state", live.getString("stage"))
        assertEquals(42000L, live.getLong("markerAgeMs"))
    }

    @Test
    fun `export never exceeds ten megabytes however fat the store is`() {
        val fat = (1..400).map { "frame $it " + "x".repeat(1000) }
        val incidents = (0 until 40).map { index ->
            incident(
                category = IncidentCategory.NATIVE_CRASH,
                timestampMs = 1_700_000_000_000L + index * 1000L,
                summary = "native-$index",
                stackTrace = fat,
            ).copy(nativeBacktrace = fat, logs = fat)
        }
        val text = DiagnosticsJson.exportDocument(
            incidents = incidents,
            appName = "TH Android Launcher",
            appVersion = "1.1.0",
            versionCode = 10100L,
            buildType = "release",
            device = null,
            generatedAtMs = 1_700_000_000_000L,
            recentLogs = (1..3000).map { "log line $it " + "y".repeat(200) },
        )
        val bytes = text.toByteArray(Charsets.UTF_8).size.toLong()
        assertTrue("export is $bytes bytes, cap ${DiagnosticsJson.MAX_EXPORT_BYTES}", bytes <= DiagnosticsJson.MAX_EXPORT_BYTES)
        val json = JSONObject(text)
        // Newest incident survived; the report admits the trimming.
        val kept = json.getJSONArray("incidents")
        assertTrue(kept.length() >= 1)
        assertEquals("native-39", kept.getJSONObject(0).getString("summary"))
        assertTrue(json.getJSONObject("report").getBoolean("exportTruncated"))
        assertTrue(json.getJSONObject("report").optInt("incidentsOmitted") > 0)
    }

    @Test
    fun `store round-trips build sha thread name and dump`() {
        val root = Files.createTempDirectory("diag-rich").toFile()
        val store = DiagnosticStore(root)
        val saved = incident(summary = "rich").copy(
            buildSha = "def5678",
            threadName = "main",
            threadDump = listOf("== thread 'main' state=RUNNABLE ==", "    at com.example.Foo.bar(Foo.kt:1)"),
        )
        assertTrue(store.record(saved))
        val loaded = store.loadAll()
        assertEquals(1, loaded.size)
        assertEquals("def5678", loaded[0].buildSha)
        assertEquals("main", loaded[0].threadName)
        assertEquals(2, loaded[0].threadDump.size)
    }

    @Test
    fun `the shipped cap is ten megabytes`() {
        assertEquals(10L * 1024L * 1024L, DiagnosticStore.MAX_TOTAL_BYTES)
    }
}
