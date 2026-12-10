/*
 * This file is part of TV Livre, based on OpenTV.
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import androidx.media3.ui.AspectRatioFrameLayout

/**
 * TV Livre: the picture sizes, as TVStar offers them. The first three are the player's own resize
 * modes; the others are drawn by sizing the video box (see PlayerScreen) and stretching the
 * picture into it. Stored as an Int in the existing player setting.
 */
object PictureMode {
    const val FIT = AspectRatioFrameLayout.RESIZE_MODE_FIT
    const val FILL = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    const val STRETCH = AspectRatioFrameLayout.RESIZE_MODE_FILL
    const val RATIO_16_9 = 100
    const val RATIO_4_3 = 101
    const val ORIGINAL = 102
    /** Picks Ajustar or Preencher by itself, from the screen's shape and the picture's shape. */
    const val AUTO = 103

    /** The order the picture button walks through, one press at a time. */
    private val cycle = listOf(AUTO, FIT, FILL, STRETCH, RATIO_16_9, RATIO_4_3, ORIGINAL)

    fun next(mode: Int): Int {
        val at = cycle.indexOf(mode)
        return cycle[if (at < 0) 0 else (at + 1) % cycle.size]
    }

    fun label(mode: Int): String = when (mode) {
        FILL -> "Preencher"
        STRETCH -> "Esticar"
        RATIO_16_9 -> "16:9"
        RATIO_4_3 -> "4:3"
        ORIGINAL -> "Tamanho original"
        AUTO -> "Automático"
        else -> "Ajustar"
    }

    /**
     * Automático: on a 16:9 TV a 16:9 match already fits exactly. On a long phone screen (about
     * 20:9) "Ajustar" leaves black bars at the sides, so when filling the screen would cut only a
     * thin strip (at most [MAX_AUTO_CROP] of the picture) it fills; otherwise it fits, so nothing
     * important — the score, the channel logo — is ever cut off.
     */
    fun autoMode(screenWidth: Int, screenHeight: Int, videoWidth: Int, videoHeight: Int): Int {
        if (screenWidth <= 0 || screenHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return FIT
        val screen = screenWidth.toFloat() / screenHeight
        val video = videoWidth.toFloat() / videoHeight
        val crop = 1f - minOf(screen, video) / maxOf(screen, video)
        return if (crop <= MAX_AUTO_CROP) FILL else FIT
    }

    private const val MAX_AUTO_CROP = 0.20f

    /** What the player view itself should do: custom modes stretch into a box of the right shape. */
    fun viewResizeMode(mode: Int): Int = when (mode) {
        RATIO_16_9, RATIO_4_3, ORIGINAL -> STRETCH
        FIT, FILL, STRETCH -> mode
        else -> FIT
    }
}
