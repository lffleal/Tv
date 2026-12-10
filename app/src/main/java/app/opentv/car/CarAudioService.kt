/*
 * This file is part of TV Livre, based on OpenTV.
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.car

import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.shownName
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * TV Livre no Android Auto: o som dos canais favoritos, como uma app de rádio.
 *
 * O Android Auto não deixa mostrar vídeo a conduzir, por isso este serviço toca só o áudio.
 * O carro vê uma pasta "Favoritos" com os canais marcados com ★; ao escolher um, ouve-se a
 * emissão (o relato do jogo, por exemplo), com o programa que está a dar por baixo do nome.
 * Os botões do volante (seguinte/anterior) passam de favorito em favorito.
 */
class CarAudioService : MediaLibraryService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var session: MediaLibrarySession? = null

    override fun onCreate() {
        super.onCreate()
        val graph = ServiceLocator.get(this)
        val http = OkHttpDataSource.Factory(graph.httpClient).setUserAgent(Source.DEFAULT_USER_AGENT)
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        // Só som: sem descodificar a imagem, gasta menos dados e bateria.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()
        session = MediaLibrarySession.Builder(this, player, LibraryCallback()).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT_ID, "TV Livre"), params))

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = launchFuture {
            when (mediaId) {
                ROOT_ID -> LibraryResult.ofItem(folder(ROOT_ID, "TV Livre"), null)
                FAVOURITES_ID -> LibraryResult.ofItem(folder(FAVOURITES_ID, "Favoritos"), null)
                else -> {
                    val channel = channelFor(mediaId)
                    if (channel != null) LibraryResult.ofItem(playable(channel, null), null)
                    else LibraryResult.ofError<MediaItem>(LibraryResult.RESULT_ERROR_BAD_VALUE)
                }
            }
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = launchFuture {
            val items: List<MediaItem> = when (parentId) {
                ROOT_ID -> listOf(folder(FAVOURITES_ID, "Favoritos"))
                FAVOURITES_ID -> favourites().map { playable(it, null) }
                else -> emptyList()
            }
            LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
        }

        /**
         * The car asks to play something: turn each id into the real stream. Picking one favourite
         * queues all of them, so next/previous on the steering wheel walk the favourites.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = launchFuture {
            val wanted = mediaItems.firstOrNull()?.mediaId
            val list = favourites()
            val chosen = list.indexOfFirst { mediaIdOf(it) == wanted }
            if (mediaItems.size == 1 && chosen >= 0) {
                val resolved = list.map { resolve(it) }
                MediaSession.MediaItemsWithStartPosition(resolved, chosen, C.TIME_UNSET)
            } else {
                val resolved = mediaItems.mapNotNull { item -> channelFor(item.mediaId)?.let { resolve(it) } }
                MediaSession.MediaItemsWithStartPosition(resolved, startIndex.coerceAtLeast(0), C.TIME_UNSET)
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = launchFuture {
            mediaItems.mapNotNull { item -> channelFor(item.mediaId)?.let { resolve(it) } }.toMutableList()
        }
    }

    private suspend fun favourites(): List<Channel> =
        ServiceLocator.get(this).catalogRepository.observeFavouriteChannels().first()
            .filter { !it.hidden }

    private suspend fun channelFor(mediaId: String): Channel? {
        val id = mediaId.removePrefix(CHANNEL_PREFIX).toLongOrNull() ?: return null
        return ServiceLocator.get(this).catalogRepository.channel(id)
    }

    /** The playable item, with the stream address and what is on now (asked of the server). */
    private suspend fun resolve(channel: Channel): MediaItem {
        val graph = ServiceLocator.get(this)
        val now = runCatching {
            val source = graph.sourceRepository.byId(channel.sourceId)
            if (source != null && source.kind == SourceKind.XTREAM) {
                val t = System.currentTimeMillis()
                graph.xtreamApi.shortEpg(source, channel.streamId, 2)
                    .firstOrNull { t in it.startUtcMillis until it.endUtcMillis }?.title
            } else null
        }.getOrNull()
        return playable(channel, now).buildUpon()
            .setUri(channel.streamUrl)
            .build()
    }

    private fun playable(channel: Channel, nowTitle: String?): MediaItem =
        MediaItem.Builder()
            .setMediaId(mediaIdOf(channel))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(channel.shownName)
                    .setDisplayTitle(channel.shownName)
                    .setArtist(nowTitle ?: "Em direto")
                    .setSubtitle(nowTitle ?: "Em direto")
                    .setArtworkUri(channel.logoUrl?.takeIf { it.isNotBlank() }?.let(Uri::parse))
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                    .build(),
            )
            .build()

    private fun folder(id: String, title: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS)
                    .build(),
            )
            .build()

    private fun mediaIdOf(channel: Channel) = CHANNEL_PREFIX + channel.id

    private fun <T> launchFuture(block: suspend () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        scope.launch {
            runCatching { block() }
                .onSuccess { future.set(it) }
                .onFailure { future.setException(it) }
        }
        return future
    }

    private companion object {
        const val ROOT_ID = "root"
        const val FAVOURITES_ID = "favoritos"
        const val CHANNEL_PREFIX = "ch:"
    }
}
