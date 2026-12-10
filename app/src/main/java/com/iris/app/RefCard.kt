package com.iris.app

import android.graphics.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The card and Iri styling measured from the reference capture (frames 12-40):
 * rainbow border while a card is being made, topic-coloured border once it is ready, white
 * corner brackets on the photo, small centred body text with hashtags, and the right-hand
 * icon column (avatar, heart, chat, share, close). Drawn in a 110 x 157 local space.
 */
object RefCard {
    class Icons(val heart: RectF, val chat: RectF, val share: RectF, val close: RectF)

    private const val W = 110f
    private const val H_READY = 157f
    const val H_LOADING = 112f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val photoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            1.08f, 0f, 0f, 0f, 9f,
            0f, 1.08f, 0f, 0f, 9f,
            0f, 0f, 1.08f, 0f, 9f,
            0f, 0f, 0f, 1f, 0f
        )))
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    /** [r] is the card rectangle on screen. Ready cards use the full 110:157 shape. */
    fun draw(
        canvas: Canvas, r: RectF, ready: Boolean, colour: Int, photo: Bitmap?,
        body: String, tags: String, saved: Boolean, t: Float, medium: Typeface, alpha: Float = 1f
    ): Icons {
        val h = if (ready) H_READY else H_LOADING
        val sx = r.width() / W
        val sy = r.height() / h
        canvas.save()
        canvas.translate(r.left, r.top)
        canvas.scale(sx, sy)
        val al = (255 * alpha).toInt().coerceIn(0, 255)

        p.shader = null; p.style = Paint.Style.FILL
        p.color = Color.argb((46 * alpha).toInt(), 0, 0, 0)
        canvas.drawRoundRect(0f, 0f, W, h, 8f, 8f, p)

        val pic = RectF(6f, 6f, W - 6f, minOf(100f, h - 6f))
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(pic, 5f, 5f, Path.Direction.CW) })
        if (photo != null) {
            // centre-crop the camera picture into the photo window
            val ratio = pic.width() / pic.height()
            val cw = minOf(photo.width.toFloat(), photo.height * ratio).toInt().coerceAtLeast(1)
            val ch = minOf(photo.height.toFloat(), photo.width / ratio).toInt().coerceAtLeast(1)
            val src = Rect((photo.width - cw) / 2, (photo.height - ch) / 2, (photo.width + cw) / 2, (photo.height + ch) / 2)
            photoPaint.alpha = (225 * alpha).toInt()
            canvas.drawBitmap(photo, src, pic, photoPaint)
            photoPaint.alpha = 255
        } else {
            p.color = Color.argb((110 * alpha).toInt(), Color.red(colour), Color.green(colour), Color.blue(colour))
            canvas.drawRect(pic, p)
        }
        canvas.restore()

        stroke.shader = null; stroke.color = Color.argb(al, 255, 255, 255); stroke.strokeWidth = 1.4f
        val len = 7f; val ins = 3f
        val corners = arrayOf(
            floatArrayOf(pic.left + ins, pic.top + ins, 1f, 1f), floatArrayOf(pic.right - ins, pic.top + ins, -1f, 1f),
            floatArrayOf(pic.right - ins, pic.bottom - ins, -1f, -1f), floatArrayOf(pic.left + ins, pic.bottom - ins, 1f, -1f)
        )
        for (c in corners) {
            canvas.drawLine(c[0], c[1], c[0] + c[2] * len, c[1], stroke)
            canvas.drawLine(c[0], c[1], c[0], c[1] + c[3] * len, stroke)
        }

        stroke.strokeWidth = 1.7f
        if (!ready) {
            val rainbow = intArrayOf(Color.rgb(255, 95, 95), Color.rgb(255, 220, 80), Color.rgb(110, 240, 120),
                Color.rgb(80, 220, 255), Color.rgb(170, 120, 255), Color.rgb(255, 95, 95))
            val shader = SweepGradient(W / 2, h / 2, rainbow, null)
            shader.setLocalMatrix(Matrix().apply { postRotate((t * 120f) % 360f, W / 2, h / 2) })
            stroke.shader = shader
        } else stroke.color = Color.argb(al, Color.red(colour), Color.green(colour), Color.blue(colour))
        canvas.drawRoundRect(0f, 0f, W, h, 8f, 8f, stroke)
        stroke.shader = null

        if (!ready) { canvas.restore(); return Icons(RectF(), RectF(), RectF(), RectF()) }

        p.typeface = medium; p.textSize = 4.1f; p.textAlign = Paint.Align.CENTER
        p.color = Color.argb((235 * alpha).toInt(), 255, 255, 255)
        var y = 109f
        for (ln in wrap(body, 96f).take(6)) { canvas.drawText(ln, W / 2, y, p); y += 5.6f }
        canvas.drawText(tags, W / 2, (y + 2f).coerceAtMost(h - 5f), p)

        val ix = W + 11f
        stroke.strokeWidth = 1.1f; stroke.color = Color.argb(al, 255, 255, 255)
        p.color = Color.argb(al, 225, 210, 235)
        canvas.drawCircle(ix, 8f, 5.2f, p)
        val heart = Path().apply { moveTo(ix, 34f); cubicTo(ix - 7f, 29f, ix - 4f, 24f, ix, 28f); cubicTo(ix + 4f, 24f, ix + 7f, 29f, ix, 34f) }
        if (saved) { p.color = Color.argb(al, 255, 110, 140); canvas.drawPath(heart, p) }
        canvas.drawPath(heart, stroke)
        canvas.drawCircle(ix, 51f, 4.2f, stroke); p.color = Color.argb(al, 255, 255, 255)
        for (dx in floatArrayOf(-1.8f, 0f, 1.8f)) canvas.drawCircle(ix + dx, 51f, .7f, p)
        val share = Path().apply { moveTo(ix - 4f, 78f); quadTo(ix - 3f, 71f, ix + 3f, 71f); moveTo(ix + 1f, 68f); lineTo(ix + 4.5f, 71f); lineTo(ix + 1f, 74f) }
        canvas.drawPath(share, stroke)
        canvas.drawCircle(ix, 93f, 4.2f, stroke)
        canvas.drawLine(ix - 1.8f, 91.2f, ix + 1.8f, 94.8f, stroke); canvas.drawLine(ix + 1.8f, 91.2f, ix - 1.8f, 94.8f, stroke)
        canvas.restore()

        fun hit(cy: Float) = RectF(r.left + (ix - 8f) * sx, r.top + (cy - 9f) * sy, r.left + (ix + 8f) * sx, r.top + (cy + 9f) * sy)
        return Icons(hit(31f), hit(51f), hit(73f), hit(93f))
    }

    /** Iri: three additive hollow rings that sum to white, plus two rectangular eyes. */
    fun iriRing(canvas: Canvas, cx: Float, cy: Float, radius: Float, t: Float) {
        val k = radius / 12f
        stroke.shader = null; stroke.strokeWidth = 1.7f * k
        val tints = intArrayOf(Color.rgb(0, 255, 255), Color.rgb(255, 0, 255), Color.rgb(255, 255, 0))
        for (l in 0..2) {
            stroke.color = Color.argb(190, Color.red(tints[l]), Color.green(tints[l]), Color.blue(tints[l]))
            stroke.xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
            val path = Path()
            for (s in 0..48) {
                val th = s / 48f * 2f * PI.toFloat()
                val rr = (12f - 0.8f + 0.45f * sin(3f * th + t * 1.4f + l * 2f) + 0.25f * sin(5f * th - t * 1.9f + l)) * k
                val x = cx + rr * cos(th); val y = cy + rr * sin(th)
                if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close(); canvas.drawPath(path, stroke); stroke.xfermode = null
        }
        p.shader = null; p.style = Paint.Style.FILL; p.color = Color.WHITE
        val sq = if (t % 4.2f < 0.12f) 0.2f else 1f
        for (ex in floatArrayOf(-2.2f, 2.2f)) canvas.drawRect(cx + (ex - .8f) * k, cy - 2.4f * k * sq, cx + (ex + .8f) * k, cy + 2.4f * k * sq, p)
    }

    private fun wrap(s: String, width: Float): List<String> {
        val out = mutableListOf<String>(); var line = ""
        for (word in s.split(" ", "\n")) {
            if (word.isEmpty()) continue
            val tryLine = if (line.isEmpty()) word else "$line $word"
            if (p.measureText(tryLine) > width && line.isNotEmpty()) { out += line; line = word } else line = tryLine
        }
        if (line.isNotEmpty()) out += line
        return out
    }
}
