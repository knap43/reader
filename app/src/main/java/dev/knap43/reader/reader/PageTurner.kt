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
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.webkit.WebView
import android.widget.ImageView
import androidx.core.view.children
import dev.knap43.reader.data.PageTurn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.readium.r2.navigator.R as NavigatorR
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
 * Turns pages on edge taps and arrow/space keys, optionally with a slide or a fade.
 *
 * Readium's own `animated` flag only animates turns that cross into another
 * chapter: within a chapter, a tap moves the page instantly (only swipes glide).
 * So the animation is drawn here instead: a snapshot of the current page is laid
 * over the reader, the page is turned at once underneath, and then the snapshot
 * slides out while the new page slides in, or fades away over it. Every turn
 * looks the same, in or across chapters.
 *
 * To answer a tap quickly, the snapshot is taken as the finger lands rather than
 * when the tap is recognised, and the turn is noticed from the page's own scroll
 * position: Readium reports a new locator only after a 100 ms pause.
 *
 * When the book scrolls instead, taps are left alone, keys scroll by a screen, and chapters change
 * with [changeChapter], always sliding up or down.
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

    /** Opens the chapter after or before this one when scrolling: at its start, or at its end. */
    var openChapter: (forward: Boolean) -> Boolean = { false }
    /** Whether there is a chapter after or before this one. */
    var hasChapter: (forward: Boolean) -> Boolean = { false }

    /** Whether a turn is under way. */
    val changing get() = busy || running != null

    private var running: Animator? = null
    private var busy = false
    /** A tap that landed while a turn was being prepared, by its side; turned as soon as that's done. */
    private var queued: Boolean? = null

    /** The page as it looked when a finger landed on its edge, in case that becomes a tap. */
    private class Shot(val bitmap: Bitmap, val position: Pair<Int, Int>, val at: Long)
    private var early: Deferred<Shot?>? = null

    /** Call when a finger lands anywhere in the window, at [x] pixels across. */
    fun onTouchDown(x: Float) {
        early = null
        if (style == PageTurn.INSTANT || busy || page.width == 0 || navigator.overflow.value.scroll) return
        val edge = maxOf(EDGE_MIN_PX, EDGE_FRACTION * page.width)
        if (x > edge && x < page.width - edge) return
        early = scope.async { shoot() }
    }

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
        if (navigator.overflow.value.scroll) return scrollScreen(forward)
        // Taps landing while a turn is being prepared wait for it rather than turning pages unseen.
        if (busy) {
            queued = right
            return true
        }
        if (style == PageTurn.INSTANT || page.width == 0 || page.height == 0) {
            running?.end()
            return go(forward)
        }
        busy = true
        scope.launch {
            try {
                val ready = early?.await()
                early = null
                // An early snapshot is stale if the page has moved since, or the finger lingered.
                val shot = ready?.takeIf { it.position == position() && SystemClock.uptimeMillis() - it.at < SHOT_LIFE_MS }
                    ?: shoot()
                if (shot == null) {
                    go(forward)
                    return@launch
                }
                snapshot.setImageBitmap(shot.bitmap)
                snapshot.translationX = 0f
                snapshot.alpha = 1f
                snapshot.visibility = View.VISIBLE
                val before = position()
                val locator = navigator.currentLocator.value
                val turned = go(forward) && withTimeoutOrNull(SETTLE_TIMEOUT_MS) {
                    while (position() == before) nextFrame()
                    true
                } == true
                if (!turned) {
                    hideSnapshot() // first or last page: nothing to turn to
                    return@launch
                }
                if (position().first != before.first) {
                    // Another chapter, which may still be loading: Readium reports it once it's in place.
                    withTimeoutOrNull(SETTLE_TIMEOUT_MS) { navigator.currentLocator.first { it != locator } }
                }
                nextFrame() // let the web view draw the new page
                when (style) {
                    PageTurn.SLIDE -> slide(right)
                    PageTurn.EINK -> fadeLikeInk()
                    else -> fade()
                }
            } finally {
                busy = false
                queued?.let {
                    queued = null
                    turn(it)
                }
            }
        }
        return true
    }

    /** Scrolls on or back by most of a screen, or into the next chapter from the edge of this one. */
    private fun scrollScreen(forward: Boolean): Boolean {
        if (atChapterEdge(forward)) {
            if (!changing) {
                dropSnapshot()
                changeChapter(forward)
            }
        } else {
            val by = if (forward) SCREEN_STEP else -SCREEN_STEP
            visibleWebView(page)?.evaluateJavascript("window.scrollBy({ top: window.innerHeight * $by, behavior: 'smooth' })", null)
        }
        return true
    }

    /** Whether a scrolling chapter has no more text in this direction. */
    fun atChapterEdge(forward: Boolean): Boolean =
        visibleWebView(page)?.canScrollVertically(if (forward) 1 else -1) == false

    /** Takes the snapshot for [changeChapter] while the page is still in place, before it is pulled. */
    fun prepareSnapshot() {
        early = scope.async { shoot() }
    }

    fun dropSnapshot() {
        early = null
    }

    /** Slides the next or previous chapter in from below or above, from wherever the page was pulled to. */
    fun changeChapter(forward: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val pulled = page.translationY
                val shot = early?.await() ?: if (pulled == 0f) shoot() else null
                early = null
                if (shot != null) {
                    snapshot.setImageBitmap(shot.bitmap)
                    snapshot.translationY = pulled
                    snapshot.visibility = View.VISIBLE
                }
                val before = navigator.currentLocator.value.href
                if (!openChapter(forward)) {
                    hideSnapshot()
                    page.translationY = 0f
                    return@launch
                }
                // Readium reports the chapter once it has loaded and is in place.
                withTimeoutOrNull(CHAPTER_TIMEOUT_MS) { navigator.currentLocator.first { it.href != before } }
                nextFrame()
                if (shot == null) page.translationY = 0f else slideVertically(forward, pulled)
            } finally {
                busy = false
            }
        }
    }

    private fun slideVertically(forward: Boolean, from: Float) {
        val h = if (forward) page.height.toFloat() else -page.height.toFloat()
        page.translationY = from + h
        play(AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(snapshot, View.TRANSLATION_Y, from, -h),
                ObjectAnimator.ofFloat(page, View.TRANSLATION_Y, from + h, 0f),
            )
            duration = CHAPTER_MS
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
        })
    }

    /** Where the reader is: which chapter's page is in front, and how far it is scrolled. */
    private fun position(): Pair<Int, Int> {
        val pager = page.findViewById<View>(NavigatorR.id.resourcePager) ?: return 0 to 0
        return pager.scrollX to (visibleWebView(pager)?.scrollX ?: 0)
    }

    private fun visibleWebView(view: View): WebView? = when {
        view is WebView -> view.takeIf { it.getGlobalVisibleRect(Rect()) }
        view is ViewGroup -> view.children.firstNotNullOfOrNull(::visibleWebView)
        else -> null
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

    private fun fade() {
        play(ObjectAnimator.ofFloat(snapshot, View.ALPHA, 1f, 0f).apply {
            duration = FADE_MS
            interpolator = DecelerateInterpolator()
        })
    }

    /**
     * Mimics an e-ink panel's partial refresh: the ink moves in a few visible steps rather than
     * smoothly, and a faint ghost of the old page lingers before it clears.
     */
    private fun fadeLikeInk() {
        play(ValueAnimator.ofFloat(0f, INK_MS.toFloat()).apply {
            duration = INK_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                val at = it.animatedValue as Float
                snapshot.alpha = INK_STEPS.last { (from, _) -> at >= from }.second
            }
        })
    }

    private fun play(animator: Animator) {
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                page.translationX = 0f
                page.translationY = 0f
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
        snapshot.translationY = 0f
        snapshot.alpha = 1f
        snapshot.setImageDrawable(null)
    }

    /** Takes the snapshot for a turn, first finishing any turn still playing so its ghost isn't in it. */
    private suspend fun shoot(): Shot? {
        running?.let {
            it.end()
            nextFrame()
            nextFrame()
        }
        val position = position()
        val bitmap = capture() ?: return null
        clean(Canvas(bitmap))
        return Shot(bitmap, position, SystemClock.uptimeMillis())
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

    private suspend fun nextFrame() = suspendCancellableCoroutine { cont -> page.postOnAnimation { cont.resume(Unit) } }

    private companion object {
        const val EDGE_FRACTION = 0.3f
        const val EDGE_MIN_PX = 80f
        const val SETTLE_TIMEOUT_MS = 400L
        const val SHOT_LIFE_MS = 1_000L
        const val SLIDE_MS = 220L
        const val CHAPTER_MS = 320L
        const val CHAPTER_TIMEOUT_MS = 1_500L
        /** How much of the screen a key scrolls by; the rest stays as an overlap to find one's place. */
        const val SCREEN_STEP = 0.9
        const val FADE_MS = 200L
        const val INK_MS = 300L

        /** How much of the old page still shows, from each moment (ms) of an e-ink turn. */
        val INK_STEPS = listOf(0f to 0.6f, 40f to 0.38f, 80f to 0.22f, 130f to 0.13f, 220f to 0.06f)
    }
}
