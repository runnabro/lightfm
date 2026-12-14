package com.lightfm.radio

import android.os.SystemClock
import com.thelightphone.sdk.LightVibrator
import com.thelightphone.sdk.VibrationAmplitude
import kotlin.time.Duration.Companion.milliseconds

internal class DialHaptics(private val vibrator: LightVibrator) {
    var enabled: Boolean = false

    private var lastWheelPulseAtMs = 0L

    /** Physical wheel detent — softer than [click] so fast spins don't thump. */
    fun pulseWheel() {
        if (!enabled) return
        val now = SystemClock.uptimeMillis()
        if (now - lastWheelPulseAtMs < WHEEL_RAPID_TICK_GAP_MS) vibrator.cancel()
        lastWheelPulseAtMs = now
        vibrator.vibrate(WHEEL_TICK_MS.milliseconds, VibrationAmplitude(WHEEL_AMPLITUDE))
    }

    /** Touch / fling — same duration family as wheel but a bit stronger so slow drags read clearly. */
    fun pulseTouch() {
        if (!enabled) return
        vibrator.vibrate(TOUCH_TICK_MS.milliseconds, VibrationAmplitude(TOUCH_AMPLITUDE))
    }

    private companion object {
        const val WHEEL_RAPID_TICK_GAP_MS = 40L
        const val WHEEL_TICK_MS = 38L
        const val WHEEL_AMPLITUDE = 215
        const val TOUCH_TICK_MS = 36L
        const val TOUCH_AMPLITUDE = 235
    }
}