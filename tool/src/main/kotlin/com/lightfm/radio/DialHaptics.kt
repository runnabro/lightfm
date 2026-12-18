package com.lightfm.radio

import android.os.SystemClock
import com.thelightphone.sdk.LightVibrator
import com.thelightphone.sdk.VibrationAmplitude
import kotlin.time.Duration.Companion.milliseconds

internal class DialHaptics(private val vibrator: LightVibrator) {
    var enabled: Boolean = false

    private var lastWheelPulseAtMs = 0L
    private var lastTouchPulseAtMs = 0L

    /**
     * Physical wheel detent. Slow clicks stay at [WHEEL_AMPLITUDE]; a fast spin scales down so
     * overlapping detents don't rumble. Always fires with the detent (no skip).
     */
    fun pulseWheel() {
        lastWheelPulseAtMs = pulse(
            lastPulseAtMs = lastWheelPulseAtMs,
            durationMs = WHEEL_TICK_MS,
            maxAmplitude = WHEEL_AMPLITUDE,
            minAmplitude = WHEEL_FAST_AMPLITUDE,
            skipIfFasterThanMs = 0L,
        )
    }

    /**
     * Touch / fling. Slow and medium drags keep a strong per-channel tick; fast flings skip ticks
     * closer than [TOUCH_MIN_TICK_GAP_MS] and drop amplitude so the band doesn't buzz.
     */
    fun pulseTouch() {
        lastTouchPulseAtMs = pulse(
            lastPulseAtMs = lastTouchPulseAtMs,
            durationMs = TOUCH_TICK_MS,
            maxAmplitude = TOUCH_AMPLITUDE,
            minAmplitude = TOUCH_FAST_AMPLITUDE,
            skipIfFasterThanMs = TOUCH_MIN_TICK_GAP_MS,
        )
    }

    /** @return updated last-pulse timestamp (unchanged when the tick is skipped). */
    private fun pulse(
        lastPulseAtMs: Long,
        durationMs: Long,
        maxAmplitude: Int,
        minAmplitude: Int,
        skipIfFasterThanMs: Long,
    ): Long {
        if (!enabled) return lastPulseAtMs
        val now = SystemClock.uptimeMillis()
        val gap = if (lastPulseAtMs == 0L) Long.MAX_VALUE else now - lastPulseAtMs
        if (skipIfFasterThanMs > 0L && gap < skipIfFasterThanMs) return lastPulseAtMs
        if (gap < durationMs) vibrator.cancel()
        vibrator.vibrate(
            durationMs.milliseconds,
            VibrationAmplitude(scaledAmplitude(gap, minAmplitude, maxAmplitude)),
        )
        return now
    }

    private companion object {
        const val FULL_AMPLITUDE_GAP_MS = 80L
        const val TOUCH_AMPLITUDE = 235
        const val TOUCH_FAST_AMPLITUDE = 110
        const val TOUCH_MIN_TICK_GAP_MS = 32L
        const val TOUCH_TICK_MS = 36L
        const val WHEEL_AMPLITUDE = 215
        const val WHEEL_FAST_AMPLITUDE = 100
        const val WHEEL_TICK_MS = 38L

        fun scaledAmplitude(gapMs: Long, minAmplitude: Int, maxAmplitude: Int): Int {
            if (gapMs >= FULL_AMPLITUDE_GAP_MS) return maxAmplitude
            if (gapMs <= 0L) return minAmplitude
            val t = gapMs.toFloat() / FULL_AMPLITUDE_GAP_MS
            return (minAmplitude + (maxAmplitude - minAmplitude) * t).toInt()
        }
    }
}
