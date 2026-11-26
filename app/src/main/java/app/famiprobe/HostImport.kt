package app.famiprobe

/** PCAPdroid の接続一覧のエクスポート（CSV など）から、計測対象の候補になるホスト名を拾う */
data class HostCandidate(val host: String, val count: Int, val suggested: Boolean)

object HostImport {
    private val hostPattern = Regex("""(?i)\b(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,}\b""")

    // パッケージ名（jp.co.family.familymart_app など）やファイル名を拾わないよう、末尾は実在の TLD に絞る
    private val tlds = setOf(
        "com", "net", "org", "jp", "io", "co", "app", "dev", "cloud", "info", "biz", "me", "tv", "ai", "ly", "link",
    )

    // 広告・解析・SDK 系。サーバーの負荷とは関係ないので候補から外す
    private val noise = listOf(
        "google-analytics", "googletagmanager", "doubleclick", "googlesyndication", "googleadservices",
        "app-measurement", "crashlytics", "firebaseinstallations", "firebaselogging", "gstatic",
        "adjust", "appsflyer", "facebook", "fbcdn", "branch.io", "braze", "repro.io", "karte.io",
        "amplitude", "mixpanel", "sentry", "newrelic", "datadog", "onesignal", "adbrix", "criteo",
        "android.com", "googleapis.com", "gvt1.com", "gvt2.com", "1e100.net", "play.google",
    )

    private val fami = listOf("famima", "family", "famipay", "fmdigital", "fami")

    fun extract(text: String, alreadyTargeted: Set<String> = emptySet()): List<HostCandidate> {
        val counts = hostPattern.findAll(text)
            .map { it.value.lowercase().trimEnd('.') }
            .filter { it.substringAfterLast('.') in tlds }
            .filter { it.count { c -> c == '.' } >= 1 }
            .filter { h -> noise.none { h.contains(it) } }
            .filter { it !in alreadyTargeted }
            .groupingBy { it }
            .eachCount()
        return counts
            .map { (h, n) -> HostCandidate(h, n, fami.any { h.contains(it) }) }
            .sortedWith(compareByDescending<HostCandidate> { it.suggested }.thenByDescending { it.count })
    }

    /** グラフの凡例に収まる短いラベル。api.famipay.jp → api.famipay */
    fun labelFor(host: String): String {
        val parts = host.split('.').toMutableList()
        if (parts.size > 1) parts.removeAt(parts.lastIndex)
        if (parts.size > 1 && parts.last() in setOf("co", "ne", "or", "com")) parts.removeAt(parts.lastIndex)
        if (parts.size > 1 && parts.first() == "www") parts.removeAt(0)
        return parts.joinToString(".")
    }
}
