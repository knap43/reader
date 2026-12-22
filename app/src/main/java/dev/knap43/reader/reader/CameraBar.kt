package dev.knap43.reader.reader

import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.view.RoundedCorner
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import dev.knap43.reader.data.ReadingSettings

/** Used when the phone doesn't say how round its screen is, as many report a radius of zero. */
private const val FALLBACK_RADIUS_DP = 37

/**
 * The screen edges the black bar covers: the status bar and camera cutout, or, with the phone on
 * its side, the edge the cutout is on. The same whether or not the status bar is showing.
 */
internal fun WindowInsetsCompat.cameraBar(): Insets {
    val cutout = getInsets(WindowInsetsCompat.Type.displayCutout())
    if (cutout.left > 0 || cutout.right > 0) return cutout
    val status = getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
    return Insets.of(0, maxOf(cutout.top, status.top), 0, cutout.bottom)
}

/** The chosen corner radius in pixels, else the screen's own. */
internal fun ReadingSettings.cornerRadiusPx(view: View): Float {
    val density = view.resources.displayMetrics.density
    cornerRadius?.let { return it * density }
    val reported = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        view.rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0
    } else 0
    return if (reported > 0) reported.toFloat() else FALLBACK_RADIUS_DP * density
}

/** Everything outside the page: the covered edges, with the page's corners rounded where it meets them. */
internal fun cameraBarPath(width: Float, height: Float, bar: Insets, radius: Float): Path {
    fun corner(vararg edges: Int) = if (edges.any { it > 0 }) radius else 0f
    val topLeft = corner(bar.top, bar.left)
    val topRight = corner(bar.top, bar.right)
    val bottomRight = corner(bar.bottom, bar.right)
    val bottomLeft = corner(bar.bottom, bar.left)
    return Path().apply {
        fillType = Path.FillType.EVEN_ODD
        addRect(0f, 0f, width, height, Path.Direction.CW)
        addRoundRect(
            RectF(bar.left.toFloat(), bar.top.toFloat(), width - bar.right, height - bar.bottom),
            floatArrayOf(topLeft, topLeft, topRight, topRight, bottomRight, bottomRight, bottomLeft, bottomLeft),
            Path.Direction.CW,
        )
    }
}

/** The black bar itself, drawn over everything; touches pass through it. */
@Composable
internal fun CameraBar(bar: Insets, settings: ReadingSettings) {
    if (bar == Insets.NONE) return
    val radius = settings.cornerRadiusPx(LocalView.current)
    Canvas(Modifier.fillMaxSize()) {
        drawPath(cameraBarPath(size.width, size.height, bar, radius).asComposePath(), Color.Black)
    }
}

@Composable
internal fun Insets.toPadding(): PaddingValues = with(LocalDensity.current) {
    PaddingValues.Absolute(left.toDp(), top.toDp(), right.toDp(), bottom.toDp())
}
