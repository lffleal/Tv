/*
 * This file is part of TV Livre, based on OpenTV.
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.opentv.core.ServiceLocator
import app.opentv.data.model.SourceKind
import app.opentv.pairing.ExportServer
import app.opentv.pairing.QrCodes
import app.opentv.pairing.SettingsTransfer
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/**
 * TV Livre: "Enviar a conta para o telemóvel". The TV shows a QR code and a six-digit code; the
 * phone's TV Livre (Definições → Trocar conta com a TV) reads it and takes the account, the
 * favourites and the settings.
 */
@Composable
fun rememberSendToPhone(): () -> Unit {
    var open by remember { mutableStateOf(false) }
    if (open) SendToPhoneDialog(onClose = { open = false })
    return { open = true }
}

@Composable
private fun SendToPhoneDialog(onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val server = remember { ExportServer { exportPayload(context) } }
    DisposableEffect(Unit) {
        server.start()
        onDispose { server.stop() }
    }
    val state by server.state.collectAsState()

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Enviar a conta para o telemóvel") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (val s = state) {
                    is ExportServer.State.Listening -> {
                        val qr = remember(s.url) { QrCodes.render(s.url, 480) }
                        Text("No telemóvel: TV Livre → Definições → Trocar conta com a TV, e lê este código.")
                        qr?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.size(220.dp)) }
                        Text("Código", style = MaterialTheme.typography.labelLarge)
                        Text(
                            s.code.toCharArray().joinToString("  "),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text("Telemóvel e TV na mesma rede Wi-Fi.", style = MaterialTheme.typography.bodySmall)
                    }
                    ExportServer.State.Sent -> Text("Enviado! O telemóvel já tem a conta, os favoritos e as definições.")
                    is ExportServer.State.Failed -> Text(s.reason)
                    ExportServer.State.Idle -> Text("A preparar…")
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}

/** The TV's first account, its favourites and its settings, as JSON. Null when there is no account. */
private suspend fun exportPayload(context: android.content.Context): String? {
    val graph = ServiceLocator.get(context)
    val source = graph.sourceRepository.enabled().firstOrNull() ?: return null
    val favourites = runCatching {
        graph.catalogRepository.observeFavouriteChannels().first()
            .filter { it.sourceId == source.id }
            .map { it.streamId }
    }.getOrDefault(emptyList())
    return JSONObject()
        .put("kind", if (source.kind == SourceKind.M3U) "m3u" else "xtream")
        .put("name", source.name)
        .put("url", source.url)
        .put("username", source.username.orEmpty())
        .put("password", source.password.orEmpty())
        .put("epg", source.epgUrl.orEmpty())
        .put("favs", JSONArray(favourites))
        .put("settings", JSONObject(SettingsTransfer.export(context)))
        .toString()
}
