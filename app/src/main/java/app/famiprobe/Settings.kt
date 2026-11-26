package app.famiprobe

import android.content.Context

/** 計測対象。label は CSV やグラフの凡例に出す短い名前 */
data class Target(val label: String, val url: String)

data class Settings(
    /** 1行に「ラベル URL」。# で始まる行は無視 */
    val targetsText: String = DEFAULT_TARGETS,
    /** 計測する時間帯 [startHour, endHour) */
    val startHour: Int = 7,
    val endHour: Int = 23,
    /** 時間帯内の計測間隔（秒）。配布直後の山を細かく取るため短めで一定 */
    val windowIntervalSec: Int = 15,
    /** 時間帯外の計測間隔（秒）。比較用のベースラインとして薄く取る */
    val idleIntervalSec: Int = 600,
    val timeoutSec: Int = 15,
) {
    val targets: List<Target>
        get() = parseTargets(targetsText)

    companion object {
        // ファミペイ（ファミリーマートアプリ 6.7.0）の APK に含まれる URL から選んだもの
        const val DEFAULT_TARGETS = """# 1行に「ラベル URL」。control は比較の基準なので消さない
control https://www.google.com/generate_204
# お試しクーポン一覧の WebView。CDN を素通りしてアプリサーバーまで届く（未ログインなので 302）
trial https://famipay.family.co.jp/webview/trial_couponlist.html
# アプリの API（GraphQL）。未ログインの GET なので 400
graphql https://naepsp.famipay.family.co.jp/graphql
# 決済系 API。404
wallet https://famipay-api.walletstation.net/
# 公式サイト（CDN キャッシュ）。比較用
family https://www.family.co.jp/"""

        fun parseTargets(text: String): List<Target> =
            text.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .mapNotNull { line ->
                    val parts = line.split(Regex("\\s+"), limit = 2)
                    when {
                        parts.size == 2 -> Target(parts[0], normalizeUrl(parts[1]))
                        // URL だけ書かれていたらホスト名をラベルにする
                        parts.size == 1 -> normalizeUrl(parts[0]).let { Target(hostOf(it), it) }
                        else -> null
                    }
                }

        /** ホスト名だけ書かれても https://host/ として扱う */
        fun normalizeUrl(s: String): String =
            if (s.contains("://")) s else "https://$s/"

        private fun hostOf(url: String): String =
            runCatching { java.net.URI(url).host }.getOrNull() ?: url
    }
}

object SettingsStore {
    private const val NAME = "settings"

    fun load(context: Context): Settings {
        val p = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        val d = Settings()
        return Settings(
            targetsText = p.getString("targets", d.targetsText) ?: d.targetsText,
            startHour = p.getInt("startHour", d.startHour),
            endHour = p.getInt("endHour", d.endHour),
            windowIntervalSec = p.getInt("windowIntervalSec", d.windowIntervalSec),
            idleIntervalSec = p.getInt("idleIntervalSec", d.idleIntervalSec),
            timeoutSec = p.getInt("timeoutSec", d.timeoutSec),
        )
    }

    fun save(context: Context, s: Settings) {
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString("targets", s.targetsText)
            .putInt("startHour", s.startHour)
            .putInt("endHour", s.endHour)
            .putInt("windowIntervalSec", s.windowIntervalSec)
            .putInt("idleIntervalSec", s.idleIntervalSec)
            .putInt("timeoutSec", s.timeoutSec)
            .apply()
    }
}
