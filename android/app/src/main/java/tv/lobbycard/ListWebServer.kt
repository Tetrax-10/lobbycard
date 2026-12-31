package tv.lobbycard

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Collections

/** LAN list manager. Each provider menu has its own short-lived QR address. */
internal class ListWebServer(private val app: Context, val port: Int) {
    private var socket: ServerSocket? = null
    private var worker: Thread? = null
    @Volatile private var running = false
    @Volatile var phone: PhoneLists? = null
        set(value) {
            field?.close()
            field = value
        }

    fun start(): Boolean {
        if (running) return true
        val server = try { ServerSocket(port) } catch (_: IOException) { return false }
        socket = server
        running = true
        worker = Thread({
            while (running) {
                val client = try { server.accept() } catch (_: IOException) { break }
                try {
                    client.use { handle(it) }
                } catch (e: Exception) {
                    Log.w("Lobbycard", "List web request failed: ${e.javaClass.simpleName}")
                }
            }
        }, "LobbycardListWeb").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun stop() {
        running = false
        phone = null
        runCatching { socket?.close() }
        socket = null
        worker?.interrupt()
        worker = null
    }

    private fun readLine(input: InputStream): String? {
        val bytes = ArrayList<Byte>()
        while (true) {
            val value = try { input.read() } catch (_: IOException) { return null }
            if (value < 0) return if (bytes.isEmpty()) null else String(bytes.toByteArray(), Charsets.UTF_8)
            if (value == '\n'.code) {
                if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.removeAt(bytes.lastIndex)
                return String(bytes.toByteArray(), Charsets.UTF_8)
            }
            bytes.add(value.toByte())
            if (bytes.size > 16 * 1024) return null
        }
    }

    private fun decode(value: String): String = runCatching {
        URLDecoder.decode(value, "UTF-8")
    }.getOrDefault(value)

    private fun parseForm(body: String): Map<String, String> =
        body.split('&').mapNotNull { pair ->
            if (pair.isEmpty()) return@mapNotNull null
            val key = decode(pair.substringBefore('='))
            val value = decode(pair.substringAfter('=', ""))
            key to value
        }.toMap()

    private fun respond(client: Socket, status: String, type: String, body: String,
                        extra: String = "") {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            append("Content-Type: ").append(type).append("\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("X-Frame-Options: DENY\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n")
            if (extra.isNotEmpty()) append(extra).append("\r\n")
            append("\r\n")
        }
        client.getOutputStream().apply {
            write(headers.toByteArray(Charsets.UTF_8))
            write(bytes)
            flush()
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = 8000
        val input = BufferedInputStream(client.getInputStream())
        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 2) return
        val method = parts[0].uppercase()
        val target = parts[1]
        val path = target.substringBefore('?')
        var contentLength = 0
        var phoneRequest = false
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val index = line.indexOf(':')
            if (line.equals("X-Lobbycard: lists", ignoreCase = true)) phoneRequest = true
            if (index > 0 && line.substring(0, index).trim().equals("content-length", true)) {
                contentLength = line.substring(index + 1).trim().toIntOrNull() ?: 0
            }
        }
        var body = ""
        if (contentLength in 1..64 * 1024) {
            val bytes = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val count = input.read(bytes, read, contentLength - read)
                if (count < 0) break
                read += count
            }
            if (read != contentLength) return
            body = String(bytes, 0, read, Charsets.UTF_8)
        }
        if (path.startsWith("/lists/")) {
            val session = phone?.takeIf { it.matches(path) }
            val jsonType = "application/json; charset=utf-8"
            if (session == null) {
                respond(client, "410 Gone", "text/plain; charset=utf-8", "Scan the current QR code on your TV.")
            } else if (method == "GET") {
                val html = app.assets.open("lists.html").bufferedReader().use { it.readText() }
                respond(client, "200 OK", "text/html; charset=utf-8", html,
                    "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'")
            } else if (method == "POST" && phoneRequest && body.isNotEmpty()) {
                val result = runCatching { session.post(app, parseForm(body)) }
                result.fold(
                    { respond(client, "200 OK", jsonType, it.toString()) },
                    { error ->
                        val cause = if (error is java.util.concurrent.ExecutionException) error.cause else error
                        val message = (cause as? SourceError)?.message ?: "Couldn’t load lists. Check your TV connection and account."
                        respond(client, "400 Bad Request", jsonType, JSONObject().put("error", message).toString())
                    }
                )
            } else respond(client, "403 Forbidden", "text/plain", "Open the QR link on your phone.")
            return
        }
        respond(client, "404 Not Found", "text/plain; charset=utf-8", "Scan the current QR code on your TV.")
    }

    companion object {
        private var instance: ListWebServer? = null

        fun openPhone(session: PhoneLists): String? {
            val server = instance ?: return null
            val host = localIpv4() ?: return null
            server.phone = session
            return "http://$host:${server.port}${session.path}"
        }

        fun closePhone(session: PhoneLists) {
            session.close()
            if (instance?.phone === session) instance?.phone = null
        }

        fun start(context: Context) {
            synchronized(this) {
                if (instance != null) return
                val app = context.applicationContext
                for (port in listOf(8765, 8766, 8767, 8768, 8770)) {
                    val candidate = ListWebServer(app, port)
                    if (candidate.start()) {
                        instance = candidate
                        return
                    }
                }
            }
        }

        fun stop() {
            synchronized(this) {
                instance?.stop()
                instance = null
            }
        }

        private fun localIpv4(): String? {
            val found = mutableListOf<Pair<String, String>>()
            try {
                for (nif in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    if (!nif.isUp || nif.isLoopback) continue
                    for (address in Collections.list(nif.inetAddresses)) {
                        if (address is Inet4Address && !address.isLoopbackAddress &&
                            address.isSiteLocalAddress) {
                            address.hostAddress?.let { found.add((nif.name ?: "") to it) }
                        }
                    }
                }
            } catch (_: Exception) { }
            return (found.firstOrNull { it.first.startsWith("wlan") } ?: found.firstOrNull())?.second
        }
    }
}
