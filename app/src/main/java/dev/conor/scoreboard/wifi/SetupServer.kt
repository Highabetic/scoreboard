package dev.conor.scoreboard.wifi

import android.os.SystemClock
import android.util.Log
import dev.conor.scoreboard.TeamFeed
import dev.conor.scoreboard.wifi.WifiText.html
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

// The little web page someone sees on their own phone while setting up Wi-Fi.
// Only runs while the QR codes are on screen.
class SetupServer(
    private val networks: () -> List<WifiText.Network>,
    private val message: String?, // what went wrong last time, if anything
    private val onChosen: (ssid: String, password: String) -> Unit,
) {
    @Volatile var lastRequestAt = 0L
        private set

    private val socket = ServerSocket(PORT)

    fun start() {
        thread(name = "wifi-setup-page", isDaemon = true) {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (e: IOException) { break }
                thread(isDaemon = true) {
                    try {
                        client.use { handle(it) }
                    } catch (e: Exception) {
                        Log.w(TeamFeed.TAG, "setup page request failed: ${e.javaClass.simpleName}")
                    }
                }
            }
        }
    }

    fun stop() = socket.close()

    private fun handle(client: Socket) {
        Log.i(TeamFeed.TAG, "setup page: a phone connected")
        client.soTimeout = 10_000
        val input = client.getInputStream().buffered()
        val request = readLine(input) ?: return
        var length = 0
        while (true) {
            val line = readLine(input) ?: return
            if (line.isEmpty()) break
            if (line.startsWith("content-length:", ignoreCase = true)) {
                length = line.substringAfter(":").trim().toIntOrNull() ?: 0
            }
        }
        lastRequestAt = SystemClock.elapsedRealtime()
        Log.i(TeamFeed.TAG, "setup page: ${request.take(40)}")

        if (!request.startsWith("POST /connect ")) {
            send(client, formPage(message))
            return
        }
        if (length !in 1..4096) return
        val bytes = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(bytes, read, length - read)
            if (n < 0) return
            read += n
        }
        val form = WifiText.parseForm(String(bytes, Charsets.UTF_8))
        val ssid = form["other"]?.trim().orEmpty().ifEmpty { form["ssid"].orEmpty() }
        val password = form["password"].orEmpty()
        val needsPassword = networks().find { it.ssid == ssid }?.security != WifiText.Security.OPEN
        when {
            ssid.isEmpty() -> send(client, formPage("Pick your Wi-Fi first."))
            password.isNotEmpty() && !WifiText.passwordLooksValid(password) ->
                send(client, formPage("Wi-Fi passwords are at least 8 characters. Try again."))
            needsPassword && password.isEmpty() && form["other"].isNullOrBlank() ->
                send(client, formPage("That Wi-Fi needs a password."))
            else -> {
                send(client, page("<h1>Connecting…</h1><p>The scoreboard is trying <b>${html(ssid)}</b>. " +
                    "Look at the scoreboard: the scores come back in about a minute.</p>" +
                    "<p>If the QR codes come back instead, the password was probably wrong. Scan them and try again.</p>"))
                onChosen(ssid, password)
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
        return null
    }

    private fun send(client: Socket, body: String) {
        val bytes = body.toByteArray()
        client.getOutputStream().apply {
            write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n" +
                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray())
            write(bytes)
            flush()
        }
    }

    private fun formPage(error: String?): String {
        val list = networks().joinToString("") {
            "<label class=net><input type=radio name=ssid value=\"${html(it.ssid)}\"> ${html(it.ssid)}</label>"
        }
        return page("<h1>Scoreboard Wi-Fi</h1>" +
            (error?.let { "<p class=error>${html(it)}</p>" } ?: "") +
            "<form method=post action=/connect autocomplete=off><p>Pick your home Wi-Fi:</p>$list" +
            "<label>Not in the list? Type its name:<input type=text name=other autocapitalize=none autocorrect=off></label>" +
            "<label>Wi-Fi password:<input type=password name=password id=pw autocapitalize=none autocorrect=off></label>" +
            "<label class=net><input type=checkbox onclick=\"pw.type=checked?'text':'password'\"> Show what I'm typing</label>" +
            "<button>Connect</button></form>")
    }

    private fun page(content: String) = "<!DOCTYPE html><html><head><meta charset=utf-8>" +
        "<meta name=viewport content='width=device-width,initial-scale=1'><title>Scoreboard Wi-Fi</title><style>" +
        "body{font:20px sans-serif;background:#111;color:#fff;max-width:480px;margin:0 auto;padding:20px}" +
        "label{display:block;margin:18px 0}.net{background:#262626;border-radius:10px;padding:16px;margin:8px 0}" +
        "input[type=text],input[type=password]{width:100%;box-sizing:border-box;font-size:20px;padding:14px;margin-top:8px;border-radius:10px;border:0}" +
        "input[type=radio],input[type=checkbox]{transform:scale(1.5);margin-right:12px}" +
        "button{width:100%;font-size:24px;font-weight:bold;padding:18px;border:0;border-radius:10px;background:#f58220;color:#000}" +
        ".error{background:#7a1c1c;border-radius:10px;padding:14px}</style></head><body>$content</body></html>"

    companion object {
        const val PORT = 8080
    }
}
