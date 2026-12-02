package com.randyflix

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Differences between the Fire TV app and the phone app (the "phone" build flavor).
 *
 * The phone app reuses every TV screen as-is:
 * - It is held sideways and **scaled to fit**: each screen is laid out as if the phone's short
 *   side were [DESIGN_SHORT_SIDE_DP] (the TV's 540dp), so nothing is cut off on any phone.
 * - It runs **full screen** (status and navigation bars hidden; swipe from an edge to see them).
 * - **Touch stands in for the remote:** a tap selects as usual; a long-press on a tile or row
 *   highlights it and presses ☰ (the same menus as the remote's ☰ button); a ☰ button in the top
 *   bar and in the players does the same for the whole screen.
 * - No screen saver (it only wakes on remote buttons, and the phone should sleep normally).
 *
 * On the Fire TV every function here does nothing.
 */
object Device {
    val isPhone: Boolean = BuildConfig.PHONE

    /** The TV screens were designed for 960 x 540dp. */
    const val DESIGN_SHORT_SIDE_DP = 540

    // ------------------------------------------------------------------ scaling

    /** Use in every activity's attachBaseContext: scales the phone's screen to the TV design size. */
    fun wrap(base: Context): Context {
        if (!isPhone) return base
        return try {
            val wm = base.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val real = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(real)
            val shortPx = minOf(real.widthPixels, real.heightPixels)
            val longPx = maxOf(real.widthPixels, real.heightPixels)
            if (shortPx <= 0) return base
            val density = shortPx.toFloat() / DESIGN_SHORT_SIDE_DP
            val config = Configuration(base.resources.configuration)
            config.densityDpi = (density * DisplayMetrics.DENSITY_DEFAULT).roundToInt()
            config.fontScale = 1f                     // the phone's text-size setting would break the fit
            config.screenHeightDp = DESIGN_SHORT_SIDE_DP
            config.screenWidthDp = (longPx / density).toInt()
            config.smallestScreenWidthDp = DESIGN_SHORT_SIDE_DP
            base.createConfigurationContext(config)
        } catch (_: Exception) {
            base
        }
    }

    // ------------------------------------------------------------------ full screen

    /** Call from onResume and onWindowFocusChanged(true). */
    fun fullScreen(activity: Activity) {
        if (!isPhone) return
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    // ------------------------------------------------------------------ ☰ by touch

    /** Presses the remote's ☰ button on [activity] (whatever is highlighted gets the menu). */
    fun pressMenu(activity: Activity) {
        val now = android.os.SystemClock.uptimeMillis()
        activity.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU, 0))
        activity.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU, 0))
    }

    /** A round "☰" button; tapping it presses ☰. */
    fun menuButton(activity: Activity): TextView = TextView(activity).apply {
        text = "☰"
        textSize = 24f
        gravity = Gravity.CENTER
        setTextColor(0xFFFFFFFF.toInt())
        setBackgroundResource(R.drawable.menu_button_bg)
        contentDescription = "Menu"
        isFocusable = false
        setOnClickListener { pressMenu(activity) }
    }

    /**
     * Adds a ☰ button to a corner ([gravity]) of a full-screen player. Returns it so the player can
     * show it only while its controls are showing. Null on the Fire TV.
     */
    fun addPlayerMenuButton(activity: Activity, gravity: Int = Gravity.TOP or Gravity.START): View? {
        if (!isPhone) return null
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        val size = (56 * activity.resources.displayMetrics.density).roundToInt()
        val margin = (20 * activity.resources.displayMetrics.density).roundToInt()
        val button = menuButton(activity)
        root.addView(button, FrameLayout.LayoutParams(size, size, gravity).apply {
            topMargin = margin
            marginStart = margin
            marginEnd = margin
        })
        return button
    }

    /**
     * Long-press anywhere on a tile or row = highlight it and press ☰. Views with a long-press of
     * their own (e.g. episode rows: mark watched) keep theirs. Feed it every touch event first.
     */
    class LongPressMenu(private val activity: Activity) {
        private val handler = Handler(Looper.getMainLooper())
        private val slop = ViewConfiguration.get(activity).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var target: View? = null
        private var fired = false

        private val fire = Runnable {
            val view = target ?: return@Runnable
            fired = true
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            val wasFocusable = view.isFocusableInTouchMode
            view.isFocusableInTouchMode = true
            view.requestFocus()
            pressMenu(activity)
            // Let the menu read the highlighted item first, then put the view back as it was.
            if (!wasFocusable) view.postDelayed({ view.isFocusableInTouchMode = false }, 1000)
        }

        /** Returns true if the event must go no further (the touch that opened a menu). */
        fun onTouch(event: MotionEvent): Boolean {
            if (!isPhone) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fired = false
                    downX = event.rawX
                    downY = event.rawY
                    target = findTarget(activity.window.decorView, event.rawX.toInt(), event.rawY.toInt())
                    if (target != null) handler.postDelayed(fire, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE ->
                    if (hypot(event.rawX - downX, event.rawY - downY) > slop) handler.removeCallbacks(fire)
                MotionEvent.ACTION_POINTER_DOWN -> handler.removeCallbacks(fire)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(fire)
                    target = null
                    if (fired) {
                        fired = false
                        return true
                    }
                }
            }
            return fired
        }

        /**
         * The tile or row under the finger: the innermost focusable view there, or null when the
         * touch is on something with its own long-press (or nothing a menu could be about).
         */
        private fun findTarget(root: View, x: Int, y: Int): View? {
            var hit: View? = null
            var view: View? = root
            val loc = IntArray(2)
            // Walk down to the innermost visible view under the point.
            while (view is ViewGroup) {
                var next: View? = null
                for (i in view.childCount - 1 downTo 0) {
                    val child = view.getChildAt(i)
                    if (child.visibility != View.VISIBLE) continue
                    child.getLocationOnScreen(loc)
                    if (x >= loc[0] && x < loc[0] + child.width && y >= loc[1] && y < loc[1] + child.height) {
                        next = child
                        break
                    }
                }
                if (next == null) break
                view = next
            }
            // Walk back up to the nearest focusable view (the tile or row itself).
            var v: View? = view
            while (v != null) {
                if (v.isLongClickable) return null
                if (v.isFocusable && v.isClickable && hit == null) hit = v
                v = v.parent as? View
            }
            return hit
        }
    }
}
