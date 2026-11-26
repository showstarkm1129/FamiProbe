package app.famiprobe

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** CSV の1行。type は probe（計測）/ mark（ユーザーが更新を確認した印）/ info（開始・停止など） */
data class Sample(
    val epochMs: Long,
    val type: String,
    val label: String = "",
    val url: String = "",
    val result: ProbeResult = ProbeResult(),
    val network: String = "",
    /** probe ならエラー内容、mark / info ならメモ */
    val note: String = "",
)

/**
 * 1日1ファイルの CSV。外部ストレージのアプリ専用領域
 * （Android/data/app.famiprobe/files/logs/）に置くので、adb pull でも共有ボタンでも取り出せる
 */
object ProbeLog {
    const val HEADER =
        "time,epoch_ms,type,label,url,ip,dns_ms,connect_ms,tls_ms,ttfb_ms,total_ms,status,bytes,network,note"

    private val dayFormat = DateTimeFormatter.ofPattern("yyyyMMdd")
    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private val zone: ZoneId get() = ZoneId.systemDefault()

    private val _appended = MutableSharedFlow<List<Sample>>(extraBufferCapacity = 16)
    /** 追記した行。画面が今日のグラフを開いているときに読み直さず足すために使う */
    val appended: SharedFlow<List<Sample>> = _appended

    fun dir(context: Context): File =
        File(context.getExternalFilesDir(null), "logs").apply { mkdirs() }

    fun fileFor(context: Context, date: LocalDate): File =
        File(dir(context), "probe-${date.format(dayFormat)}.csv")

    fun availableDays(context: Context): List<LocalDate> =
        dir(context).listFiles().orEmpty()
            .mapNotNull { f ->
                Regex("probe-(\\d{8})\\.csv").matchEntire(f.name)?.groupValues?.get(1)
                    ?.let { runCatching { LocalDate.parse(it, dayFormat) }.getOrNull() }
            }
            .sorted()

    @Synchronized
    fun append(context: Context, samples: List<Sample>) {
        if (samples.isEmpty()) return
        // 日付は行ごとに見る。日をまたいだ計測が前日のファイルに入らないように
        samples.groupBy { Instant.ofEpochMilli(it.epochMs).atZone(zone).toLocalDate() }
            .forEach { (date, rows) ->
                val f = fileFor(context, date)
                val fresh = !f.exists()
                f.appendText(buildString {
                    if (fresh) append(HEADER).append('\n')
                    rows.forEach { append(toCsv(it)).append('\n') }
                })
            }
        _appended.tryEmit(samples)
    }

    fun read(context: Context, date: LocalDate): List<Sample> {
        val f = fileFor(context, date)
        if (!f.exists()) return emptyList()
        return f.readLines().drop(1).mapNotNull { fromCsv(it) }
    }

    fun toCsv(s: Sample): String {
        val r = s.result
        val time = Instant.ofEpochMilli(s.epochMs).atZone(zone).format(timeFormat)
        return listOf(
            time, s.epochMs.toString(), s.type, s.label, s.url, r.ip.orEmpty(),
            r.dnsMs.str(), r.connectMs.str(), r.tlsMs.str(), r.ttfbMs.str(), r.totalMs.str(),
            r.status?.toString().orEmpty(), r.bytes.toString(), s.network, s.note,
        ).joinToString(",") { quote(it) }
    }

    fun fromCsv(line: String): Sample? {
        val c = splitCsv(line)
        if (c.size < 15) return null
        val epoch = c[1].toLongOrNull() ?: return null
        return Sample(
            epochMs = epoch,
            type = c[2],
            label = c[3],
            url = c[4],
            result = ProbeResult(
                ip = c[5].ifEmpty { null },
                dnsMs = c[6].toLongOrNull(),
                connectMs = c[7].toLongOrNull(),
                tlsMs = c[8].toLongOrNull(),
                ttfbMs = c[9].toLongOrNull(),
                totalMs = c[10].toLongOrNull(),
                status = c[11].toIntOrNull(),
                bytes = c[12].toLongOrNull() ?: 0,
                error = if (c[2] == "probe") c[14].ifEmpty { null } else null,
            ),
            network = c[13],
            note = c[14],
        )
    }

    private fun Long?.str() = this?.toString().orEmpty()

    private fun quote(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + s.replace("\"", "\"\"").replace("\r", " ").replace("\n", " ") + "\""
        } else s

    fun splitCsv(line: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                inQuotes && ch == '"' && i + 1 < line.length && line[i + 1] == '"' -> { cur.append('"'); i++ }
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> { out.add(cur.toString()); cur.clear() }
                else -> cur.append(ch)
            }
            i++
        }
        out.add(cur.toString())
        return out
    }
}
