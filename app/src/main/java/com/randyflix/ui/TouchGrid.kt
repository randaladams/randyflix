package com.randyflix.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.leanback.widget.BaseGridView
import androidx.leanback.widget.ListRowPresenter
import androidx.leanback.widget.RowPresenter
import androidx.leanback.widget.VerticalGridView
import androidx.recyclerview.widget.RecyclerView
import com.randyflix.Device
import kotlin.math.abs

/**
 * Makes Leanback's grids behave under a finger (phone app only; on the Fire TV this does nothing).
 * Leanback expects a remote, which causes two problems with touch:
 *
 * - A grid with several columns can be dragged sideways without limit, off the screen.
 *   [attach] with lockSideways keeps drags vertical.
 * - Every layout (a poster arriving is enough) scrolls back to the highlighted tile, and dragging
 *   doesn't move the highlight, so the screen jumps back to the start. From the first drag on, the
 *   grid stops doing that, and the highlight follows to a tile that's in view. (That also lets
 *   Leanback recycle the tiles above: it keeps everything between the highlight and the screen.)
 *
 * If the first item changes size, Leanback also rebuilds the list from its start; [HoldPlace] puts
 * it back where it was.
 */
@SuppressLint("RestrictedApi")   // setFocusScrollStrategy
object TouchGrid {
    fun attach(grid: BaseGridView, lockSideways: Boolean = false) {
        if (!Device.isPhone) return
        grid.addOnScrollListener(FollowFinger(grid))
        HoldPlace(grid).let {
            grid.addOnScrollListener(it)
            grid.addOnLayoutChangeListener(it)
        }
        if (lockSideways) grid.setOnTouchInterceptListener(SidewaysLock(grid))
    }

    /** Back to Leanback's own positioning: before going to the top or showing a different list. */
    fun reset(grid: BaseGridView?) {
        if (!Device.isPhone || grid == null) return
        grid.stopScroll()
        grid.setFocusScrollStrategy(BaseGridView.FOCUS_SCROLL_ALIGNED)
    }

    private class FollowFinger(private val grid: BaseGridView) : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            when (newState) {
                RecyclerView.SCROLL_STATE_DRAGGING ->
                    if (grid.focusScrollStrategy == BaseGridView.FOCUS_SCROLL_ITEM) follow()   // flick after flick
                    else grid.setFocusScrollStrategy(BaseGridView.FOCUS_SCROLL_ITEM)
                // After this frame, so a layout that's waiting is done first.
                RecyclerView.SCROLL_STATE_IDLE -> grid.post { if (grid.scrollState == RecyclerView.SCROLL_STATE_IDLE) follow() }
            }
        }

        /** Moves the highlight to the first tile that's completely in view, unless it's on one already. */
        private fun follow() {
            if (grid.focusScrollStrategy != BaseGridView.FOCUS_SCROLL_ITEM) return
            // While a layout is waiting, selecting would make Leanback lay everything out again and jump.
            if (grid.isLayoutRequested) return
            var first = RecyclerView.NO_POSITION
            for (i in 0 until grid.childCount) {
                val child = grid.getChildAt(i)
                if (!inView(child)) continue
                val position = grid.getChildAdapterPosition(child)
                if (position == RecyclerView.NO_POSITION) continue
                if (position == grid.selectedPosition) return
                if (first == RecyclerView.NO_POSITION || position < first) first = position
            }
            if (first != RecyclerView.NO_POSITION) grid.selectedPosition = first
        }

        private fun inView(v: View) =
            v.left >= grid.paddingLeft && v.right <= grid.width - grid.paddingRight &&
                v.top >= grid.paddingTop && v.bottom <= grid.height - grid.paddingBottom
    }

    /**
     * After a drag, a layout must not move what's on the screen: remembers where the first visible
     * item was at the last scroll, and scrolls it back there if a layout moved it.
     */
    private class HoldPlace(private val grid: BaseGridView) :
        RecyclerView.OnScrollListener(), View.OnLayoutChangeListener {
        private val vertical = grid is VerticalGridView
        private var position = RecyclerView.NO_POSITION
        private var edge = 0

        private fun start(v: View) = if (vertical) v.top else v.left
        private fun end(v: View) = if (vertical) v.bottom else v.right

        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dx == 0 && dy == 0) return   // a layout, not a scroll
            position = RecyclerView.NO_POSITION
            for (i in 0 until grid.childCount) {
                val child = grid.getChildAt(i)
                if (end(child) <= 0) continue
                val at = grid.getChildAdapterPosition(child)
                if (at == RecyclerView.NO_POSITION) continue
                if (position == RecyclerView.NO_POSITION || at < position) {
                    position = at
                    edge = start(child)
                }
            }
        }

        override fun onLayoutChange(
            v: View, left: Int, top: Int, right: Int, bottom: Int,
            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
        ) {
            if (position == RecyclerView.NO_POSITION) return
            val resized = right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop
            if (resized || grid.focusScrollStrategy != BaseGridView.FOCUS_SCROLL_ITEM) {
                position = RecyclerView.NO_POSITION   // a different list, or the screen changed size
                return
            }
            val child = grid.findViewHolderForAdapterPosition(position)?.itemView ?: return
            val moved = start(child) - edge
            if (moved == 0) return
            if (vertical) grid.scrollBy(0, moved) else grid.scrollBy(moved, 0)
        }
    }

    /**
     * Passes the first finger on to the grid with its sideways position held where it went down.
     * A sideways swipe then does nothing (and isn't taken for a tap).
     */
    private class SidewaysLock(private val grid: BaseGridView) : BaseGridView.OnTouchInterceptListener {
        private val slop = ViewConfiguration.get(grid.context).scaledTouchSlop
        private var passing = false
        private var finger = MotionEvent.INVALID_POINTER_ID
        private var downX = 0f
        private var downY = 0f
        private var sideways = false
        private var upDown = false

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (passing) return false   // our own copy, on its way to the grid
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    finger = event.getPointerId(0)
                    downX = event.x
                    downY = event.y
                    sideways = false
                    upDown = false
                    pass(event, MotionEvent.ACTION_DOWN, downY)
                }
                MotionEvent.ACTION_MOVE -> {
                    val i = event.findPointerIndex(finger)
                    if (i >= 0) {
                        track(event, i)
                        pass(event, MotionEvent.ACTION_MOVE, event.getY(i))
                    }
                }
                MotionEvent.ACTION_POINTER_UP ->
                    if (event.getPointerId(event.actionIndex) == finger) end(event, event.actionIndex)
                MotionEvent.ACTION_UP -> {
                    val i = event.findPointerIndex(finger)
                    if (i >= 0) end(event, i)
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (finger != MotionEvent.INVALID_POINTER_ID) pass(event, MotionEvent.ACTION_CANCEL, downY)
                    finger = MotionEvent.INVALID_POINTER_ID
                }
            }
            return true
        }

        private fun track(event: MotionEvent, i: Int) {
            if (abs(event.getX(i) - downX) > slop) sideways = true
            if (abs(event.getY(i) - downY) > slop) upDown = true
        }

        private fun end(event: MotionEvent, i: Int) {
            track(event, i)
            pass(event, if (sideways && !upDown) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, event.getY(i))
            finger = MotionEvent.INVALID_POINTER_ID
        }

        private fun pass(event: MotionEvent, action: Int, y: Float) {
            val copy = MotionEvent.obtain(event.downTime, event.eventTime, action, downX, y, event.metaState)
            copy.source = event.source
            passing = true
            try {
                grid.dispatchTouchEvent(copy)
            } finally {
                passing = false
                copy.recycle()
            }
        }
    }
}

/** The home screen's rows, with [TouchGrid] on the list of rows and on each row. */
class TouchRowPresenter : ListRowPresenter() {
    /** The list of rows, once it has made its first row. */
    var list: VerticalGridView? = null
        private set

    override fun createRowViewHolder(parent: ViewGroup): RowPresenter.ViewHolder {
        if (Device.isPhone && parent is VerticalGridView && parent !== list) {
            list = parent
            TouchGrid.attach(parent)
            parent.setItemViewCacheSize(8)   // rows scrolled out of view keep their sideways position
        }
        val holder = super.createRowViewHolder(parent)
        (holder as? ListRowPresenter.ViewHolder)?.let { TouchGrid.attach(it.gridView) }
        return holder
    }

    override fun onBindRowViewHolder(holder: RowPresenter.ViewHolder, item: Any) {
        (holder as? ListRowPresenter.ViewHolder)?.let { TouchGrid.reset(it.gridView) }   // a reused row starts at its beginning
        super.onBindRowViewHolder(holder, item)
    }

    override fun onRowViewSelected(holder: RowPresenter.ViewHolder, selected: Boolean) {
        super.onRowViewSelected(holder, selected)
        evenPadding(holder)
    }

    override fun onRowViewExpanded(holder: RowPresenter.ViewHolder, expanded: Boolean) {
        super.onRowViewExpanded(holder, expanded)
        evenPadding(holder)
    }

    /**
     * Leanback pads the highlighted row more than the others. On the phone that made the list jump to
     * the top each time the highlight changed rows (a first row that changes height gets the whole
     * list rebuilt from the start), so there every row keeps the same height.
     */
    private fun evenPadding(holder: RowPresenter.ViewHolder) {
        if (!Device.isPhone) return
        val grid = (holder as? ListRowPresenter.ViewHolder)?.gridView ?: return
        grid.setPadding(grid.paddingLeft, Format.dp(grid.context, 12), grid.paddingRight, Format.dp(grid.context, 28))
    }
}
