/*
 * This file is part of TV Livre, based on OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.SourceKind
import app.opentv.data.model.shownName
import app.opentv.data.remote.XtreamApi
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * TV Livre: "Para trás". The programmes that already went out on [channel] and that the provider
 * keeps in its archive, newest first, grouped by day. OK on one plays it from the beginning, with
 * seeking, through the film player.
 *
 * The list is asked of the panel for this one channel only, so it opens quickly and needs no guide.
 */
@Composable
fun CatchupPanel(
    channel: Channel,
    onPlay: (url: String, title: String, userAgent: String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    var loading by remember(channel.id) { mutableStateOf(true) }
    var rows by remember(channel.id) { mutableStateOf<List<CatchupRow>>(emptyList()) }
    val firstFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }

    LaunchedEffect(channel.id) {
        loading = true
        val source = graph.sourceRepository.byId(channel.sourceId)
        val now = System.currentTimeMillis()
        val built = if (source != null && source.kind == SourceKind.XTREAM) {
            val oldest = now - (channel.tvArchiveDays.coerceAtLeast(1) + 1) * DAY_MILLIS
            val listing = graph.xtreamApi.channelListings(source, channel.streamId)
            val past = listing.filter { it.endUtcMillis <= now && it.startUtcMillis >= oldest }
            // Trust the panel's per-programme flag when it gives one; some panels never set it.
            val playable = if (past.any { it.hasArchive }) past.filter { it.hasArchive } else past
            buildRows(playable.sortedByDescending { it.startUtcMillis }) { programme ->
                onPlay(
                    graph.xtreamApi.catchupUrlFor(source, channel.streamId, programme),
                    "${channel.shownName} — ${programme.title}",
                    source.userAgent,
                )
            }
        } else {
            emptyList()
        }
        rows = built
        loading = false
        delay(60)
        runCatching { if (built.any { it is CatchupRow.Item }) firstFocus.requestFocus() else closeFocus.requestFocus() }
    }

    Column(
        modifier
            .fillMaxHeight()
            .width(460.dp)
            .background(Color.Black.copy(alpha = 0.82f))
            .padding(vertical = 16.dp),
    ) {
        Text(
            stringResource(R.string.tvlivre_catchup_title, channel.shownName),
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(8.dp))
        when {
            loading -> CircularProgressIndicator(Modifier.padding(16.dp))
            rows.isEmpty() -> {
                Text(
                    stringResource(R.string.tvlivre_catchup_empty),
                    color = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.padding(16.dp),
                )
                PanelRow(
                    title = stringResource(R.string.tvlivre_close),
                    subtitle = null,
                    focusRequester = closeFocus,
                    onClick = onClose,
                )
            }
            else -> {
                val firstItem = rows.firstOrNull { it is CatchupRow.Item }
                LazyColumn {
                    items(rows) { row ->
                        when (row) {
                            is CatchupRow.Day -> Text(
                                row.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                            )
                            is CatchupRow.Item -> PanelRow(
                                title = row.programme.title,
                                subtitle = row.timeLabel,
                                focusRequester = if (row === firstItem) firstFocus else null,
                                onClick = row.play,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelRow(
    title: String,
    subtitle: String?,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) MaterialTheme.colorScheme.primary else Color.Transparent)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        val fg = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White
        Text(title, color = fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (subtitle != null) {
            Text(subtitle, color = fg.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private sealed interface CatchupRow {
    data class Day(val label: String) : CatchupRow
    class Item(val programme: XtreamApi.PanelProgramme, val timeLabel: String, val play: () -> Unit) : CatchupRow
}

private fun buildRows(
    programmes: List<XtreamApi.PanelProgramme>,
    play: (XtreamApi.PanelProgramme) -> Unit,
): List<CatchupRow> {
    val dayFormat = SimpleDateFormat("EEEE, d MMM", Locale("pt", "PT"))
    val timeFormat = SimpleDateFormat("HH:mm", Locale("pt", "PT"))
    val out = ArrayList<CatchupRow>()
    var lastDay: String? = null
    for (programme in programmes) {
        val day = dayFormat.format(Date(programme.startUtcMillis)).replaceFirstChar { it.uppercase() }
        if (day != lastDay) {
            out += CatchupRow.Day(day)
            lastDay = day
        }
        val time = timeFormat.format(Date(programme.startUtcMillis)) + " – " +
            timeFormat.format(Date(programme.endUtcMillis))
        out += CatchupRow.Item(programme, time) { play(programme) }
    }
    return out
}

private const val DAY_MILLIS = 24 * 60 * 60 * 1000L
