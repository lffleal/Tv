/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.opentv.data.model.shownName
import app.opentv.ui.ChannelsViewModel
import coil.compose.AsyncImage

/**
 * TV Livre Live TV: every channel as a square logo tile in a many-column grid. OK (or a tap) plays;
 * a long press — or the remote's Menu key — opens the channel menu (favourite, record, hide…).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChannelGrid(
    rows: List<ChannelsViewModel.Row>,
    onPlay: (ChannelsViewModel.Row) -> Unit,
    onDetails: (ChannelsViewModel.Row) -> Unit,
    minTileWidth: Dp = 140.dp,
    modifier: Modifier = Modifier,
) {
    // TV Livre: coming back from the player, the selection lands on the channel that was playing
    // (not on the buttons at the top), scrolled into view, so the remote carries on from there.
    val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val returnFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    var returned by remember { mutableStateOf(false) }
    val target = LastWatched.channelId
    val targetIndex = if (target == null) -1 else rows.indexOfFirst { row ->
        row.primary.id == target || row.variants.any { it.id == target }
    }
    androidx.compose.runtime.LaunchedEffect(targetIndex) {
        if (returned || targetIndex < 0) return@LaunchedEffect
        returned = true
        runCatching { gridState.scrollToItem(targetIndex) }
        kotlinx.coroutines.delay(80)
        runCatching { returnFocus.requestFocus() }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minTileWidth),
        state = gridState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(rows, key = { _, it -> it.key }) { index, row ->
            var focused by remember { mutableStateOf(false) }
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(if (index == targetIndex) Modifier.focusRequester(returnFocus) else Modifier)
                    .scale(if (focused) 1.06f else 1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(
                        width = 3.dp,
                        color = if (focused) MaterialTheme.colorScheme.primary else Color.Transparent,
                        shape = RoundedCornerShape(14.dp),
                    )
                    .onFocusChanged { focused = it.isFocused }
                    .onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyUp && e.key == Key.Menu) { onDetails(row); true } else false
                    }
                    .combinedClickable(onClick = { onPlay(row) }, onLongClick = { onDetails(row) }),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    // TV Livre: a star in the corner marks a favourite.
                    if (row.primary.favourite) {
                        Text(
                            "★",
                            color = Color(0xFFFFC107),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                        )
                    }
                    val logo = row.primary.logoUrl
                    if (logo.isNullOrBlank()) {
                        // No logo: the channel's initials stand in, so the tile is never blank.
                        Text(
                            initialsOf(row.primary.shownName),
                            style = MaterialTheme.typography.headlineLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        AsyncImage(
                            model = logo,
                            contentDescription = row.primary.shownName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(16.dp),
                        )
                    }
                }
                Text(
                    row.primary.shownName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                )
            }
        }
    }
}

private fun initialsOf(name: String): String =
    name.split(' ', '-', '|').filter { it.isNotBlank() }.take(2)
        .joinToString("") { it.first().uppercase() }.ifEmpty { "TV" }

/** TV Livre: the last channel the player showed, so the grid can put the selection back on it. */
object LastWatched {
    @Volatile var channelId: Long? = null
}
