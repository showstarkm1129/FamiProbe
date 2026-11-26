package app.famiprobe

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

object Schedule {
    /**
     * その時刻に使う計測間隔（秒）。
     * 時間帯内は一定にする。間隔を変えるとモバイル回線の省電力状態（空くと復帰に数百ms掛かる）が
     * 変わり、それだけで応答時間が大きく動いてしまうため
     */
    fun intervalAt(t: ZonedDateTime, s: Settings): Int =
        if (t.hour in s.startHour until s.endHour) s.windowIntervalSec else s.idleIntervalSec

    /**
     * now の次の計測時刻（epoch ms）。間隔の倍数になる壁時計の時刻に揃えるので、
     * 15秒間隔なら必ず :00:00 ちょうどの計測が入る
     */
    fun nextRun(nowMs: Long, s: Settings, zone: ZoneId = ZoneId.systemDefault()): Long {
        val t = Instant.ofEpochMilli(nowMs).atZone(zone)
        val stepMs = intervalAt(t, s).coerceAtLeast(5) * 1000L
        val dayStart = t.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        return dayStart + ((nowMs - dayStart) / stepMs + 1) * stepMs
    }
}
