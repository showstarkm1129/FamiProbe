package app.famiprobe

import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class ProbeResult(
    val ip: String? = null,
    val dnsMs: Long? = null,
    val connectMs: Long? = null,
    val tlsMs: Long? = null,
    /** リクエスト送信からレスポンス先頭1バイトまで。サーバー側の処理待ちが一番出やすい値 */
    val ttfbMs: Long? = null,
    val totalMs: Long? = null,
    val status: Int? = null,
    val bytes: Long = 0,
    val error: String? = null,
)

/**
 * 1回ぶんの GET を、名前解決・TCP接続・TLS・最初の1バイト・全体 に分けて測る。
 * 接続を使い回すと接続時間が見えなくなるので、毎回ソケットを張り直す
 */
object Prober {
    private const val MAX_BODY = 512 * 1024
    private const val USER_AGENT = "FamiProbe/0.1 (personal latency study)"

    fun probe(url: String, timeoutMs: Int): ProbeResult {
        val uri = runCatching { URI(url) }.getOrElse { return ProbeResult(error = "bad url") }
        val host = uri.host ?: return ProbeResult(error = "bad url")
        val https = uri.scheme.equals("https", ignoreCase = true)
        val port = if (uri.port > 0) uri.port else if (https) 443 else 80
        val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
        val hostHeader = if (uri.port > 0) "$host:$port" else host

        val t0 = System.nanoTime()
        var r = ProbeResult()
        var socket: Socket? = null
        try {
            val addr = InetAddress.getAllByName(host).first()
            val tDns = System.nanoTime()
            r = r.copy(ip = addr.hostAddress, dnsMs = ms(t0, tDns))

            val raw = Socket()
            socket = raw
            raw.soTimeout = timeoutMs
            raw.connect(InetSocketAddress(addr, port), timeoutMs)
            val tConn = System.nanoTime()
            r = r.copy(connectMs = ms(tDns, tConn))

            var tTls = tConn
            if (https) {
                val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(raw, host, port, true) as SSLSocket
                socket = ssl
                // 証明書のホスト名検証をハンドシェイク内でやらせる（失敗すれば例外になる）
                ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                ssl.startHandshake()
                tTls = System.nanoTime()
                r = r.copy(tlsMs = ms(tConn, tTls))
            }

            val request = "GET $path HTTP/1.1\r\n" +
                "Host: $hostHeader\r\n" +
                "User-Agent: $USER_AGENT\r\n" +
                "Accept: */*\r\n" +
                "Accept-Encoding: identity\r\n" +
                "Connection: close\r\n\r\n"
            socket.getOutputStream().apply { write(request.toByteArray()); flush() }

            val input = BufferedInputStream(socket.getInputStream())
            val first = input.read()
            val tFirst = System.nanoTime()
            if (first < 0) return r.copy(ttfbMs = ms(tTls, tFirst), error = "empty response")
            r = r.copy(ttfbMs = ms(tTls, tFirst))

            val head = readHead(first, input)
            val status = head.lineSequence().firstOrNull()
                ?.split(' ')?.getOrNull(1)?.toIntOrNull()
            val contentLength = Regex("(?im)^content-length:\\s*(\\d+)").find(head)
                ?.groupValues?.get(1)?.toLongOrNull()
            val bodyBytes = readBody(input, contentLength)
            val tEnd = System.nanoTime()
            return r.copy(status = status, bytes = head.length + bodyBytes, totalMs = ms(t0, tEnd))
        } catch (e: Exception) {
            return r.copy(totalMs = ms(t0, System.nanoTime()), error = describe(e))
        } finally {
            runCatching { socket?.close() }
        }
    }

    /** ステータス行とヘッダー（空行まで）を読む */
    private fun readHead(first: Int, input: InputStream): String {
        val sb = StringBuilder().append(first.toChar())
        while (sb.length < 64 * 1024) {
            val c = input.read()
            if (c < 0) break
            sb.append(c.toChar())
            if (sb.endsWith("\r\n\r\n")) break
        }
        return sb.toString()
    }

    /**
     * 本文は捨てながら読む。Content-Length があればその分、無ければ切断か上限まで。
     * ヘッダーまで届いていれば本文途中のタイムアウトはエラーにしない
     */
    private fun readBody(input: InputStream, contentLength: Long?): Long {
        val limit = contentLength?.coerceAtMost(MAX_BODY.toLong()) ?: MAX_BODY.toLong()
        val buf = ByteArray(8192)
        var total = 0L
        try {
            while (total < limit) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), limit - total).toInt())
                if (n < 0) break
                total += n
            }
        } catch (_: SocketTimeoutException) {
        }
        return total
    }

    private fun describe(e: Exception): String {
        val name = e::class.java.simpleName
        return (e.message?.let { "$name: $it" } ?: name).take(160)
    }

    private fun ms(from: Long, to: Long) = (to - from) / 1_000_000
}
