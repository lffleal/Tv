/*
 * This file is part of TV Livre, based on OpenTV.
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.pairing

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking

/**
 * TV Livre: "Enviar a conta para o telemóvel" — the reverse of [PairingServer]. The TV shows a QR
 * code (`http://ip:port/?t=<token>&m=export`); the phone's TV Livre scans it, asks for the six-digit
 * code shown on the TV and fetches the account, the favourites and the settings.
 *
 * Same guards as [PairingServer]: local network only, a random port and 192-bit token, the code on
 * screen, five wrong codes and it closes, and it closes as soon as the phone has what it needs.
 */
class ExportServer(private val payload: suspend () -> String?) {

    sealed interface State {
        data object Idle : State
        data class Listening(val url: String, val code: String, val shortUrl: String) : State
        data object Sent : State
        data class Failed(val reason: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private var serverSocket: ServerSocket? = null
    private var token = ""
    private var code = ""
    private var wrong = 0
    @Volatile private var running = false

    fun start() {
        if (running) return
        val host = lanAddressForPairing()
        if (host == null) {
            _state.value = State.Failed("A TV não está ligada a nenhuma rede.")
            return
        }
        val random = SecureRandom()
        token = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        code = "%06d".format(random.nextInt(1_000_000))
        wrong = 0
        val socket = runCatching { ServerSocket(0) }.getOrElse {
            _state.value = State.Failed("Não foi possível preparar o envio nesta TV.")
            return
        }
        serverSocket = socket
        running = true
        _state.value = State.Listening(
            url = "http://$host:${socket.localPort}/?t=$token&m=export",
            code = code,
            shortUrl = "$host:${socket.localPort}",
        )
        thread(name = "tvlivre-export", isDaemon = true) {
            while (running) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                runCatching { handle(client) }.onFailure { Log.w(TAG, "Export request failed", it) }
                runCatching { client.close() }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        token = ""
        code = ""
        if (_state.value is State.Listening) _state.value = State.Idle
    }

    private fun handle(client: Socket) {
        client.soTimeout = 15_000
        val output = client.getOutputStream()
        if (!PairingHttp.isPrivateAddress(client.inetAddress?.hostAddress)) {
            output.write(PairingHttp.httpResponse("403 Forbidden", "text/plain", "Local network only."))
            return
        }
        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
        val (method, path, query) = PairingHttp.parseRequestLine(reader.readLine() ?: return) ?: return
        val headers = HashMap<String, String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            PairingHttp.parseHeader(line)?.let { (k, v) -> headers[k] = v }
        }
        val length = (headers["content-length"]?.toIntOrNull() ?: 0).coerceAtMost(4096)
        val body = if (length > 0) {
            val buffer = CharArray(length)
            val read = reader.read(buffer, 0, length)
            if (read > 0) String(buffer, 0, read) else ""
        } else ""
        val form = PairingHttp.parseFormEncoded(body)
        val supplied = query["t"] ?: form["t"] ?: ""
        if (token.isEmpty() || !PairingHttp.secretsMatch(supplied, token)) {
            output.write(PairingHttp.httpResponse("404 Not Found", "text/plain", "Not found."))
            return
        }
        if (method != "POST" || !path.startsWith("/export")) {
            output.write(
                PairingHttp.httpResponse(
                    "200 OK", "text/html",
                    PairingPage.message("TV Livre", "Lê este código com a app TV Livre do telemóvel: Definições → Trocar conta com a TV."),
                ),
            )
            return
        }
        if (!PairingHttp.secretsMatch(form["code"].orEmpty().filter { it.isDigit() }, code)) {
            wrong++
            output.write(PairingHttp.httpResponse("403 Forbidden", "application/json", """{"error":"code","left":${MAX_WRONG - wrong}}"""))
            if (wrong >= MAX_WRONG) {
                stop()
                _state.value = State.Failed("Demasiados códigos errados. Volta a abrir para tentar de novo.")
            }
            return
        }
        val json = runCatching { runBlocking { payload() } }.getOrNull()
        if (json == null) {
            output.write(PairingHttp.httpResponse("409 Conflict", "application/json", """{"error":"empty"}"""))
            return
        }
        output.write(PairingHttp.httpResponse("200 OK", "application/json", json))
        output.flush()
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        token = ""
        _state.value = State.Sent
    }

    private companion object {
        const val TAG = "ExportServer"
        const val MAX_WRONG = 5
    }
}

/** The device's IPv4 address on the home network (ethernet or Wi-Fi). */
internal fun lanAddressForPairing(): String? {
    val candidates = mutableListOf<InetAddress>()
    runCatching {
        for (nic in NetworkInterface.getNetworkInterfaces()) {
            if (!nic.isUp || nic.isLoopback) continue
            for (address in nic.inetAddresses) {
                if (address.isLoopbackAddress) continue
                if (address.hostAddress?.contains(':') == true) continue
                if (PairingHttp.isPrivateAddress(address.hostAddress)) candidates += address
            }
        }
    }
    return candidates.sortedBy { it.hostAddress?.startsWith("169.254") == true }.firstOrNull()?.hostAddress
}
