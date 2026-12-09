/*
 * This file is part of TV Livre, based on OpenTV.
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.update

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.opentv.BuildConfig
import app.opentv.core.ServiceLocator
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** TV Livre: whether a newer version is waiting — drives the bell's dot. */
@Composable
fun updateWaiting(): Boolean {
    val latest by UpdateHub.latest.collectAsState()
    return latest != null
}

/** The bell's icon: ringing when there is a new version, plain otherwise. */
fun bellIcon(waiting: Boolean): ImageVector =
    if (waiting) Icons.Filled.NotificationsActive else Icons.Outlined.Notifications

/** Bell icon with a red dot when a new version is waiting. */
@Composable
fun UpdateBellIcon(contentDescription: String = "Atualizações") {
    val waiting = updateWaiting()
    Box {
        Icon(bellIcon(waiting), contentDescription = contentDescription)
        if (waiting) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 2.dp, y = (-2).dp)
                    .size(9.dp)
                    .background(Color(0xFFE53935), CircleShape),
            )
        }
    }
}

/**
 * What pressing the bell does: shows the waiting update, or checks GitHub right now and says
 * so when this is already the newest version.
 */
@Composable
fun rememberBellAction(): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val busy = remember { AtomicBoolean(false) }
    return remember(context, scope) {
        {
            val waiting = UpdateHub.latest.value
            if (waiting != null) {
                UpdateHub.state.value = UpdateUiState.Available(waiting)
            } else if (busy.compareAndSet(false, true)) {
                Toast.makeText(context, "A procurar atualizações…", Toast.LENGTH_SHORT).show()
                scope.launch {
                    val graph = ServiceLocator.get(context)
                    val found = runCatching {
                        UpdateChecker(graph.httpClient, BuildConfig.VERSION_NAME).check()
                    }.getOrNull()
                    busy.set(false)
                    if (found != null) {
                        UpdateHub.found(found)
                    } else {
                        Toast.makeText(
                            context,
                            "Tens a versão mais recente (${BuildConfig.VERSION_NAME}).",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
    }
}
