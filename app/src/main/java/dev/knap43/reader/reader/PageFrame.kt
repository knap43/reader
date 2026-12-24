package dev.knap43.reader.reader

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Holds the EPUB page, and can keep sideways swipes from changing chapter.
 *
 * Readium changes chapter in a scrolling book as a sideways drag is let go, so only the letting go
 * is withheld: until then the drag still reaches the page, where it can pan a wide table.
 */
class PageFrame(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {

    /** Asked as the finger lifts: whether a sideways swipe should do nothing. */
    var ignoreSwipes: () -> Boolean = { false }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var sideways = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = ev.x
                sideways = false
            }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - startX) > slop) sideways = true
            MotionEvent.ACTION_UP -> if (sideways && ignoreSwipes()) ev.action = MotionEvent.ACTION_CANCEL
        }
        return super.dispatchTouchEvent(ev)
    }
}
