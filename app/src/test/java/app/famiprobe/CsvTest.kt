package app.famiprobe

import org.junit.Assert.assertEquals
import org.junit.Test

class CsvTest {
    @Test
    fun roundTrip() {
        val s = Sample(
            epochMs = 1_793_000_000_000,
            type = "probe",
            label = "api",
            url = "https://example.jp/a?b=1,2",
            result = ProbeResult("1.2.3.4", 3, 10, 40, 120, 180, 401, 512, "SocketTimeoutException: \"read\" timed out"),
            network = "wifi",
            note = "SocketTimeoutException: \"read\" timed out",
        )
        val back = ProbeLog.fromCsv(ProbeLog.toCsv(s))
        assertEquals(s, back)
    }

    @Test
    fun parsesTargets() {
        val t = Settings.parseTargets("# comment\napi https://a.example/\n\nb.example\n")
        assertEquals(listOf(Target("api", "https://a.example/"), Target("b.example", "https://b.example/")), t)
    }
}
