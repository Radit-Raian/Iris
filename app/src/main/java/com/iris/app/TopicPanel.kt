package com.iris.app

import android.content.Context
import android.graphics.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The launch-time "Select your topics of interest!" panel and Iri, the voice companion.
 *
 * Every number below was measured from frame 11 of the reference capture (a 998 x 752
 * tile, content area starting at x=18, y=12) and from TriviaWorld's TopicSelectionPanel.ts
 * (13 topics, honeycomb rows 4 / 5 / 4, TOPIC_COLORS) and AgentVisual/README.md (white ring,
 * two rectangular eyes). Drawing happens in those reference pixels and is then scaled.
 */
class TopicPanel(context: Context) {
    var active = true
        private set
    var onStart: (List<String>) -> Unit = {}

    private val custom = mutableListOf<String>()
    private var lastToggle = 0L
    private var closeAt = -1L
    /** A topic the user said out loud; shown as an extra chip along the bottom of the panel. */
    fun addCustom(name: String) {
        val n = name.trim().replaceFirstChar { it.uppercase() }
        if (n.isNotEmpty() && pills.none { it.topic.equals(n, true) } &&
            custom.size < 4 && custom.none { it.equals(n, true) }) custom += n
    }

    /** Mirrors voice-selected topics in the launch panel. */
    fun setTopics(topics: List<String>) {
        pills.forEach { pill -> pill.on = topics.any { it.equals(pill.topic, true) } }
        custom.clear()
        topics.filter { topic -> pills.none { it.topic.equals(topic.trim(), true) } }
            .take(4).forEach { addCustom(it) }
        lastToggle = 0L
    }

    private fun selected(): List<String> = pills.filter { it.on }.map { it.topic } + custom

    fun selectedTopics(): List<String> = selected()

    fun removeTopic(name: String) {
        pills.firstOrNull { it.topic.equals(name.trim(), true) }?.on = false
        custom.removeAll { it.equals(name.trim(), true) }
        lastToggle = 0L
    }

    private fun beginClose(now: Long) {
        if (closeAt >= 0) return
        closeAt = now
        onStart(selected())
    }

    /** Selects a known topic from a spoken command without closing the panel. */
    fun selectFromVoice(command: String): String? {
        if (!active || closeAt >= 0) return null
        val q = command.lowercase()
        val pill = pills.firstOrNull { Regex("\\b${Regex.escape(it.topic.lowercase())}\\b").containsMatchIn(q) }
        if (pill != null) pill.on = true
        else {
            val customTopic = custom.firstOrNull { Regex("\\b${Regex.escape(it.lowercase())}\\b").containsMatchIn(q) }
                ?: return null
            lastToggle = 0L
            return customTopic
        }
        // Voice users choose when to start, so the touch-only selection timeout is disabled.
        lastToggle = 0L
        return pill.topic
    }

    /** Starts with the current selections, or skips topics entirely. */
    fun startFromVoice(skipTopics: Boolean) {
        if (!active || closeAt >= 0) return
        if (skipTopics) {
            pills.forEach { it.on = false }
            custom.clear()
        }
        beginClose(android.os.SystemClock.uptimeMillis())
    }

    /** Immediately closes the launch topic panel when navigating to another destination. */
    fun dismissImmediate() {
        if (!active) return
        active = false
        closeAt = -1L
    }

    private val bornMs = android.os.SystemClock.uptimeMillis()
    private val medium = Typeface.createFromAsset(context.assets, "fonts/jost_medium.ttf")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = medium }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private class Pill(val topic: String, val cx: Float, val cy: Float, val colour: Int) {
        var on = false
    }

    private val pills: List<Pill>
    private val start = RectF(452f, 348.5f, 514f, 373.5f)

    // screen <- reference transform, refreshed on every draw so taps use the same mapping
    private var k = 1f
    private var ox = 0f
    private var oy = 0f

    init {
        // TopicColors.ts values (linear 0..1), encoded to sRGB the way the capture shows them.
        val colours = mapOf(
            "Art History" to floatArrayOf(.88f, .66f, .18f), "Chemistry" to floatArrayOf(.18f, .77f, .71f),
            "Biology" to floatArrayOf(.36f, .73f, .44f), "Botany" to floatArrayOf(.49f, .71f, .09f),
            "Physics" to floatArrayOf(.26f, .38f, .93f), "Space" to floatArrayOf(.48f, .18f, .75f),
            "Music" to floatArrayOf(.91f, .29f, .66f), "History" to floatArrayOf(.71f, .40f, .11f),
            "Food" to floatArrayOf(1f, .48f, 0f), "Design" to floatArrayOf(0f, .71f, .85f),
            "Trains" to floatArrayOf(.36f, .42f, .62f), "Aviation" to floatArrayOf(.28f, .79f, .89f),
            "XR" to floatArrayOf(.62f, .31f, .87f)
        )
        fun enc(c: Float): Int {
            val v = if (c <= 0.0031308f) 12.92f * c else 1.055f * Math.pow(c.toDouble(), 1 / 2.4).toFloat() - 0.055f
            return (v * 255f).toInt().coerceIn(0, 255)
        }
        // InterestTopics.ts DEFAULT_TOPICS, in order, laid out 4 / 5 / 4 (computeRowCounts for n = 13)
        val topics = listOf("Art History", "Chemistry", "Biology", "Botany", "Physics", "Space",
            "Music", "History", "Food", "Design", "Trains", "Aviation", "XR")
        val rows = listOf(4, 5, 4)
        val list = mutableListOf<Pill>()
        var i = 0
        rows.forEachIndexed { r, n ->
            for (c in 0 until n) {
                val t = topics[i++]
                val rgb = colours.getValue(t)
                list += Pill(t, 480f + (c - (n - 1) / 2f) * PITCH, 277f + ROW * r,
                    Color.rgb(enc(rgb[0]), enc(rgb[1]), enc(rgb[2])))
            }
        }
        pills = list
    }

    private fun fade(now: Long): Float = ((now - bornMs - APPEAR_MS) / 600f).coerceIn(0f, 1f)

    /** Draws into [canvas]; the reference stage is fitted to w x h. */
    fun draw(canvas: Canvas, w: Int, h: Int, now: Long) {
        if (!active) return
        var a = fade(now)
        if (a <= 0f) { postRedraw?.invoke(); return }
        // choosing a topic starts a 5 second countdown; Start closes it at once
        if (closeAt < 0 && lastToggle > 0 && pills.any { it.on } && now - lastToggle > 5000) beginClose(now)
        if (closeAt >= 0) {
            val c = 1f - (now - closeAt) / 600f
            if (c <= 0f) { active = false; return }
            a *= c
        }
        if (w.toFloat() / h >= 1.2f) {            // landscape: letterbox the 980 x 740 stage
            k = min(w / 980f, h / 740f)
            ox = (w - 980f * k) / 2f - 18f * k
            oy = (h - 740f * k) / 2f - 12f * k
        } else {                                   // portrait: panel fills ~90% of the width
            k = w * 0.90f / 336f
            ox = w / 2f - 473f * k
            // The panel is raised 60% of its original vertical placement in portrait.
            oy = h * 0.152f - 305f * k
        }
        val t = (now - bornMs) / 1000f
        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(k, k)
        val alpha = (a * 255).toInt()

        // Glass panel: 307..643 x 218..393
        paint.style = Paint.Style.FILL
        paint.color = Color.argb((26 * a).toInt(), 255, 255, 255)
        canvas.drawRoundRect(307f, 218f, 643f, 393f, 14f, 14f, paint)

        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 10.5f
        paint.color = Color.argb((235 * a).toInt(), 255, 255, 255)
        canvas.drawText("Select your topics of interest!", 480f, 245f + 3.6f, paint)

        pills.forEach { p ->
            if (p.on) {
                paint.color = Color.argb(alpha, Color.red(p.colour), Color.green(p.colour), Color.blue(p.colour))
                canvas.drawRoundRect(p.cx - 22.5f, p.cy - 9.5f, p.cx + 22.5f, p.cy + 9.5f, 9.5f, 9.5f, paint)
            }
            paint.textSize = 6.4f
            paint.color = Color.argb((200 * a).toInt(), 255, 255, 255)
            canvas.drawText(p.topic, p.cx, p.cy + 2.2f, paint)
        }

        paint.color = Color.argb((90 * a).toInt(), 224, 200, 90)
        canvas.drawRoundRect(start, 12.5f, 12.5f, paint)
        paint.textSize = 9f
        paint.color = Color.argb((235 * a).toInt(), 255, 255, 255)
        canvas.drawText("Start", 483f, 361f + 3f, paint)

        custom.forEachIndexed { i, name ->
            val cx = 480f + (i - (custom.size - 1) / 2f) * 56f
            val c = Palette.of(name.lowercase())
            paint.color = Color.argb(alpha, Color.red(c), Color.green(c), Color.blue(c))
            canvas.drawRoundRect(cx - 25f, 378f, cx + 25f, 389f, 5.5f, 5.5f, paint)
            paint.textSize = 5.6f
            paint.color = Color.argb((235 * a).toInt(), 255, 255, 255)
            canvas.drawText(name.take(14), cx, 378f + 7.6f, paint)
        }

        drawIri(canvas, t, a)
        canvas.restore()
        postRedraw?.invoke()
    }

    /** Set by the owning view so the intro keeps animating. */
    var postRedraw: (() -> Unit)? = null

    /** Iri: three additive hollow rings that sum to white, plus two rectangular eyes. */
    private fun drawIri(canvas: Canvas, t: Float, a: Float) {
        val cx = 363.5f; val cy = 492.5f
        // frame 11 shows Iri speaking: a little fringe of cyan / magenta / yellow
        val fringe = floatArrayOf(0.9f, 1.7f, 2.5f)
        val tints = intArrayOf(Color.rgb(0, 255, 255), Color.rgb(255, 0, 255), Color.rgb(255, 255, 0))
        ring.strokeWidth = 3.2f
        for (l in 0..2) {
            ring.color = Color.argb((255 * a * 0.75f).toInt(), Color.red(tints[l]), Color.green(tints[l]), Color.blue(tints[l]))
            ring.xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
            val path = Path()
            val n = 72
            for (s in 0..n) {
                val th = (s.toFloat() / n) * 2f * PI.toFloat()
                val wob = 1.1f * sin(3f * th + t * 1.4f + l * 2f) + 0.6f * sin(5f * th - t * 1.9f + l)
                val r = 24.5f - 1.6f + wob * (0.6f + fringe[l] * 0.25f)
                val x = cx + r * cos(th); val y = cy + r * sin(th)
                if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            canvas.drawPath(path, ring)
            ring.xfermode = null
        }
        // eyes: 3 x 9 rectangles, 8.8 apart; blink every ~4.2 s
        val ph = (t % 4.2f)
        val sq = if (ph < 0.12f) 1f - 0.85f * sin(ph / 0.12f * PI.toFloat()) else 1f
        paint.color = Color.argb((255 * a).toInt(), 255, 255, 255)
        for (ex in floatArrayOf(-4.4f, 4.4f)) {
            canvas.drawRect(cx - 3f + ex - 1.5f, cy - 4.5f * sq, cx - 3f + ex + 1.5f, cy + 4.5f * sq, paint)
        }
        // subtitle, two lines, typed at 16 chars/s from 0.8 s after Iri appears
        val typed = ((t * 1000f - APPEAR_MS - 800f) / 1000f * 16f).toInt().coerceIn(0, GREETING.length)
        if (typed > 0) {
            paint.textAlign = Paint.Align.LEFT
            paint.textSize = 8.4f
            paint.color = Color.argb((225 * a).toInt(), 255, 255, 255)
            val lines = wrap(GREETING.substring(0, typed))
            val show = lines.takeLast(2)
            show.forEachIndexed { i, s -> canvas.drawText(s, 412f, 487f + 11f * i + 2.8f, paint) }
        }
    }

    private fun wrap(s: String): List<String> {
        val out = mutableListOf<String>()
        var line = ""
        for (word in s.split(" ")) {
            val tryLine = if (line.isEmpty()) word else "$line $word"
            if (tryLine.length > 38 && line.isNotEmpty()) { out += line; line = word } else line = tryLine
        }
        out += line
        return out
    }

    /** Returns true when the tap hit the panel (and was therefore consumed). */
    fun tap(x: Float, y: Float): Boolean {
        if (!active || fade(android.os.SystemClock.uptimeMillis()) < 1f) return false
        val rx = (x - ox) / k; val ry = (y - oy) / k
        if (closeAt >= 0) return false
        if (start.contains(rx, ry)) { beginClose(android.os.SystemClock.uptimeMillis()); return true }
        pills.firstOrNull { rx in it.cx - 22.5f..it.cx + 22.5f && ry in it.cy - 9.5f..it.cy + 9.5f }
            ?.let { it.on = !it.on; lastToggle = android.os.SystemClock.uptimeMillis(); return true }
        // Let camera/object taps pass through empty glass areas of the launch panel.
        return false
    }

    private companion object {
        const val PITCH = 51.7f      // 8.5 cm button pitch measured in frame 11
        const val ROW = 25f          // 4 cm honeycomb row step
        const val APPEAR_MS = 3000L  // frames 1-3 (first three seconds) are the bare camera
        const val GREETING = "I'm Iri. Welcome to Iris. I'm excited to learn and explore " +
            "the world with you. To get more personal, tell me what you're curious about."
    }
}
