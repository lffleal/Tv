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

    /** The order the picture button walks through, one press at a time. */
    private val cycle = listOf(FIT, FILL, STRETCH, RATIO_16_9, RATIO_4_3, ORIGINAL)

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
        else -> "Ajustar"
    }

    /** What the player view itself should do: custom modes stretch into a box of the right shape. */
    fun viewResizeMode(mode: Int): Int = when (mode) {
        RATIO_16_9, RATIO_4_3, ORIGINAL -> STRETCH
        FIT, FILL, STRETCH -> mode
        else -> FIT
    }
}
