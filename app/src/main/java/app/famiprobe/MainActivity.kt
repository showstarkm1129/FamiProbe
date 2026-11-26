package app.famiprobe

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startProbe() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val dark = isSystemInDarkTheme()
            val ctx = LocalContext.current
            MaterialTheme(colorScheme = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)) {
                Surface(Modifier.fillMaxSize()) {
                    Screen(onStart = ::requestStart)
                }
            }
        }
    }

    private fun requestStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            // 通知が無いとフォアグラウンドサービスが見えないだけで計測自体はできるので、拒否されても開始する
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startProbe()
        }
    }

    private fun startProbe() {
        startForegroundService(ProbeService.intent(this, ProbeService.ACTION_START))
    }
}

private val clock = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

@Composable
private fun Screen(onStart: () -> Unit) {
    val context = LocalContext.current
    val status by ProbeService.status.collectAsState()
    var settings by remember { mutableStateOf(SettingsStore.load(context)) }

    Column(
        Modifier
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("FamiProbe", style = MaterialTheme.typography.headlineSmall)
        Text(
            "ファミペイのサーバー応答時間を記録し、お試しクーポン配布時の負荷の山が見えるか調べます。",
            style = MaterialTheme.typography.bodyMedium,
        )

        StatusCard(status, onStart)
        MarkCard()
        ChartCard(settings)
        SettingsCard(settings) { settings = it; SettingsStore.save(context, it) }
        FilesCard()
        BatteryCard()
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun StatusCard(status: ProbeStatus, onStart: () -> Unit) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (status.running) "● 計測中" else "○ 停止中", style = MaterialTheme.typography.titleMedium)
            status.lastRunMs?.let { Text("最終計測 ${clock.format(Instant.ofEpochMilli(it))}") }
            status.nextRunMs?.let { Text("次回 ${clock.format(Instant.ofEpochMilli(it))}") }
            status.last.forEach { s ->
                val r = s.result
                val line = if (r.error != null && r.ttfbMs == null) {
                    "${s.label}: ${r.error}"
                } else {
                    "${s.label}: ${r.status ?: "-"}  dns ${r.dnsMs ?: "-"} / tcp ${r.connectMs ?: "-"} / " +
                        "tls ${r.tlsMs ?: "-"} / ttfb ${r.ttfbMs ?: "-"} / 全体 ${r.totalMs ?: "-"} ms" +
                        (r.error?.let { "  ($it)" } ?: "")
                }
                Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onStart, enabled = !status.running) { Text("開始") }
                OutlinedButton(
                    onClick = { context.startService(ProbeService.intent(context, ProbeService.ACTION_STOP)) },
                    enabled = status.running,
                ) { Text("停止") }
            }
        }
    }
}

@Composable
private fun MarkCard() {
    val context = LocalContext.current
    val status by ProbeService.status.collectAsState()
    var memo by remember { mutableStateOf("") }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("更新を確認したら印を付ける", style = MaterialTheme.typography.titleMedium)
            Text(
                "ファミペイでお試しクーポンの更新を見つけた瞬間に押してください（通知のボタンからも押せます）。" +
                    "実際の配布時刻がわかっていればメモに書いてください（例: 配布11:00 気付いたのは11:04）。",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = memo,
                onValueChange = { memo = it },
                label = { Text("メモ（任意）") },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { ProbeService.mark(context, memo); memo = "" }) { Text("今、更新を確認した") }
            status.lastMarkMs?.let { Text("最後の印 ${clock.format(Instant.ofEpochMilli(it))}") }
        }
    }
}

internal enum class Metric(val label: String) { TTFB("TTFB"), TOTAL("全体"), CONNECT("TCP+TLS") }

@Composable
private fun ChartCard(settings: Settings) {
    val context = LocalContext.current
    var day by remember { mutableStateOf(LocalDate.now()) }
    var samples by remember { mutableStateOf(emptyList<Sample>()) }
    var metric by remember { mutableStateOf(Metric.TTFB) }
    var spanMin by remember { mutableStateOf(0) } // 0 は時間帯全体
    var position by remember { mutableStateOf(1f) }

    LaunchedEffect(day) {
        samples = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ProbeLog.read(context, day) }
        if (day == LocalDate.now()) {
            ProbeLog.appended.collect { new -> samples = samples + new }
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { day = day.minusDays(1) }) { Text("◀") }
                Text(day.format(DateTimeFormatter.ofPattern("M/d (E)")), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { day = day.plusDays(1) }) { Text("▶") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Metric.entries.forEach { m ->
                    FilterChip(selected = metric == m, onClick = { metric = m }, label = { Text(m.label) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "全体", 120 to "2時間", 30 to "30分").forEach { (v, l) ->
                    FilterChip(selected = spanMin == v, onClick = { spanMin = v }, label = { Text(l) })
                }
            }
            val zone = ZoneId.systemDefault()
            val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val fullFrom = dayStart + settings.startHour * 3_600_000L
            val fullTo = dayStart + settings.endHour * 3_600_000L
            val (from, to) = if (spanMin == 0) {
                fullFrom to fullTo
            } else {
                val span = spanMin * 60_000L
                val start = fullFrom + ((fullTo - fullFrom - span) * position).toLong()
                start to start + span
            }
            LatencyChart(samples, metric, from, to, Modifier.fillMaxWidth().height(280.dp))
            if (spanMin != 0) {
                Slider(value = position, onValueChange = { position = it })
            }
            val probes = samples.count { it.type == "probe" }
            val marks = samples.count { it.type == "mark" }
            Text("計測 $probes 件 / 印 $marks 件。縦の赤線が印、上端の × は失敗。縦軸は対数。", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SettingsCard(settings: Settings, onSave: (Settings) -> Unit) {
    var targets by remember(settings) { mutableStateOf(settings.targetsText) }
    var start by remember(settings) { mutableStateOf(settings.startHour.toString()) }
    var end by remember(settings) { mutableStateOf(settings.endHour.toString()) }
    var window by remember(settings) { mutableStateOf(settings.windowIntervalSec.toString()) }
    var idle by remember(settings) { mutableStateOf(settings.idleIntervalSec.toString()) }
    var timeout by remember(settings) { mutableStateOf(settings.timeoutSec.toString()) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("設定（次の計測から反映）", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = targets,
                onValueChange = { targets = it },
                label = { Text("計測対象") },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
                minLines = 4,
            )
            Text(
                "認識: " + Settings.parseTargets(targets).joinToString { it.label },
                style = MaterialTheme.typography.bodySmall,
            )
            HostImportButton(targets) { lines -> targets = targets.trimEnd() + "\n" + lines.joinToString("\n") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("開始時", start, Modifier.weight(1f)) { start = it }
                NumberField("終了時", end, Modifier.weight(1f)) { end = it }
                NumberField("タイムアウト秒", timeout, Modifier.weight(1f)) { timeout = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("時間帯内 秒", window, Modifier.weight(1f)) { window = it }
                NumberField("時間外 秒", idle, Modifier.weight(1f)) { idle = it }
            }
            Button(onClick = {
                val d = Settings()
                onSave(
                    Settings(
                        targetsText = targets,
                        startHour = start.toIntOrNull()?.coerceIn(0, 23) ?: d.startHour,
                        endHour = end.toIntOrNull()?.coerceIn(1, 24) ?: d.endHour,
                        windowIntervalSec = window.toIntOrNull()?.coerceAtLeast(5) ?: d.windowIntervalSec,
                        idleIntervalSec = idle.toIntOrNull()?.coerceAtLeast(5) ?: d.idleIntervalSec,
                        timeoutSec = timeout.toIntOrNull()?.coerceIn(1, 60) ?: d.timeoutSec,
                    ),
                )
            }) { Text("保存") }
        }
    }
}

/** PCAPdroid でエクスポートした接続一覧を読み、ホスト名を選んで計測対象に足す */
@Composable
private fun HostImportButton(currentTargets: String, onAdd: (List<String>) -> Unit) {
    val context = LocalContext.current
    var candidates by remember { mutableStateOf<List<HostCandidate>?>(null) }
    var checked by remember { mutableStateOf(emptySet<String>()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
        }.getOrNull().orEmpty()
        val existing = Settings.parseTargets(currentTargets)
            .mapNotNull { runCatching { java.net.URI(it.url).host }.getOrNull() }.toSet()
        val found = HostImport.extract(text, existing)
        candidates = found
        checked = found.filter { it.suggested }.map { it.host }.toSet()
    }

    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("PCAPdroid のエクスポートから追加") }

    candidates?.let { list ->
        AlertDialog(
            onDismissRequest = { candidates = null },
            title = { Text("計測対象に追加するホスト") },
            text = {
                if (list.isEmpty()) {
                    Text("ホスト名が見つかりませんでした。PCAPdroid の接続一覧を CSV でエクスポートしたファイルを選んでください。")
                } else {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        Text("ファミマ系と思われるものに最初からチェックを入れています。広告・解析系は除外済みです。", style = MaterialTheme.typography.bodySmall)
                        list.forEach { c ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = c.host in checked,
                                    onCheckedChange = { on -> checked = if (on) checked + c.host else checked - c.host },
                                )
                                Text("${c.host}  (${c.count})", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onAdd(list.filter { it.host in checked }.map { "${HostImport.labelFor(it.host)} https://${it.host}/" })
                    candidates = null
                }) { Text("追加（保存を押して確定）") }
            },
            dismissButton = { TextButton(onClick = { candidates = null }) { Text("やめる") } },
        )
    }
}

@Composable
private fun NumberField(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { v -> onChange(v.filter { it.isDigit() }) },
        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = modifier,
    )
}

@Composable
private fun FilesCard() {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("記録ファイル", style = MaterialTheme.typography.titleMedium)
            Text(
                ProbeLog.dir(context).absolutePath,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
            Button(onClick = {
                val uris = ProbeLog.availableDays(context).map {
                    FileProvider.getUriForFile(context, "${context.packageName}.files", ProbeLog.fileFor(context, it))
                }
                if (uris.isEmpty()) return@Button
                val send = Intent(Intent.ACTION_SEND_MULTIPLE)
                    .setType("text/csv")
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(send, "CSV を共有"))
            }) { Text("全CSVを共有") }
        }
    }
}

@SuppressLint("BatteryLife")
@Composable
private fun BatteryCard() {
    val context = LocalContext.current
    val pm = context.getSystemService(PowerManager::class.java)
    val ignoring = pm.isIgnoringBatteryOptimizations(context.packageName)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("電池の最適化", style = MaterialTheme.typography.titleMedium)
            Text(
                if (ignoring) "除外済み。長時間止められにくくなっています。"
                else "未除外。Galaxy は放置したアプリを止めやすいので除外を推奨します。" +
                    "あわせて 設定 > バッテリー > バックグラウンドでの使用の制限 で「スリープしないアプリ」に追加してください。",
                style = MaterialTheme.typography.bodySmall,
            )
            if (!ignoring) {
                Button(onClick = {
                    context.startActivity(
                        Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            .setData(Uri.parse("package:${context.packageName}")),
                    )
                }) { Text("除外を申請") }
            }
        }
    }
}
