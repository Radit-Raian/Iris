package com.iris.app

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import kotlin.math.*

/**
 * Iri's signature visual identity: an animated blooming iris flower/orb with three
 * harmonic rings and expressive blinking eyes.
 */
class IriView(context: Context) : View(context) {
    enum class State { IDLE, LISTENING, THINKING, SPEAKING }

    var state = State.IDLE
    var level = 0f                // microphone loudness, 0 to 1
    private var smooth = 0f
    private val dp = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        val t = SystemClock.uptimeMillis() / 1000f
        val target = when (state) {
            State.IDLE -> 0.08f
            State.LISTENING -> 0.20f + level
            State.THINKING -> 0.42f
            State.SPEAKING -> 0.36f + 0.5f * abs(sin(t * 9f) * sin(t * 3.7f))
        }
        smooth += (target - smooth) * 0.25f
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(cx, cy) * 0.56f
        drawFlowerOrb(canvas, cx, cy, radius, dp, t, smooth, state, showEyes = true)
        postInvalidateOnAnimation()
    }

    companion object {
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        }
        private val solid = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val ringColours = intArrayOf(
            Color.rgb(60, 230, 255),
            Color.rgb(190, 80, 255),
            Color.rgb(255, 205, 60)
        )
        /**
         * Renders Iri's animated flower/orb at ([cx], [cy]) with core radius [radius].
         * Call on the Android UI thread.
         */
        fun drawFlowerOrb(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            radius: Float,
            dp: Float,
            t: Float,
            smooth: Float = 0.12f,
            state: State = State.IDLE,
            showEyes: Boolean = true
        ) {
            // Inner orb core
            solid.color = Color.argb(175, 18, 12, 26)
            canvas.drawCircle(cx, cy, radius, solid)

            // Three harmonic glowing rings
            ring.strokeWidth = max(1.4f * dp, radius * 0.11f)
            val wobbleSpeed = if (state == State.THINKING) 5f else 1.8f
            ringColours.forEachIndexed { i, colour ->
                ring.color = colour
                path.reset()
                for (step in 0..48) {
                    val a = step / 48f * 2f * PI.toFloat()
                    val wobble = sin(3f * a + t * wobbleSpeed + i * 2.1f * smooth) * 0.6f +
                        sin(5f * a - t * wobbleSpeed * 1.3f + i * 4f * smooth) * 0.4f
                    val r = radius * (1f + wobble * (0.03f + smooth * 0.18f))
                    val x = cx + cos(a) * r
                    val y = cy + sin(a) * r
                    if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                canvas.drawPath(path, ring)
            }

            if (showEyes) {
                val blink = if (t % 4f < 0.12f) 0.15f else 1f
                val eyeH = radius * 0.34f * blink
                val eyeW = max(1.5f, radius * 0.13f)
                solid.color = Color.WHITE
                for (side in intArrayOf(-1, 1)) {
                    val x = cx + side * radius * 0.24f
                    canvas.drawRoundRect(
                        x - eyeW / 2, cy - eyeH / 2,
                        x + eyeW / 2, cy + eyeH / 2,
                        eyeW / 2, eyeW / 2, solid
                    )
                }
            } else {
                solid.color = Theme.gold
                canvas.drawCircle(cx, cy, radius * 0.24f, solid)
            }
        }
    }
}
