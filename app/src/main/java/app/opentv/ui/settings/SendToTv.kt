/*
 * This file is part of TV Livre, based on OpenTV.
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.widget.Toast
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/**
 * TV Livre: "Enviar a conta para uma TV". On a TV being set up, TV Livre shows a QR code. Instead
 * of opening that in the browser, the phone's TV Livre scans it, asks for the six-digit code the
 * TV shows, and sends this phone's provider (server, username, password) straight to the TV —
 * nothing to type or paste.
 */
object SendToTv {
    data class Target(val base: String, val token: String)

    /** The TV's QR holds "http://<ip>:<port>/?t=<token>". */
    fun parse(raw: String?): Target? {
        val url = raw?.trim()?.toHttpUrlOrNull() ?: return null
        val token = url.queryParameter("t")?.takeIf { it.isNotBlank() } ?: return null
        return Target("${url.scheme}://${url.host}:${url.port}", token)
    }
}

/** Returns the action that starts the whole flow; shows its own dialogs and messages. */
@Composable
fun rememberSendToTv(): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf<SendToTv.Target?>(null) }
    var code by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    val current = target
    if (current != null) {
        AlertDialog(
            onDismissRequest = { if (!sending) target = null },
            title = { Text("Código da TV") },
            text = {
                OutlinedTextField(
                    value = code,
                    onValueChange = { typed -> code = typed.filter(Char::isDigit).take(6) },
                    label = { Text("Os 6 números que a TV mostra") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = code.length == 6 && !sending,
                    onClick = {
                        sending = true
                        scope.launch {
                            val result = sendTo(context, current, code)
                            sending = false
                            when (result) {
                                null -> {
                                    target = null
                                    toast("Conta e favoritos enviados. A TV vai carregar os canais.")
                                }
                                else -> toast(result)
                            }
                        }
                    },
                ) { Text(if (sending) "A enviar…" else "Enviar") }
            },
            dismissButton = {
                TextButton(enabled = !sending, onClick = { target = null }) { Text("Cancelar") }
            },
        )
    }

    return {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { barcode ->
                val parsed = SendToTv.parse(barcode.rawValue)
                if (parsed == null) {
                    toast("Este código QR não é o da TV Livre na TV.")
                } else {
                    code = ""
                    target = parsed
                }
            }
            .addOnFailureListener { toast("Não foi possível abrir a câmara para ler o código.") }
    }
}

/** Sends this phone's first provider to the TV. Null on success, otherwise what went wrong. */
private suspend fun sendTo(context: android.content.Context, target: SendToTv.Target, code: String): String? {
    val graph = ServiceLocator.get(context)
    val source: Source = graph.sourceRepository.enabled().firstOrNull()
        ?: return "Este telemóvel ainda não tem nenhuma conta configurada."
    // The favourites of this account go along, so the TV starts with the same ★ channels.
    val favourites = runCatching {
        graph.catalogRepository.observeFavouriteChannels().first()
            .filter { it.sourceId == source.id }
            .map { it.streamId }
    }.getOrDefault(emptyList())
    return withContext(Dispatchers.IO) {
        runCatching {
            val body = FormBody.Builder()
                .add("t", target.token)
                .add("kind", if (source.kind == SourceKind.M3U) "m3u" else "xtream")
                .add("name", source.name)
                .add("url", source.url)
                .add("username", source.username.orEmpty())
                .add("password", source.password.orEmpty())
                .add("code", code)
                .add("favs", favourites.joinToString(","))
                .build()
            val request = Request.Builder().url("${target.base}/submit").post(body).build()
            graph.httpClient.newCall(request).execute().use { response ->
                val page = response.body?.string().orEmpty()
                when {
                    response.isSuccessful && page.contains("Sent to your TV") -> null
                    page.contains("attempts left", ignoreCase = true) -> "Código errado. Confirma os 6 números na TV."
                    else -> "A TV não aceitou. Volta a mostrar o código QR na TV e tenta de novo."
                }
            }
        }.getOrElse {
            "Não chegou à TV. O telemóvel e a TV têm de estar na mesma rede Wi-Fi."
        }
    }
}
