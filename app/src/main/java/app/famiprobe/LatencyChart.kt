package app.famiprobe

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import kotlin.math.ln
import kotlin.math.max

private val seriesColors = listOf(
    Color(0xFF1E88E5), Color(0xFF43A047), Color(0xFFFB8C00), Color(0xFF8E24AA),
    Color(0xFF00ACC1), Color(0xFF6D4C41), Color(0xFFD81B60), Color(0xFF546E7A),
)
private val markColor = Color(0xFFE53935)

/** 対象ごとの応答時間の折れ線。縦軸は対数（10ms〜）、上端の × は失敗、赤の縦線は「更新を確認した」印 */
@Composable
internal fun LatencyChart(samples: List<Sample>, metric: Metric, fromMs: Long, toMs: Long, modifier: Modifier) {
    val value: (ProbeResult) -> Long? = when (metric) {
        Metric.TOTAL -> { r -> r.totalMs }
        Metric.CONNECT -> { r -> r.connectMs?.let { it + (r.tlsMs ?: 0) } }
        Metric.TTFB -> { r -> r.ttfbMs }
    }
    val inRange = samples.filter { it.epochMs in fromMs..toMs }
    val probes = inRange.filter { it.type == "probe" }
    val labels = probes.map { it.label }.distinct()
    val marks = inRange.filter { it.type == "mark" }
    val maxV = max(1000L, probes.mapNotNull { value(it.result) }.maxOrNull() ?: 0L)
    val axisColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridColor = MaterialTheme.colorScheme.outlineVariant

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(modifier) {
            val left = 44.dp.toPx()
            val bottom = size.height - 18.dp.toPx()
            val top = 10.dp.toPx()
            val w = size.width - left
            val minLog = ln(10.0)
            val maxLog = ln(maxV.toDouble() * 1.2)
            fun x(t: Long) = left + w * (t - fromMs).toFloat() / (toMs - fromMs).coerceAtLeast(1)
            fun y(v: Long) = (bottom - (bottom - top) * ((ln(v.coerceAtLeast(10).toDouble()) - minLog) / (maxLog - minLog))).toFloat()

            val textPaint = Paint().apply {
                color = axisColor.toArgb()
                textSize = 10.dp.toPx()
                isAntiAlias = true
            }

            // 縦軸の目盛り
            listOf(10L, 30L, 100L, 300L, 1000L, 3000L, 10000L, 30000L).filter { it <= maxV * 1.2 }.forEach { v ->
                val yy = y(v)
                drawLine(gridColor, Offset(left, yy), Offset(size.width, yy), 1f)
                val label = if (v >= 1000) "${v / 1000}s" else "${v}ms"
                drawContext.canvas.nativeCanvas.drawText(label, 0f, yy + 4.dp.toPx(), textPaint)
            }

            // 横軸: :00 は実線、:30 は破線。範囲が狭いときは5分ごとも
            val span = toMs - fromMs
            val step = when {
                span <= 40 * 60_000L -> 5 * 60_000L
                else -> 30 * 60_000L
            }
            var t = (fromMs / step) * step
            val zone = ZoneId.systemDefault()
            val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
            while (t <= toMs) {
                if (t >= fromMs) {
                    val zt = Instant.ofEpochMilli(t).atZone(zone)
                    val xx = x(t)
                    val major = zt.minute == 0 || zt.minute == 30
                    drawLine(
                        gridColor, Offset(xx, top), Offset(xx, bottom),
                        strokeWidth = if (major) 1.5f else 1f,
                        pathEffect = if (zt.minute == 0) null else dash,
                    )
                    val showLabel = if (span > 4 * 3_600_000L) zt.minute == 0 && zt.hour % 2 == 0 else true
                    if (showLabel) {
                        drawContext.canvas.nativeCanvas.drawText(
                            "%d:%02d".format(zt.hour, zt.minute), xx - 12.dp.toPx(), size.height - 4.dp.toPx(), textPaint,
                        )
                    }
                }
                t += step
            }

            labels.forEachIndexed { i, label ->
                val color = seriesColors[i % seriesColors.size]
                val points = probes.filter { it.label == label }.sortedBy { it.epochMs }
                val path = Path()
                var started = false
                points.forEach { s ->
                    val v = value(s.result)
                    if (v == null || s.result.error != null && s.result.status == null) {
                        // 失敗は上端に × を打ち、線は切る
                        val xx = x(s.epochMs)
                        val r = 3.dp.toPx()
                        drawLine(color, Offset(xx - r, top - r + 4), Offset(xx + r, top + r + 4), 2f)
                        drawLine(color, Offset(xx - r, top + r + 4), Offset(xx + r, top - r + 4), 2f)
                        started = false
                    } else {
                        val p = Offset(x(s.epochMs), y(v))
                        if (started) path.lineTo(p.x, p.y) else path.moveTo(p.x, p.y)
                        started = true
                        drawCircle(color, 1.8.dp.toPx(), p)
                    }
                }
                drawPath(path, color, style = Stroke(width = 1.5.dp.toPx()))
            }

            marks.forEach { m ->
                val xx = x(m.epochMs)
                drawLine(markColor, Offset(xx, top), Offset(xx, bottom), 2.dp.toPx())
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            labels.forEachIndexed { i, label ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.size(10.dp).background(seriesColors[i % seriesColors.size]))
                    Spacer(Modifier.width(4.dp))
                    Text(label, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
