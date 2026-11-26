package app.famiprobe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 画面に出す実行状態 */
data class ProbeStatus(
    val running: Boolean = false,
    val lastRunMs: Long? = null,
    val nextRunMs: Long? = null,
    val last: List<Sample> = emptyList(),
    val lastMarkMs: Long? = null,
)

/**
 * 計測を回し続けるフォアグラウンドサービス。
 * Doze 中でも通信できるのはフォアグラウンドサービスだからで、CPU は部分 WakeLock で起こしておく
 */
class ProbeService : Service() {

    companion object {
        const val ACTION_START = "app.famiprobe.START"
        const val ACTION_STOP = "app.famiprobe.STOP"
        const val ACTION_MARK = "app.famiprobe.MARK"
        const val EXTRA_MEMO = "memo"

        private const val CHANNEL_ID = "probe"
        private const val NOTIFICATION_ID = 1

        private val _status = MutableStateFlow(ProbeStatus())
        val status: StateFlow<ProbeStatus> = _status

        fun intent(context: Context, action: String) =
            Intent(context, ProbeService::class.java).setAction(action)

        /** 「更新を確認した」印を付ける。サービスが止まっていても CSV には書く */
        fun mark(context: Context, memo: String) {
            val now = System.currentTimeMillis()
            ProbeLog.append(
                context,
                listOf(Sample(now, "mark", network = networkName(context), note = memo.ifBlank { "confirmed" })),
            )
            _status.value = _status.value.copy(lastMarkMs = now)
        }

        fun networkName(context: Context): String {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "none"
            return when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                else -> "other"
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val clock = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopProbing()
                return START_NOT_STICKY
            }
            ACTION_MARK -> {
                mark(this, intent.getStringExtra(EXTRA_MEMO).orEmpty().ifBlank { "notification" })
                if (loop == null) {
                    // 通知のボタンから来たときにサービスが動いていなければ、印だけ付けて終わる
                    stopSelf()
                    return START_NOT_STICKY
                }
                updateNotification()
            }
            else -> startProbing()
        }
        // OS に落とされても再起動してもらう（intent は null で来るので startProbing に入る）
        return START_STICKY
    }

    private fun startProbing() {
        ensureChannel()
        try {
            startForeground(NOTIFICATION_ID, buildNotification("開始しました"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: Exception) {
            // OS による再起動がバックグラウンド起動制限に掛かった場合。落ちずに止まり、CSV に残す
            ProbeLog.append(this, listOf(Sample(System.currentTimeMillis(), "info", note = "restart failed: ${e::class.java.simpleName}")))
            stopSelf()
            return
        }
        if (loop != null) return

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FamiProbe:probe")
            .apply { acquire(24 * 60 * 60 * 1000L) }

        ProbeLog.append(this, listOf(Sample(System.currentTimeMillis(), "info", network = networkName(this), note = "start")))
        _status.value = _status.value.copy(running = true)

        loop = scope.launch {
            while (isActive) {
                val settings = SettingsStore.load(this@ProbeService)
                val startedAt = System.currentTimeMillis()
                val network = networkName(this@ProbeService)
                // 全対象を同時に投げて、同じ瞬間の比較にする
                val samples = settings.targets.map { t ->
                    async {
                        val r = Prober.probe(t.url, settings.timeoutSec * 1000)
                        Sample(startedAt, "probe", t.label, t.url, r, network, r.error.orEmpty())
                    }
                }.awaitAll()
                ProbeLog.append(this@ProbeService, samples)

                val next = Schedule.nextRun(System.currentTimeMillis(), settings)
                _status.value = _status.value.copy(lastRunMs = startedAt, nextRunMs = next, last = samples)
                updateNotification()
                delay((next - System.currentTimeMillis()).coerceAtLeast(1000))
            }
        }
    }

    private fun stopProbing() {
        if (loop != null) {
            ProbeLog.append(this, listOf(Sample(System.currentTimeMillis(), "info", network = networkName(this), note = "stop")))
        }
        loop?.cancel()
        loop = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        _status.value = _status.value.copy(running = false, nextRunMs = null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        loop?.cancel()
        loop = null
        wakeLock?.takeIf { it.isHeld }?.release()
        _status.value = _status.value.copy(running = false, nextRunMs = null)
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "計測中", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    private fun updateNotification() {
        val s = _status.value
        val text = buildString {
            s.last.forEach { smp ->
                val v = smp.result.ttfbMs?.let { "${it}ms" } ?: "ERR"
                append(smp.label).append(' ').append(v).append("  ")
            }
            s.nextRunMs?.let { append("\n次回 ").append(clock.format(Instant.ofEpochMilli(it))) }
            s.lastMarkMs?.let { append("  印 ").append(clock.format(Instant.ofEpochMilli(it))) }
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val mark = PendingIntent.getService(
            this, 1, intent(this, ACTION_MARK), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 2, intent(this, ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_probe)
            .setContentTitle("応答時間を計測中")
            .setContentText(text.lineSequence().first())
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null, "更新を確認した", mark).build())
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
    }
}
