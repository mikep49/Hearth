package dev.hearth.casaos.ui.lock

import android.app.Activity
import android.os.Looper
import android.os.MessageQueue
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inspector.WindowInspector

/** What [LockedWindows] needs of a window. An interface so it can be tested without Android. */
internal interface OpenWindow {
    /** Names this window to the ones that belong to it, such as a menu opened from a dialog. Null until it's first laid out. */
    val token: Any?

    /** The [token] of the window this one belongs to, or for an activity and its dialogs, the activity's own. */
    val parentToken: Any?

    var visible: Boolean
}

/**
 * Keeps every window over an activity's [main] one out of sight while something in the activity is locked.
 *
 * A lock screen is drawn in the main window, and Android shows dialogs, sheets, menus and popups as windows of
 * their own above that, where they'd stay in sight and in use. Android offers no way to put the lock screen over
 * windows that open later, so they are hidden instead, the way [android.app.Dialog.hide] does it: a hidden window
 * gets no touches or keys, and screen readers don't find it. It stays open, and comes back as it was left.
 *
 * It goes by the windows that are there, not by who opened them, so a web page's own dialogs are hidden too.
 * [open] lists the app's windows, oldest first. [watch] is called with true when [check] has to be called
 * whenever a window may have opened, and with false when that's no longer needed.
 */
internal class LockedWindows(
    private val main: OpenWindow,
    private val open: () -> List<OpenWindow>,
    private val watch: (Boolean) -> Unit,
) {
    /** The gates that are locked now: Hearth's own, a part's, or both. */
    private val gates = mutableSetOf<Any>()

    /** The windows hidden here, to show again. One that was hidden already isn't among them. */
    private val hidden = mutableSetOf<OpenWindow>()

    fun lock(gate: Any) {
        val first = gates.isEmpty()
        gates += gate
        check()
        if (first) watch(true)
    }

    /** Shows the windows again, once no other gate is locked. */
    fun unlock(gate: Any) {
        if (!gates.remove(gate) || gates.isNotEmpty()) return
        watch(false)
        hidden.forEach { it.visible = true }
        hidden.clear()
    }

    /** Hides what opened, or was shown again, since the last time. */
    fun check() {
        if (gates.isEmpty()) return
        windowsOver(main, open()).forEach {
            if (it.visible) {
                it.visible = false
                hidden += it
            }
        }
    }
}

/**
 * The windows among [open], which has the oldest first, that belong to the same activity as [main]: its dialogs,
 * and the menus and popups of [main] and of those dialogs. Another activity's windows aren't among them, nor
 * are toasts.
 */
internal fun windowsOver(main: OpenWindow, open: List<OpenWindow>): List<OpenWindow> {
    val tokens = listOfNotNull(main.parentToken, main.token).toMutableSet()
    return open.filter { window ->
        val parent = window.parentToken
        val over = window != main && parent != null && parent in tokens
        if (over) window.token?.let { tokens += it }
        over
    }
}

/**
 * A real window, by the view at its root. Two of these are equal when they're for the same window.
 *
 * Hiding the view should be enough, but Android 10 can miss that while it's still bringing Hearth to the front,
 * and leave the window on the screen and in use. So the window is also made see-through and closed to touches and
 * keys, which it does take in.
 */
private data class RootView(val view: View) : OpenWindow {
    /** The window's own alpha and [Closed] flags from before it was hidden here. */
    private var before: Pair<Float, Int>? = null

    override val token: Any? get() = view.windowToken
    override val parentToken: Any? get() = (view.layoutParams as? WindowManager.LayoutParams)?.token
    override var visible: Boolean
        get() = view.visibility == View.VISIBLE
        set(value) {
            view.visibility = if (value) View.VISIBLE else View.GONE
            val params = view.layoutParams as? WindowManager.LayoutParams ?: return
            if (value) {
                val (alpha, flags) = before ?: return
                before = null
                params.alpha = alpha
                params.flags = params.flags and Closed.inv() or flags
            } else {
                before = params.alpha to (params.flags and Closed)
                params.alpha = 0f
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv() or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            }
            try {
                view.context.getSystemService(WindowManager::class.java).updateViewLayout(view, params)
            } catch (_: IllegalArgumentException) {
                // It has closed in the meantime.
            }
        }

    private companion object {
        /** What decides whether a window gets touches and keys, and darkens what's behind it. */
        const val Closed = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_DIM_BEHIND
    }
}

/** The windows over [activity]'s own. For the main thread only, like the windows themselves. */
internal fun lockedWindows(activity: Activity): LockedWindows {
    val decor = activity.window.decorView
    lateinit var windows: LockedWindows
    // Android doesn't say when a window opens, so while locked this looks again at the two moments that follow
    // one. Before the main window draws: a dialog that comes back when the screen is recreated is hidden before
    // it's ever shown. And whenever the main thread runs out of work: that catches everything else, a web page's
    // dialogs too, right after it opened, and unlike a timer it doesn't keep the phone busy.
    val onDraw = ViewTreeObserver.OnPreDrawListener {
        windows.check()
        true
    }
    val onIdle = MessageQueue.IdleHandler {
        windows.check()
        true
    }
    windows = LockedWindows(
        main = RootView(decor),
        open = { WindowInspector.getGlobalWindowViews().map { RootView(it) } },
        watch = { on ->
            val queue = Looper.getMainLooper().queue
            if (on) {
                decor.viewTreeObserver.addOnPreDrawListener(onDraw)
                queue.addIdleHandler(onIdle)
            } else {
                decor.viewTreeObserver.removeOnPreDrawListener(onDraw)
                queue.removeIdleHandler(onIdle)
            }
        },
    )
    return windows
}
