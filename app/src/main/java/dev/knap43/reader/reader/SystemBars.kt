package dev.knap43.reader.reader

import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.knap43.reader.data.ReadingSettings
import dev.knap43.reader.readerApp

/**
 * Hides or restores the status and navigation bars; the black camera bar hides the status bar by
 * itself. While hidden, a swipe from an edge shows them briefly over the page, without reflowing it.
 */
internal fun Window.applySystemBars(settings: ReadingSettings) {
    val controller = WindowCompat.getInsetsController(this, decorView)
    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    fun set(type: Int, hidden: Boolean) = if (hidden) controller.hide(type) else controller.show(type)
    set(WindowInsetsCompat.Type.statusBars(), settings.hideSystemBars || settings.cameraBar)
    set(WindowInsetsCompat.Type.navigationBars(), settings.hideSystemBars)
}

/** Sheets are windows of their own and would bring the bars back; call this inside one to keep them hidden. */
@Composable
internal fun KeepSystemBars() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    val settings = LocalContext.current.readerApp.prefs.settings.value
    LaunchedEffect(window) { window.applySystemBars(settings) }
}
