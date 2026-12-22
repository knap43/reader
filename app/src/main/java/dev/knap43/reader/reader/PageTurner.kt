package dev.knap43.reader.reader

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageView
import dev.knap43.reader.data.PageTurn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.Key
import org.readium.r2.navigator.input.KeyEvent
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.navigator.preferences.ReadingProgression
import org.readium.r2.shared.ExperimentalReadiumApi
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * Turns pages on edge taps and arrow/space keys, optionally with a slide or an e-ink fade.
 *
 * Readium's own `animated` flag only animates turns that cross into another
 * chapter: within a chapter, a tap moves the page instantly (only swipes glide).
 * So the animation is drawn here instead: a snapshot of the current page is laid
 * over the reader, the page is turned at once underneath, and then the snapshot
 * slides out while the new page slides in, or fades away over it. Every turn
 * looks the same, in or across chapters.
 */
@OptIn(ExperimentalReadiumApi::class)
internal class PageTurner(
    private val window: Window,
    private val navigator: EpubNavigatorFragment,
    /** The view that moves: the reader's container. */
    private val page: View,
    /** An ImageView above [page] and below the reading chrome, normally hidden. */
    private val snapshot: ImageView,
    private val scope: CoroutineScope,
) : InputListener {

    var style = PageTurn.INSTANT

    /** Paints over whatever in a snapshot isn't part of the page, so that it doesn't move with it. */
    var clean: (Canvas) -> Unit = {}

    private var running: Animator? = null
    private var busy = false

    override fun onTap(event: TapEvent): Boolean {
        if (navigator.overflow.value.scroll) return false
        val width = navigator.publicationView.width.toFloat()
        val edge = maxOf(EDGE_MIN_PX, EDGE_FRACTION * width)
        return when {
            event.point.x >= width - edge -> turn(right = true)
            event.point.x <= edge -> turn(right = false)
            else -> false
        }
    }

    override fun onKey(event: KeyEvent): Boolean {
        if (event.type != KeyEvent.Type.Down || event.modifiers.isNotEmpty()) return false
        val ltr = navigator.overflow.value.readingProgression == ReadingProgression.LTR
        return when (event.key) {
            Key.ArrowRight -> turn(right = true)
            Key.ArrowLeft -> turn(right = false)
            Key.ArrowDown, Key.Space -> turn(right = ltr)
            Key.ArrowUp -> turn(right = !ltr)
            else -> false
        }
    }

    /** Turns toward the right or left edge of the screen; RTL books turn backward on the right. */
    private fun turn(right: Boolean): Boolean {
        val forward = right == (navigator.overflow.value.readingProgression == ReadingProgression.LTR)
        // Finish an animation still in progress, so rapid taps never queue up.
        running?.end()
        // Taps landing while a turn is being prepared are absorbed rather than turning pages unseen.
        if (busy) return true
        if (style == PageTurn.INSTANT || page.width == 0 || page.height == 0) {
            return go(forward)
        }
        busy = true
        scope.launch {
            try {
                val shot = capture()
                if (shot == null) {
                    go(forward)
                    return@launch
                }
                snapshot.setImageBitmap(shot)
                clean(Canvas(shot))
                snapshot.translationX = 0f
                snapshot.alpha = 1f
                snapshot.visibility = View.VISIBLE
                val before = navigator.currentLocator.value
                if (!go(forward)) {
                    hideSnapshot() // first or last page: nothing to turn to
                    return@launch
                }
                // Wait until the new page is in place, then give the web view a frame to draw it.
                withTimeoutOrNull(SETTLE_TIMEOUT_MS) { navigator.currentLocator.first { it != before } }
                nextFrame()
                nextFrame()
                if (style == PageTurn.EINK) fade() else slide(right)
            } finally {
                busy = false
            }
        }
        return true
    }

    private fun go(forward: Boolean): Boolean =
        if (forward) navigator.goForward(animated = false) else navigator.goBackward(animated = false)

    private fun slide(right: Boolean) {
        val w = page.width.toFloat()
        val sign = if (right) -1f else 1f
        page.translationX = -sign * w
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(snapshot, View.TRANSLATION_X, 0f, sign * w),
                ObjectAnimator.ofFloat(page, View.TRANSLATION_X, -sign * w, 0f),
            )
            duration = SLIDE_MS
            interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
        }
        play(set)
    }

    /**
     * Mimics an e-ink panel's partial refresh: the ink moves in a few visible steps rather than
     * smoothly, and a faint ghost of the old page lingers before it clears.
     */
    private fun fade() {
        play(ValueAnimator.ofFloat(0f, FADE_MS.toFloat()).apply {
            duration = FADE_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                val at = it.animatedValue as Float
                snapshot.alpha = FADE_STEPS.last { (from, _) -> at >= from }.second
            }
        })
    }

    private fun play(animator: Animator) {
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                page.translationX = 0f
                hideSnapshot()
                if (running === animation) running = null
            }
        })
        running = animator
        animator.start()
    }

    private fun hideSnapshot() {
        snapshot.visibility = View.GONE
        snapshot.translationX = 0f
        snapshot.alpha = 1f
        snapshot.setImageDrawable(null)
    }

    /** Copies what the reader shows right now, straight from the window. */
    private suspend fun capture(): Bitmap? = suspendCoroutine { cont ->
        val loc = IntArray(2)
        page.getLocationInWindow(loc)
        val rect = Rect(loc[0], loc[1], loc[0] + page.width, loc[1] + page.height)
        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(window, rect, bitmap, { result ->
                cont.resume(if (result == PixelCopy.SUCCESS) bitmap else null)
            }, Handler(Looper.getMainLooper()))
        } catch (e: IllegalArgumentException) {
            cont.resume(null) // window not drawn yet
        }
    }

    private suspend fun nextFrame() = suspendCoroutine { cont -> page.postOnAnimation { cont.resume(Unit) } }

    private companion object {
        const val EDGE_FRACTION = 0.3f
        const val EDGE_MIN_PX = 80f
        const val SETTLE_TIMEOUT_MS = 400L
        const val SLIDE_MS = 280L
        const val FADE_MS = 480L

        /** How much of the old page still shows, from each moment (ms) of an e-ink turn. */
        val FADE_STEPS = listOf(0f to 0.78f, 50f to 0.55f, 100f to 0.34f, 150f to 0.2f, 220f to 0.13f, 350f to 0.06f)
    }
}
