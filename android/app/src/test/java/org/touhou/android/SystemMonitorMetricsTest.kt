package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every number the floating monitor prints.
 *
 * The complaint that started this file was that the monitor "still isn't true": the FPS
 * row was labelled as the game's frame rate when it could only ever be the overlay's
 * own, the system RAM row printed installed memory, and the temperature row read a
 * property Android does not have. Each case below pins one of those down, because a
 * monitor that lies is worse than no monitor.
 */
class SystemMonitorMetricsTest {

    @Test
    fun `the cpu line is parsed into busy and idle time`() {
        // Real shape of /proc/stat line one, on a 4-core phone.
        val times = SystemMonitorMetrics.parseCpuTimes("cpu  12345 678 2345 98765 4321 12 34 0 0 0")
        assertEquals(12345L + 678L + 2345L + 12L + 34L, times!!.busy)
        assertEquals(98765L + 4321L, times.idle)
        assertEquals(times.busy + times.idle, times.total)
    }

    @Test
    fun `a line that is not the cpu summary is not a sample`() {
        assertNull("an empty file says nothing", SystemMonitorMetrics.parseCpuTimes(null))
        assertNull(SystemMonitorMetrics.parseCpuTimes(""))
        assertNull("a per-core line is not the aggregate", SystemMonitorMetrics.parseCpuTimes("cpu0 1 2 3 4"))
        assertNull("truncated text is not a sample", SystemMonitorMetrics.parseCpuTimes("cpu 1 2"))
        assertNull("a name that is not a number is not a sample", SystemMonitorMetrics.parseCpuTimes("cpu x 2 3 4"))
    }

    @Test
    fun `cpu usage is the busy part of the interval between two samples`() {
        val first = SystemMonitorMetrics.CpuTimes(busy = 100L, idle = 100L)
        val second = SystemMonitorMetrics.CpuTimes(busy = 150L, idle = 150L)
        assertEquals(50.0, SystemMonitorMetrics.cpuUsagePercent(first, second)!!, 0.0001)
        val idleOnly = SystemMonitorMetrics.CpuTimes(busy = 100L, idle = 200L)
        assertEquals(0.0, SystemMonitorMetrics.cpuUsagePercent(first, idleOnly)!!, 0.0001)
    }

    @Test
    fun `the first sample reports nothing instead of zero`() {
        // Null, not 0.0: on the first tick there is no interval to measure, and
        // "0.0%" is a measurement the monitor has not made.
        assertNull(SystemMonitorMetrics.cpuUsagePercent(null, SystemMonitorMetrics.CpuTimes(1L, 1L)))
        // A counter that went backwards (a suspend, a rewritten file) is the same case.
        val first = SystemMonitorMetrics.CpuTimes(busy = 100L, idle = 100L)
        val reset = SystemMonitorMetrics.CpuTimes(busy = 1L, idle = 1L)
        assertNull(SystemMonitorMetrics.cpuUsagePercent(first, reset))
    }

    @Test
    fun `system ram is what is used, not what is installed`() {
        val total = 8L * 1024 * 1024 * 1024
        val available = 3L * 1024 * 1024 * 1024
        assertEquals(5L * 1024, SystemMonitorMetrics.usedRamMb(total, available)!!)
        // An impossible figure says nothing rather than something false: more available
        // than the device has, or no total, is not "everything is used".
        assertNull(SystemMonitorMetrics.usedRamMb(total, total * 2))
        assertNull(SystemMonitorMetrics.usedRamMb(0L, 0L))
        // A device with everything free is a real, if rare, answer.
        assertEquals(0L, SystemMonitorMetrics.usedRamMb(total, total)!!)
    }

    @Test
    fun `battery temperature is tenths of a degree, and zero is not a reading`() {
        assertEquals(31.2f, SystemMonitorMetrics.batteryTemperatureCelsius(312)!!, 0.0001f)
        assertEquals(45.0f, SystemMonitorMetrics.batteryTemperatureCelsius(450)!!, 0.0001f)
        assertNull("a device without the sensor reports nothing", SystemMonitorMetrics.batteryTemperatureCelsius(0))
        assertNull(SystemMonitorMetrics.batteryTemperatureCelsius(-1))
    }

    @Test
    fun `thermal status names the states and refuses unknown ones`() {
        assertEquals("None", SystemMonitorMetrics.thermalStatusName(0))
        assertEquals("Moderate", SystemMonitorMetrics.thermalStatusName(2))
        assertEquals("Shutdown", SystemMonitorMetrics.thermalStatusName(6))
        assertNull("a state this build does not know is not a word to print", SystemMonitorMetrics.thermalStatusName(7))
        assertNull(SystemMonitorMetrics.thermalStatusName(-1))
    }

    @Test
    fun `the gl version is the version, not the board name`() {
        assertEquals("3.2", SystemMonitorMetrics.glEsVersionLabel("OpenGL ES 3.2"))
        assertEquals("2.0", SystemMonitorMetrics.glEsVersionLabel("OpenGL ES 2.0"))
        assertNull(SystemMonitorMetrics.glEsVersionLabel(null))
        assertNull(SystemMonitorMetrics.glEsVersionLabel("  "))
        assertNull("a report with no version is not a version", SystemMonitorMetrics.glEsVersionLabel("OpenGL ES"))
    }

    @Test
    fun `the frame rate row says what it measures`() {
        assertEquals("120 Hz", SystemMonitorMetrics.refreshLabel(120.4f))
        assertEquals("59 Hz", SystemMonitorMetrics.refreshLabel(59.2f))
        assertNull("nothing measured yet", SystemMonitorMetrics.refreshLabel(null))
        assertNull(SystemMonitorMetrics.refreshLabel(0f))
        assertNull(SystemMonitorMetrics.refreshLabel(Float.NaN))
        // The label must not claim to be the game's frame rate: a separate window
        // cannot see inside the game's process, and the old "FPS" row implied it could.
        assertTrue("the row is a refresh rate", SystemMonitorMetrics.refreshLabel(90f)!!.endsWith("Hz"))
    }
}
