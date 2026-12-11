package org.touhou.android

import kotlin.math.roundToInt

/**
 * The arithmetic behind every number the floating monitor shows.
 *
 * The overlay is only worth having if it tells the truth. Its job on a phone running a
 * 2002 game is to say *why* the game stutters -- throttling, memory pressure, a hot
 * battery -- and a row that guesses, or that is labelled as something it is not, is
 * worse than no row at all. Three of the old rows did exactly that:
 *
 *  - "RAM (sys)" printed the device's *installed* memory, so it read as usage and never
 *    moved: it is now total minus available, which is what was asked for;
 *  - "RAM (app)" counted only `dalvikPrivateDirty`, the Java heap, while the game's
 *    megabytes are native -- it is now the process's total PSS;
 *  - "Temp" read a `thermal.sensor.temperature` system property that does not exist on
 *    any shipping Android device, so the row never appeared; the battery's own
 *    temperature sensor is real on every phone and is what the row now shows.
 *
 * Everything here is a pure function of a measurement, so the parts that can be wrong
 * are covered by a JVM test instead of by looking at a phone.
 */
internal object SystemMonitorMetrics {

    /** One `/proc/stat` sample of the aggregate CPU line, in jiffies. */
    internal data class CpuTimes(val busy: Long, val idle: Long) {
        val total: Long get() = busy + idle
    }

    /**
     * Parses the first line of `/proc/stat` (`cpu user nice system idle iowait irq
     * softirq steal ...`), or null when the text is not that.
     *
     * `busy` excludes idle *and* iowait, because a core waiting on storage is not doing
     * the game's work -- counting it as busy is how a monitor reports 100% while the
     * screen is frozen.
     */
    fun parseCpuTimes(firstLine: String?): CpuTimes? {
        if (firstLine.isNullOrBlank()) return null
        val parts = firstLine.trim().split(Regex("\\s+"))
        if (parts.size < 5 || parts[0] != "cpu") return null
        val values = parts.drop(1).map { it.toLongOrNull() ?: return null }
        val idle = values[3] + (values.getOrNull(4) ?: 0L)
        // Steal and the guest columns are further along; the first eight cover every
        // field any kernel reports, and guests are already counted in user/nice.
        val total = values.take(8).sum()
        val busy = total - idle
        if (total <= 0L || busy < 0L || idle < 0L) return null
        return CpuTimes(busy = busy, idle = idle)
    }

    /**
     * Percent of CPU time busy between two samples, or null when the pair cannot say.
     *
     * Null rather than zero on the first sample: there is nothing to compare against
     * yet, and "0.0%" would be a claim. A reset counter (a suspend, or a kernel that
     * rewrites the file) is the same answer for the same reason.
     */
    fun cpuUsagePercent(previous: CpuTimes?, current: CpuTimes): Double? {
        if (previous == null) return null
        val totalDelta = current.total - previous.total
        val busyDelta = current.busy - previous.busy
        if (totalDelta <= 0L || busyDelta < 0L) return null
        return (busyDelta.toDouble() / totalDelta.toDouble() * 100.0).coerceIn(0.0, 100.0)
    }

    /**
     * Used system memory in MB: total minus available.
     *
     * Null when the two figures cannot describe a device -- no total at all, or more
     * available than exists. "0 MB used of 8 GB" and a negative figure are both
     * fabrications, and the row is left out rather than printed.
     */
    fun usedRamMb(totalBytes: Long, availableBytes: Long): Long? {
        if (totalBytes <= 0L) return null
        if (availableBytes < 0L || availableBytes > totalBytes) return null
        return (totalBytes - availableBytes) / (1024L * 1024L)
    }

    /** Bytes in MB, rounded down: this is a monitor, not an accountant. */
    fun toMb(bytes: Long): Long = if (bytes <= 0L) 0L else bytes / (1024L * 1024L)

    /**
     * The battery's temperature in Celsius.
     *
     * `Intent.EXTRA_TEMPERATURE` is tenths of a degree. A reading of zero or less is a
     * device that does not have the sensor populated, and null is the honest answer:
     * 0.0 °C would be a measurement, and the battery has never been at 0.0 °C while
     * playing a game.
     */
    fun batteryTemperatureCelsius(rawTenths: Int): Float? =
        if (rawTenths <= 0) null else rawTenths / 10.0f

    /**
     * `PowerManager`'s thermal status (API 29+) as a word, or null for a value this
     * build does not know -- a future platform adding a state must not produce a
     * number the player cannot interpret.
     */
    fun thermalStatusName(status: Int): String? = when (status) {
        0 -> "None"
        1 -> "Light"
        2 -> "Moderate"
        3 -> "Severe"
        4 -> "Critical"
        5 -> "Emergency"
        6 -> "Shutdown"
        else -> null
    }

    /**
     * "3.2" out of `DeviceConfigurationInfo.glEsVersion`, which reports "OpenGL ES 3.2".
     *
     * This is the real renderer *version* the device advertises. The old row read
     * `ro.hardware.renderer`, a property no phone sets, and printed "GPU: n/a" or the
     * board name instead -- a label pretending to be a measurement.
     */
    fun glEsVersionLabel(reported: String?): String? {
        val trimmed = reported?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val digits = trimmed.filter { it.isDigit() || it == '.' }.trim('.')
        return digits.ifEmpty { null }
    }

    /**
     * The refresh rate row: the rate the overlay's own frames are arriving at.
     *
     * It is *not* the game's frame rate -- a separate window cannot see inside another
     * process -- which is exactly why it is labelled "Refresh" and not "FPS": on a
     * 120 Hz phone it reads 120 whether the game is running at 60 or dropping frames,
     * and the old label turned that honest number into a false claim.
     */
    fun refreshLabel(hz: Float?): String? = when {
        hz == null || hz.isNaN() || hz <= 0f -> null
        else -> "${hz.roundToInt()} Hz"
    }
}
