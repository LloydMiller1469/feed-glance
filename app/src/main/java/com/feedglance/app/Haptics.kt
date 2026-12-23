package com.feedglance.app

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

/** Small, quiet taps that confirm something happened. They follow the phone's touch-feedback setting. */
object Haptics {
    /** A light tick: a swipe has gone far enough to act, a pull is far enough to refresh. */
    fun tick(v: View) {
        v.performHapticFeedback(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK)
    }

    /** One firm tap: an action landed (mark all read, saved, pinned). */
    fun confirm(v: View) {
        v.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK)
    }
}
