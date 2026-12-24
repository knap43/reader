package dev.knap43.reader.reader

import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.runtime.mutableStateOf
import kotlin.math.abs

/**
 * Opens the next or previous chapter when a scrolling EPUB is pulled past its end or its start.
 *
 * Readium scrolls one chapter at a time, and by itself changes chapter only on a sideways swipe,
 * which [PageFrame] withholds. It takes any short drag that strays a little sideways for such a swipe, so a drag that sets out
 * up or down is also kept perfectly vertical here.
 */
internal class ChapterPull(private val page: View, private val turner: PageTurner) {

    /** A pull under way: toward which chapter, and whether letting go now would open it. */
    data class Pull(val forward: Boolean, val armed: Boolean)

    val pull = mutableStateOf<Pull?>(null)

    private val slop = ViewConfiguration.get(page.context).scaledTouchSlop
    private val threshold = THRESHOLD_DP * page.resources.displayMetrics.density

    private var startX = 0f
    private var startY = 0f
    private var lastY = 0f
    /** Whether the drag set out vertically; null until it has moved far enough to tell. */
    private var vertical: Boolean? = null
    private var allowed = false
    /** The rest of this gesture is ignored: its pull has ended. */
    private var spent = false
    /** Where the finger was when the chapter ran out under it, and in which direction. */
    private var edgeY: Float? = null
    private var forward = true

    /**
     * Handles a touch on the window, handing it on through [pass] unless it is part of a pull.
     * [pullable] is read as the finger lands; while [selecting] text, touches are left alone.
     */
    fun dispatch(ev: MotionEvent, selecting: Boolean, pullable: Boolean, pass: (MotionEvent) -> Boolean): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            startX = ev.x
            startY = ev.y
            lastY = ev.y
            vertical = null
            edgeY = null
            spent = false
            allowed = pullable && !turner.changing
        }
        if (spent) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (!selecting) {
                val dx = abs(ev.x - startX)
                val dy = abs(ev.y - startY)
                if (vertical == null && maxOf(dx, dy) > slop) vertical = dy >= dx
                if (vertical == true && allowed && track(ev.y)) return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                allowed = false
                if (pull.value != null) return end(ev, open = false, pass)
            }
            MotionEvent.ACTION_UP -> pull.value?.let { return end(ev, open = it.armed, pass) }
            MotionEvent.ACTION_CANCEL -> if (pull.value != null) return end(ev, open = false, pass)
        }
        if (vertical == true && !selecting && ev.pointerCount == 1) ev.offsetLocation(startX - ev.x, 0f)
        return pass(ev)
    }

    /** Follows the finger; true while it is pulling the page rather than scrolling it. */
    private fun track(y: Float): Boolean {
        val moved = y - lastY
        lastY = y
        val edge = edgeY
        if (edge == null) {
            if (moved == 0f) return false
            forward = moved < 0
            if (turner.atChapterEdge(forward) && turner.hasChapter(forward)) edgeY = y
            return false
        }
        val pulled = if (forward) edge - y else y - edge
        if (pulled <= slop) {
            if (pulled < 0) edgeY = null
            if (pull.value != null) {
                pull.value = null
                page.translationY = 0f
                turner.dropSnapshot()
            }
            return false
        }
        if (pull.value == null) {
            page.animate().cancel()
            page.translationY = 0f
            turner.prepareSnapshot()
        }
        val armed = pulled - slop > threshold
        if (armed && pull.value?.armed != true) page.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        pull.value = Pull(forward, armed)
        val offset = (pulled - slop) * RESISTANCE
        page.translationY = if (forward) -offset else offset
        return true
    }

    private fun end(ev: MotionEvent, open: Boolean, pass: (MotionEvent) -> Boolean): Boolean {
        spent = true
        pull.value = null
        // The page saw the finger land, but must not take its lifting for a tap or a fling.
        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
        pass(cancel)
        cancel.recycle()
        if (open) {
            turner.changeChapter(forward)
        } else {
            turner.dropSnapshot()
            page.animate().translationY(0f).setDuration(RETURN_MS)
        }
        return true
    }

    private companion object {
        /** How far past the edge the finger must travel to change chapter. */
        const val THRESHOLD_DP = 88
        const val RESISTANCE = 0.4f
        const val RETURN_MS = 180L
    }
}
