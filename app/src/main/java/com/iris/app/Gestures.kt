package com.iris.app

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import kotlin.math.abs

/**
 * Pure JVM-testable detector for real-life horizontal hand swipes in normalized [0, 1] space.
 * Returns -1 for a left swipe, +1 for a right swipe, and 0 otherwise.
 */
class SwipeDetector(
    private val minDistance: Float = 0.16f,
    private val minSpeedPerSec: Float = 0.45f,
    private val windowMs: Long = 450L,
    private val maxGapMs: Long = 280L,
    private val minSpanMs: Long = 55L,
    private val cooldownMs: Long = 750L
) {
    private data class Sample(val x: Float, val y: Float, val time: Long)

    private val samples = ArrayDeque<Sample>()
    private var lastTime = Long.MIN_VALUE
    private var cooldownUntil = Long.MIN_VALUE

    fun reset() {
        samples.clear()
        lastTime = Long.MIN_VALUE
        cooldownUntil = Long.MIN_VALUE
    }

    fun feed(x: Float, y: Float, timeMs: Long): Int {
        if (lastTime != Long.MIN_VALUE && timeMs - lastTime > maxGapMs) {
            samples.clear()
        }
        lastTime = timeMs
        if (timeMs < cooldownUntil) return 0

        samples.addLast(Sample(x, y, timeMs))
        while (samples.isNotEmpty() && timeMs - samples.first().time > windowMs) {
            samples.removeFirst()
        }
        if (samples.size < 2) return 0

        for (s in samples) {
            val dt = timeMs - s.time
            if (dt < minSpanMs) continue
            val dx = x - s.x
            val dy = y - s.y
            val speed = abs(dx) / (dt / 1000f)
            if (abs(dx) >= minDistance && speed >= minSpeedPerSec && abs(dx) > abs(dy) * 1.3f) {
                samples.clear()
                cooldownUntil = timeMs + cooldownMs
                return if (dx > 0f) 1 else -1
            }
        }
        return 0
    }
}

/**
 * Detects real-life air hand swipes in front of the camera to dismiss pinned cards.
 * Worker thread only.
 */
class Gestures(context: Context) {
    class Result(
        val handDetected: Boolean,
        val swipeDir: Int = 0,       // -1 = left, +1 = right, 0 = none
        val handX: Float = 0.5f,
        val handY: Float = 0.5f
    )

    private val hands: HandLandmarker? = try {
        HandLandmarker.createFromOptions(
            context,
            HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
                .setRunningMode(RunningMode.VIDEO)
                .setNumHands(1)
                .build()
        )
    } catch (e: Exception) {
        Log.e("IRIS", "Hand model not loaded", e)
        null
    }

    private val swipe = SwipeDetector()
    private var lastVideoTime = -1L
    @Volatile private var closed = false

    fun reset() {
        if (closed) return
        swipe.reset()
        lastVideoTime = -1L
    }

    fun read(image: Bitmap, timeMs: Long): Result {
        if (closed) return Result(handDetected = false)
        val ts = if (timeMs <= lastVideoTime) lastVideoTime + 1 else timeMs
        lastVideoTime = ts
        val found = hands?.detectForVideo(BitmapImageBuilder(image).build(), ts)?.landmarks()
        if (found.isNullOrEmpty()) return Result(handDetected = false)

        val p = found.first()
        // Palm center averaged over wrist and four metacarpophalangeal joints
        val cx = (p[0].x() + p[5].x() + p[9].x() + p[13].x() + p[17].x()) / 5f
        val cy = (p[0].y() + p[5].y() + p[9].y() + p[13].y() + p[17].y()) / 5f
        val dir = swipe.feed(cx, cy, ts)
        return Result(handDetected = true, swipeDir = dir, handX = cx, handY = cy)
    }

    /** Must run after any in-flight [read] call has completed. */
    fun close() {
        if (closed) return
        closed = true
        hands?.close()
        swipe.reset()
        lastVideoTime = -1L
    }
}
