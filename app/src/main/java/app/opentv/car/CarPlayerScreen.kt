/*
 * This file is part of TV Livre, based on OpenTV.
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.car

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.Speed
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import app.opentv.R
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.shownName

/**
 * A channel on the car screen. Android Auto only hands a drawing surface to navigation apps, so
 * this screen uses the navigation template and puts the TV picture on that surface (through a
 * small private display, so the picture keeps its shape and stays centred).
 *
 * Safety: the picture only shows while the car is stopped. The car's speed is read from Android
 * Auto; when it moves (or the speed is unknown) the picture is hidden and only the sound plays,
 * and it comes back by itself when the car stops.
 */
class CarPlayerScreen(
    carContext: CarContext,
    private val channels: List<Channel>,
    startIndex: Int,
) : Screen(carContext), DefaultLifecycleObserver {

    private var index = startIndex.coerceIn(0, (channels.size - 1).coerceAtLeast(0))
    private var player: ExoPlayer? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var playerView: PlayerView? = null
    private var notice: TextView? = null

    /** Null until Android Auto reports the speed; the picture stays hidden until it says "stopped". */
    private var moving: Boolean? = null

    private val speedListener = OnCarDataAvailableListener<Speed> { speed ->
        val raw = speed.rawSpeedMetersPerSecond
        val shown = speed.displaySpeedMetersPerSecond
        val value: CarValue<Float> = if (raw.status == CarValue.STATUS_SUCCESS) raw else shown
        moving = if (value.status == CarValue.STATUS_SUCCESS) (value.value ?: 0f) > MOVING_SPEED else null
        applySafety()
    }

    private val surfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
            val surface = surfaceContainer.surface ?: return
            releaseDisplay()
            val displays = carContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val display = displays.createVirtualDisplay(
                "TVLivreCarro",
                surfaceContainer.width,
                surfaceContainer.height,
                surfaceContainer.dpi,
                surface,
                0,
            )
            virtualDisplay = display
            showOn(display.display)
        }

        override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
            releaseDisplay()
        }
    }

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        val graph = ServiceLocator.get(carContext)
        val http = OkHttpDataSource.Factory(graph.httpClient).setUserAgent(Source.DEFAULT_USER_AGENT)
        player = ExoPlayer.Builder(carContext)
            .setMediaSourceFactory(DefaultMediaSourceFactory(carContext).setDataSourceFactory(http))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .build()
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
        runCatching {
            carContext.getCarService(CarHardwareManager::class.java).carInfo
                .addSpeedListener(ContextCompat.getMainExecutor(carContext), speedListener)
        }
        playCurrent()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        runCatching {
            carContext.getCarService(CarHardwareManager::class.java).carInfo.removeSpeedListener(speedListener)
        }
        runCatching { carContext.getCarService(AppManager::class.java).setSurfaceCallback(null) }
        releaseDisplay()
        player?.release()
        player = null
    }

    override fun onGetTemplate(): Template {
        // Icons only: the navigation template allows at most one action with a text title.
        val strip = ActionStrip.Builder()
            .addAction(iconAction(R.drawable.car_prev) { step(-1) })
            .addAction(iconAction(R.drawable.car_next) { step(1) })
            .addAction(iconAction(R.drawable.car_list) { screenManager.pop() })
            .build()
        return NavigationTemplate.Builder()
            .setActionStrip(strip)
            .build()
    }

    private fun iconAction(icon: Int, onClick: () -> Unit): Action =
        Action.Builder()
            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, icon)).build())
            .setOnClickListener { onClick() }
            .build()

    private fun step(delta: Int) {
        if (channels.isEmpty()) return
        index = (index + delta + channels.size) % channels.size
        playCurrent()
    }

    private fun playCurrent() {
        val channel = channels.getOrNull(index) ?: return
        val exo = player ?: return
        exo.setMediaItem(MediaItem.fromUri(channel.streamUrl))
        exo.prepare()
        exo.playWhenReady = true
        notice?.let { updateNotice() }
    }

    /** Builds the picture on the car's screen: the player, with a notice on top while moving. */
    private fun showOn(display: android.view.Display) {
        val shown = Presentation(carContext, display)
        val root = FrameLayout(shown.context).apply { setBackgroundColor(Color.BLACK) }
        val view = PlayerView(shown.context).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            this.player = this@CarPlayerScreen.player
        }
        val text = TextView(shown.context).apply {
            setTextColor(Color.WHITE)
            textSize = 26f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
        }
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(text, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        shown.setContentView(root)
        runCatching { shown.show() }
        presentation = shown
        playerView = view
        notice = text
        applySafety()
    }

    /** Picture only when the car is known to be stopped. */
    private fun applySafety() {
        val stopped = moving == false
        playerView?.visibility = if (stopped) android.view.View.VISIBLE else android.view.View.INVISIBLE
        notice?.visibility = if (stopped) android.view.View.GONE else android.view.View.VISIBLE
        updateNotice()
    }

    private fun updateNotice() {
        val name = channels.getOrNull(index)?.shownName.orEmpty()
        notice?.text = when (moving) {
            true -> "$name\n\nA imagem aparece quando o carro parar.\nPor agora, só som."
            else -> "$name\n\nÀ espera da velocidade do carro…\nA imagem aparece com o carro parado."
        }
    }

    private fun releaseDisplay() {
        runCatching { presentation?.dismiss() }
        presentation = null
        playerView?.player = null
        playerView = null
        notice = null
        virtualDisplay?.release()
        virtualDisplay = null
    }

    private companion object {
        /** About 4 km/h: below this the car counts as stopped. */
        const val MOVING_SPEED = 1.0f
    }
}
