package app.famiprobe

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ScheduleTest {
    private val zone = ZoneId.of("Asia/Tokyo")
    private val s = Settings()

    private fun at(h: Int, m: Int, sec: Int = 0) =
        ZonedDateTime.of(2026, 10, 29, h, m, sec, 0, zone)

    private fun next(h: Int, m: Int, sec: Int = 0) =
        java.time.Instant.ofEpochMilli(Schedule.nextRun(at(h, m, sec).toInstant().toEpochMilli(), s, zone)).atZone(zone)

    @Test
    fun constantInsideWindow() {
        assertEquals(15, Schedule.intervalAt(at(7, 0), s))
        assertEquals(15, Schedule.intervalAt(at(11, 0), s))
        assertEquals(15, Schedule.intervalAt(at(11, 45), s))
        assertEquals(15, Schedule.intervalAt(at(22, 59), s))
    }

    @Test
    fun outsideWindowIsIdle() {
        assertEquals(600, Schedule.intervalAt(at(3, 0), s))
        assertEquals(600, Schedule.intervalAt(at(23, 0), s))
    }

    @Test
    fun alignsToWallClock() {
        assertEquals(at(10, 58, 15), next(10, 58, 3))
        assertEquals(at(11, 0, 0), next(10, 59, 50))
        assertEquals(at(11, 0, 15), next(11, 0, 0))
        assertEquals(at(7, 0), next(6, 55))
    }
}
