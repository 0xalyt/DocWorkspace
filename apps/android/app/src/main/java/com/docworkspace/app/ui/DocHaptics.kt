package com.docworkspace.app.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView

/**
 * One haptic vocabulary for the whole app.
 *
 * The rule is the same one Apple applies to the Taptic Engine: a haptic is a
 * confirmation of a state change, never decoration. Nothing here fires on a
 * plain press; presses are confirmed by the surface itself. A tick marks a
 * selection moving, a success marks the PC taking the bytes, a warning marks a
 * destructive choice, and nothing at all marks the hundred ordinary taps a
 * person makes while reading.
 *
 * Everything is routed through [View.performHapticFeedback], so the system's own
 * "touch feedback" setting, Do Not Disturb and the device's haptic strength all
 * still apply. This class never decides to vibrate on its own.
 */
object DocHaptics {

    private var view: View? = null

    /** Bound once by the app root; the controller can then ask for feedback. */
    fun bind(target: View?) {
        view = target
    }

    fun unbind(target: View?) {
        if (view === target) view = null
    }

    /**
     * Light tick: a tab changed, a chip was picked, a toggle moved. This is the
     * same weight Android uses for a text cursor step, which is the closest
     * thing to iOS's `UISelectionFeedbackGenerator`.
     */
    fun tick() = perform(HapticFeedbackConstants.CLOCK_TICK)

    /** The PC confirmed the bytes. */
    fun success() = perform(HapticFeedbackConstants.CONFIRM)

    /** A refusal, or a destructive choice being confirmed. */
    fun warning() = perform(HapticFeedbackConstants.REJECT)

    /** A long press resolved into a context action. */
    fun contextPress() = perform(HapticFeedbackConstants.LONG_PRESS)

    private fun perform(constant: Int) {
        val target = view ?: return
        // CONFIRM/REJECT/CLOCK_TICK landed in API 30; below that the only honest
        // option is a single long-press tick rather than nothing at all.
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            constant
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        target.performHapticFeedback(resolved)
    }
}

/**
 * Keeps [DocHaptics] pointed at the view that is actually on screen. Placed once,
 * at the root, so a configuration change re-binds rather than leaking the old
 * window.
 */
@Composable
fun BindDocHaptics() {
    val view = LocalView.current
    DisposableEffect(view) {
        DocHaptics.bind(view)
        onDispose { DocHaptics.unbind(view) }
    }
}
