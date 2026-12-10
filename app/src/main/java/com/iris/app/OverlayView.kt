package com.iris.app

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min

enum class Mode { VISION, EXPLORE, CARDS, TEXT }

/** A saved card floating on the wall. */
data class Tile(
    val id: Long, val x: Float, val y: Float, val w: Float,
    val name: String, val body: String, val picture: Bitmap?
)

data class Box(
    val name: String, val score: Float, val rect: RectF, val metres: Float?,
    val picture: Bitmap? = null,
    val inferred: Boolean = false,
    val transcript: String? = null
)

data class Card(
    val id: Int, val x: Float, val y: Float, val metres: Float,
    val title: String, val body: String,
<<<<<<< HEAD
    val objectW: Float, val objectH: Float, val saved: Boolean,
    val picture: Bitmap? = null, val loading: Boolean = false,
    val obj: String = "", val topic: String = ""
=======
    val objectW: Float, val objectH: Float, val saved: Boolean
>>>>>>> origin/main
)

/** Draws all HUD labels, AR cards, and Iri's visual identity. Runs on the main thread. */
class OverlayView(context: Context) : View(context) {
    var mode = Mode.VISION
        private set
    var onMode: (Mode) -> Unit = {}
<<<<<<< HEAD
    var onPick: (Box, Float, Float) -> Unit = { _, _, _ -> }
=======
    var onPick: (Box) -> Unit = {}
>>>>>>> origin/main
    var onClose: (Int) -> Unit = {}
    var onSave: (Int) -> Unit = {}
    var onSpeak: (Card) -> Unit = {}
    var onLibrary: () -> Unit = {}
    var onTileSave: (Tile) -> Unit = {}
    var onShare: (String) -> Unit = {}
    var onRead: (String) -> Unit = {}
    var onReadText: (String) -> Unit = onRead
<<<<<<< HEAD
    var onChrome: (Boolean) -> Unit = {}
    var onTopics: (List<String>) -> Unit = {}
    var onAddTopic: () -> Unit = {}
    fun addTopic(name: String) { intro.addCustom(name); invalidate() }

    /** Launch panel (topics + Iri), matched to frame 11 of the reference capture. */
    val intro: TopicPanel = TopicPanel(context).also {
        it.postRedraw = { postInvalidateOnAnimation() }
        it.onStart = { list -> onTopics(list) }
        it.onAdd = { onAddTopic() }
    }

    /** Header chip and mode bar stay hidden (bare camera) until a long press reveals them. */
    var chrome = false
        private set
    private val longPress = Runnable {
        chrome = !chrome
        onChrome(chrome)
        invalidate()
    }
=======
>>>>>>> origin/main

    private class DismissAnim(val card: Card, val dir: Int, val startMs: Long)

    private val shareAreas = mutableListOf<Pair<Card, RectF>>()
    private val saveAreas = mutableListOf<Pair<Int, RectF>>()
    private val speakAreas = mutableListOf<Pair<Card, RectF>>()

    private var boxes = listOf<Box>()
    private var cards = listOf<Card>()
    private var status = "Starting..."
    private var note: String? = null
    @Volatile
    var focusedId = -1
        private set
    private val closeAreas = mutableListOf<Pair<Int, RectF>>()
    private val cardAreas = mutableListOf<Pair<Int, RectF>>()
    private val dismissing = mutableListOf<DismissAnim>()

    private val dp = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.createFromAsset(context.assets, "fonts/jost_bold.ttf")
    }
    private val bold = text.typeface
    private val medium = Typeface.createFromAsset(context.assets, "fonts/jost_medium.ttf")

    fun scene(newBoxes: List<Box>, newCards: List<Card>, info: String) {
        boxes = newBoxes
        cards = newCards
        status = info
        invalidate()
    }

    /** Updates HUD scene and AR wall in a single invalidation pass. */
    fun update(newBoxes: List<Box>, newCards: List<Card>, info: String, newTiles: List<Tile>) {
        val changed = status != info || boxes !== newBoxes || cards !== newCards ||
            tiles !== newTiles || dismissing.isNotEmpty() || note != null ||
            boxes.isNotEmpty() || cards.isNotEmpty() || newTiles.isNotEmpty()
        boxes = newBoxes
        cards = newCards
        status = info
        tiles = newTiles
        if (changed) invalidate()
    }

    /** Plays a swipe-away animation for a card dismissed via a real-life hand gesture. */
    fun animateDismiss(card: Card, dir: Int) {
        dismissing.add(DismissAnim(card, if (dir >= 0) 1 else -1, SystemClock.uptimeMillis()))
        if (focusedId == card.id) focusedId = -1
        invalidate()
    }

    private var tiles = listOf<Tile>()
    private var opened: Tile? = null
    private val searchArea = RectF()

    fun wall(t: List<Tile>) { tiles = t; invalidate() }

    private fun area(t: Tile) = RectF(t.x - t.w / 2, t.y - t.w * 0.78f, t.x + t.w / 2, t.y + t.w * 0.78f)

    private fun tags(name: String): String {
        fun tag(v: String) = "#" + v.split(" ").joinToString("") { w -> w.replaceFirstChar { it.uppercase() } }
        val topic = Knowledge.facts[name]?.title
        return if (topic == null || topic.equals(name, true)) "${tag(name)} #IRIS"
        else "${tag(name)} ${tag(topic)}"
    }

    private fun picture(canvas: Canvas, b: Bitmap, into: RectF, corner: Float) {
        val ratio = into.width() / into.height()
        val cw = min(b.width.toFloat(), b.height * ratio).toInt().coerceAtLeast(1)
        val ch = min(b.height.toFloat(), b.width / ratio).toInt().coerceAtLeast(1)
        val src = Rect((b.width - cw) / 2, (b.height - ch) / 2, (b.width + cw) / 2, (b.height + ch) / 2)
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(into, corner, corner, Path.Direction.CW) })
        fill.color = Color.WHITE
        canvas.drawBitmap(b, src, into, fill)
        canvas.restore()
    }

    /**
     * The card: coloured outline, a framed window with white corner brackets
     * (a saved picture, or the live object), and centred text underneath.
     */
    private fun face(
        canvas: Canvas, r: RectF, name: String, body: String?,
        shot: Bitmap?, live: Boolean
    ) {
        val colour = Palette.of(name)
        val u = r.width() / 250f              // design units
        val corner = 24 * u
        val window = RectF(r.left + 20 * u, r.top + 20 * u, r.right - 20 * u, r.top + r.height() * 0.69f)

        // Dim the card but leave a live window clear
        val shade = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRoundRect(r, corner, corner, Path.Direction.CW)
            if (live) addRoundRect(window, 8 * u, 8 * u, Path.Direction.CW)
        }
        fill.color = Color.argb(150, 38, 24, 18)
        canvas.drawPath(shade, fill)
        fill.color = Color.argb(22, 255, 255, 255)
        canvas.drawRoundRect(window, 8 * u, 8 * u, fill)
        shot?.let { picture(canvas, it, window, 8 * u) }

        line.color = Palette.alpha(colour, 55); line.strokeWidth = 11 * u
        canvas.drawRoundRect(r, corner, corner, line)
        line.color = colour; line.strokeWidth = 4.5f * u
        canvas.drawRoundRect(r, corner, corner, line)

        line.color = Color.WHITE; line.strokeWidth = 3 * u
        line.strokeCap = Paint.Cap.ROUND
        val k = 24 * u
        val q = 10 * u
        fun bracket(x: Float, y: Float, dx: Float, dy: Float) {
            val p = Path()
            p.moveTo(x, y + dy * k)
            p.lineTo(x, y + dy * q)
            p.quadTo(x, y, x + dx * q, y)
            p.lineTo(x + dx * k, y)
            canvas.drawPath(p, line)
        }
        bracket(window.left, window.top, 1f, 1f)
        bracket(window.right, window.top, -1f, 1f)
        bracket(window.left, window.bottom, 1f, -1f)
        bracket(window.right, window.bottom, -1f, -1f)
        line.strokeCap = Paint.Cap.BUTT

        text.textAlign = Paint.Align.CENTER
        text.color = Color.WHITE
        if (body == null) {                    // small wall tile: name only
            text.typeface = bold
            text.textSize = 28 * u
            canvas.drawText(name.uppercase(), r.centerX(), (window.bottom + r.bottom) / 2 + 10 * u, text)
        } else {
            text.typeface = medium
            text.textSize = 11.5f * u
            val step = text.textSize * 1.3f
            val room = max(((r.bottom - window.bottom - 14 * u) / step).toInt() - 1, 1)
            val all = wrap("${name.replaceFirstChar { it.uppercase() }} - ${body.substringBeforeLast('\n')}",
                r.width() - 28 * u)
            val lines = all.take(room).toMutableList()
            if (all.size > room) lines[room - 1] = lines[room - 1] + "..."
            lines.add(tags(name))
            var y = window.bottom + step + 4 * u
            lines.forEach { canvas.drawText(it, r.centerX(), y, text); y += step }
        }
        text.textAlign = Paint.Align.LEFT
        text.typeface = bold
    }

    /** Heart, comment, share and close, stacked beside a card. */
    private fun buttons(canvas: Canvas, r: RectF, saved: Boolean): List<RectF> {
        val x = min(r.right + 22 * dp, width - 18 * dp)
        val ys = List(4) { r.top + r.height() * 0.2f + it * 44 * dp }
        val u = 12 * dp
        line.color = Color.WHITE; line.strokeWidth = 2.2f * dp

        val h = ys[0]
        val heart = Path().apply {
            moveTo(x, h + u)
            cubicTo(x - u * 2, h - u * 0.2f, x - u * 0.8f, h - u * 1.5f, x, h - u * 0.4f)
            cubicTo(x + u * 0.8f, h - u * 1.5f, x + u * 2, h - u * 0.2f, x, h + u)
        }
        if (saved) { fill.color = Color.rgb(255, 80, 120); canvas.drawPath(heart, fill) }
        canvas.drawPath(heart, line)

        val c = ys[1]
        fill.color = Color.WHITE
        canvas.drawCircle(x, c, u, fill)
        canvas.drawPath(Path().apply {
            moveTo(x - u * 0.9f, c + u * 0.3f); lineTo(x - u, c + u * 1.2f); lineTo(x - u * 0.1f, c + u * 0.9f); close()
        }, fill)
        fill.color = Color.rgb(40, 28, 22)
        for (n in -1..1) canvas.drawCircle(x + n * u * 0.45f, c, 1.7f * dp, fill)

        val a = ys[2]
        canvas.drawPath(Path().apply {
            moveTo(x - u, a + u * 0.8f)
            quadTo(x - u * 0.8f, a - u * 0.5f, x + u * 0.1f, a - u * 0.45f)
            lineTo(x + u * 0.1f, a - u)
            lineTo(x + u * 1.2f, a - u * 0.1f)
            lineTo(x + u * 0.1f, a + u * 0.8f)
            lineTo(x + u * 0.1f, a + u * 0.25f)
            quadTo(x - u * 0.6f, a + u * 0.2f, x - u, a + u * 0.8f)
        }, line)

        val z = ys[3]
        canvas.drawCircle(x, z, u * 1.1f, line)
        canvas.drawLine(x - u * 0.4f, z - u * 0.4f, x + u * 0.4f, z + u * 0.4f, line)
        canvas.drawLine(x - u * 0.4f, z + u * 0.4f, x + u * 0.4f, z - u * 0.4f, line)
        return ys.map { RectF(x - 22 * dp, it - 21 * dp, x + 22 * dp, it + 21 * dp) }
    }

    private var openButtons = listOf<RectF>()

    private fun drawWall(canvas: Canvas) {
        if (mode != Mode.CARDS) return
        tiles.forEach { face(canvas, area(it), it.name, null, it.picture, false) }
        searchArea.set(width - 110 * dp, 60 * dp, width - 10 * dp, 96 * dp)
        label(canvas, "SEARCH", searchArea.left + 18 * dp, searchArea.top + 6 * dp, Color.WHITE)
        val t = opened ?: return
        fill.color = Color.argb(110, 0, 0, 0)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        val w = min(width * 0.74f, (barTop() - 90 * dp) / 1.55f)
        val left = (width - w) / 2 - 16 * dp
        val big = RectF(left, 70 * dp, left + w, 70 * dp + w * 1.55f)
        face(canvas, big, t.name, t.body, t.picture, false)
        openButtons = buttons(canvas, big, true)
    }

<<<<<<< HEAD
    private var noteAt = 0L
    fun note(message: String?) { if (message != note) noteAt = SystemClock.uptimeMillis(); note = message; invalidate() }
=======
    fun note(message: String?) { note = message; invalidate() }
>>>>>>> origin/main

    private fun barTop() = height - 84 * dp

    override fun onTouchEvent(e: MotionEvent): Boolean {
<<<<<<< HEAD
        when (e.action) {
            MotionEvent.ACTION_DOWN -> postDelayed(longPress, 600)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(longPress)
        }
        if (e.action != MotionEvent.ACTION_DOWN) return true
        if (intro.tap(e.x, e.y)) { invalidate(); return true }
        if (chrome && e.y >= barTop()) {
=======
        if (e.action != MotionEvent.ACTION_DOWN) return true
        if (e.y >= barTop()) {
>>>>>>> origin/main
            val slot = (e.x / width * 4).toInt().coerceIn(0, 3)
            mode = Mode.values()[slot]
            boxes = emptyList(); cards = emptyList()
            tiles = emptyList(); opened = null
            onMode(mode)
        } else if (mode == Mode.CARDS) {
            val t = opened
            if (t != null) {
                when (openButtons.indexOfFirst { it.contains(e.x, e.y) }) {
                    1 -> onRead(t.body.substringBeforeLast('\n'))
                    2 -> onShare("${t.name}: ${t.body}")
                    0 -> onTileSave(t)
                    else -> opened = null
                }
            } else if (searchArea.contains(e.x, e.y)) onLibrary()
            else opened = tiles.lastOrNull { area(it).contains(e.x, e.y) }
        } else {
            val close = closeAreas.lastOrNull { it.second.contains(e.x, e.y) }
            val card = cardAreas.lastOrNull { it.second.contains(e.x, e.y) }
            val save = saveAreas.lastOrNull { it.second.contains(e.x, e.y) }
            val speak = speakAreas.lastOrNull { it.second.contains(e.x, e.y) }
            val share = shareAreas.lastOrNull { it.second.contains(e.x, e.y) }
            when {
                share != null -> onShare("${share.first.title}: ${share.first.body}")
                save != null -> onSave(save.first)
                speak != null -> onSpeak(speak.first)
                close != null -> onClose(close.first)
                card != null -> focusedId = card.first
                else -> boxes.filter { it.rect.contains(e.x, e.y) }
                    .minByOrNull { it.rect.width() * it.rect.height() }?.let { box ->
                        if (mode == Mode.TEXT) box.transcript?.let(onReadText)
<<<<<<< HEAD
                        else if (!box.inferred) onPick(box, e.x, e.y)
=======
                        else if (!box.inferred) onPick(box)
>>>>>>> origin/main
                    }
            }
        }
        invalidate()
        performClick()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun wrap(s: String, maxW: Float): List<String> {
        val out = mutableListOf<String>()
        for (paragraph in s.split("\n")) {
            var current = ""
            for (word in paragraph.split(" ")) {
                val next = if (current.isEmpty()) word else "$current $word"
                if (text.measureText(next) > maxW && current.isNotEmpty()) {
                    out.add(current); current = word
                } else current = next
            }
            out.add(current)
        }
        return out
    }

    private fun label(canvas: Canvas, s: String, x: Float, y: Float, color: Int) {
        text.textSize = 15 * dp
        val w = text.measureText(s) + 12 * dp
        val px = x.coerceIn(0f, max(0f, width - w))
        val py = max(y, 0f)
        fill.color = Color.argb(200, 15, 18, 22)
        canvas.drawRoundRect(px, py, px + w, py + 24 * dp, 4 * dp, 4 * dp, fill)
        text.color = color
        canvas.drawText(s, px + 6 * dp, py + 17 * dp, text)
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val tSec = now / 1000f
        closeAreas.clear(); cardAreas.clear(); saveAreas.clear(); speakAreas.clear(); shareAreas.clear()
<<<<<<< HEAD
        // Vision mode keeps its detections for touch only; the blue boxes are drawn in Text mode alone.
        if (mode == Mode.TEXT) boxes.forEach { b ->
=======
        if (mode == Mode.VISION || mode == Mode.TEXT) boxes.forEach { b ->
>>>>>>> origin/main
            line.color = Color.rgb(0, 220, 255); line.strokeWidth = 2.5f * dp
            canvas.drawRoundRect(b.rect, 4 * dp, 4 * dp, line)
            val d = b.metres?.let { "  d: %.1f m".format(it) } ?: ""
            val caption = if (mode == Mode.TEXT) "READ ${b.name.uppercase()}"
            else "${if (b.inferred) "POSSIBLE " else ""}${b.name.uppercase()} ${(b.score * 100).toInt()}%$d"
            label(canvas, caption,
                b.rect.left, b.rect.top - 28 * dp, line.color)
        }
        // The focused card is drawn last so it sits on top
        cards.sortedBy { it.id == focusedId }.forEach { drawCard(canvas, it, registerHit = true) }

        // Render any cards currently swiping away from a real-life hand gesture
        val it = dismissing.iterator()
        while (it.hasNext()) {
            val anim = it.next()
            val progress = (now - anim.startMs) / 280f
            if (progress >= 1f) {
                it.remove()
            } else {
                val ease = 1f - (1f - progress) * (1f - progress)
                val dx = anim.dir * width * 0.78f * ease
                val alpha = ((1f - progress) * 255).toInt().coerceIn(0, 255)
                canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), alpha)
                canvas.translate(dx, -20 * dp * ease)
                canvas.rotate(anim.dir * 8f * ease, anim.card.x, anim.card.y)
                drawCard(canvas, anim.card, registerHit = false)
                canvas.restore()
            }
        }

        drawWall(canvas)
<<<<<<< HEAD
        intro.draw(canvas, width, height, now)
        val latest = if (mode == Mode.CARDS) null else cards.maxByOrNull { it.id }
        if (latest != null) {
            drawCaption(canvas, latest.x, latest.y,
                latest.obj.ifEmpty { latest.title.lowercase() }.replaceFirstChar { it.uppercase() },
                latest.topic.ifEmpty { Knowledge.facts[latest.obj.ifEmpty { latest.title.lowercase() }]?.title ?: "Explore" }
                    .replaceFirstChar { it.uppercase() })
            rects[latest.id]?.let { drawIriSubtitle(canvas, it, tSec) }
        } else if (note != null && !intro.active) {
            // no card yet: Iri sits near the top-left and talks
            drawIriSubtitle(canvas, RectF(width * 0.08f, height * 0.30f, width * 0.08f + 1f, height * 0.30f + 1f), tSec)
        }
        if (chrome) drawHeader(canvas, tSec)
        if (latest == null && intro.active) note?.let { drawNote(canvas, it, tSec) }
        if (chrome) drawBar(canvas)

        if (dismissing.isNotEmpty() || note != null || latest != null) {
=======
        drawHeader(canvas, tSec)
        note?.let { drawNote(canvas, it, tSec) }
        drawBar(canvas)

        if (dismissing.isNotEmpty() || note != null) {
>>>>>>> origin/main
            postInvalidateOnAnimation()
        }
    }

<<<<<<< HEAD
    private val rects = HashMap<Int, RectF>()

    /** Reference-style card: rainbow border while loading, topic colour when ready. */
    private fun drawCard(canvas: Canvas, c: Card, registerHit: Boolean) {
        val tall = 157f / 110f
        val need = max(c.objectW / 0.84f, c.objectH / (tall * 0.65f))
        val w = need.coerceIn(200 * dp, width * 0.62f)
        val readyH = w * tall
        val h = if (c.loading) w * RefCard.H_LOADING / 110f else readyH
        val top = c.y - readyH * 0.337f
        // Keep the card centered on its projected world anchor. Clamping it to the
        // display makes it behave like a screen HUD when the anchor nears an edge.
        val left = c.x - w / 2
        val r = RectF(left, top, left + w, top + h)
        val obj = c.obj.ifEmpty { c.title.lowercase() }
        val colour = Palette.of(c.topic.ifEmpty { obj })
        fun cap(v: String) = v.split(" ").joinToString("") { it.replaceFirstChar { ch -> ch.uppercase() } }
        val hashtags = if (c.topic.isEmpty()) tags(obj) else "#${cap(obj)} #${cap(c.topic)}"
        val body = c.body.substringBeforeLast('\n')
        val icons = RefCard.draw(canvas, r, !c.loading, colour, c.picture, body, hashtags, c.saved,
            SystemClock.uptimeMillis() / 1000f, medium)
        if (registerHit) {
            rects[c.id] = r
            if (!c.loading) {
                saveAreas.add(c.id to icons.heart)
                speakAreas.add(c to icons.chat)
                shareAreas.add(c to icons.share)
                closeAreas.add(c.id to icons.close)
            }
=======
    /** The same card, sized so that its window surrounds the real object. */
    private fun drawCard(canvas: Canvas, c: Card, registerHit: Boolean) {
        val tall = 1.55f
        val need = max(c.objectW / 0.84f, c.objectH / (tall * 0.65f))
        val w = need.coerceIn(220 * dp, width * 0.8f)
        val h = w * tall
        // The window's centre sits on the object
        val top = c.y - (20 * (w / 250f) + h * 0.69f) / 2
        val r = RectF(c.x - w / 2, top, c.x + w / 2, top + h)
        face(canvas, r, c.title.lowercase(), c.body, null, true)
        text.textSize = 13 * dp
        label(canvas, "%.1f m".format(c.metres), r.left + 8 * dp, r.top - 28 * dp, Color.WHITE)
        val b = buttons(canvas, r, c.saved)
        if (registerHit) {
            saveAreas.add(c.id to b[0])
            speakAreas.add(c to b[1])
            shareAreas.add(c to b[2])
            closeAreas.add(c.id to b[3])
>>>>>>> origin/main
            cardAreas.add(c.id to r)
        }
    }

<<<<<<< HEAD
    /** The big "Object X Topic" caption of the newest card, as in the reference capture. */
    private fun drawCaption(canvas: Canvas, anchorX: Float, anchorY: Float, left: String, right: String) {
        text.typeface = bold; text.color = Color.WHITE; text.letterSpacing = 0f
        var size = width * 0.088f
        text.textSize = size
        val gap = 0.35f
        fun avail() = min(anchorX, width - anchorX) - text.measureText("X") / 2f - size * gap - 4 * dp
        while ((text.measureText(left) > avail() || text.measureText(right) > avail()) && size > 12 * dp) {
            size *= 0.95f; text.textSize = size
        }
        val y = anchorY + size * 0.35f
        val xw = text.measureText("X")
        text.textAlign = Paint.Align.RIGHT
        canvas.drawText(left, anchorX - xw / 2f - size * gap, y, text)
        text.textAlign = Paint.Align.CENTER
        canvas.drawText("X", anchorX, y, text)
        text.textAlign = Paint.Align.LEFT
        canvas.drawText(right, anchorX + xw / 2f + size * gap, y, text)
    }

    /** Iri's ring beside the newest card, with what Iri is saying as a small subtitle. */
    private fun drawIriSubtitle(canvas: Canvas, r: RectF, tSec: Float) {
        val rad = 14 * dp
        val cx = r.left + rad
        val cy = r.top - rad - 6 * dp
        RefCard.iriRing(canvas, cx, cy, rad, tSec)
        val full = (note ?: return).removePrefix("Iri: ")
        // typed out beside Iri, about 24 characters a second
        val typed = ((SystemClock.uptimeMillis() - noteAt) / 1000f * 24f).toInt().coerceIn(0, full.length)
        val s = full.substring(0, typed)
        text.typeface = medium; text.textSize = 11 * dp; text.textAlign = Paint.Align.LEFT
        text.color = Color.argb(225, 255, 255, 255)
        wrap(s, width - cx - rad - 20 * dp).takeLast(2).forEachIndexed { i, l ->
            canvas.drawText(l, cx + rad + 8 * dp, cy - 2 * dp + i * 14 * dp, text)
        }
        text.typeface = bold
    }

=======
>>>>>>> origin/main
    private fun drawNote(canvas: Canvas, s: String, tSec: Float) {
        text.typeface = medium
        text.textSize = 15 * dp
        val orbPad = 46 * dp
        val lines = wrap(s, width - 64 * dp - orbPad).take(12)
        val step = 20 * dp
        val bottom = barTop() - 92 * dp
        val h = max(lines.size * step + 22 * dp, 48 * dp)
        val r = RectF(14 * dp, bottom - h, width - 14 * dp, bottom)
        fill.color = Theme.glass
        canvas.drawRoundRect(r, 22 * dp, 22 * dp, fill)
        line.color = Palette.alpha(Theme.violet, 170); line.strokeWidth = 1.5f * dp
        canvas.drawRoundRect(r, 22 * dp, 22 * dp, line)

        IriView.drawFlowerOrb(
            canvas, r.left + 26 * dp, r.centerY(), 11 * dp, dp,
            tSec, smooth = 0.25f, state = IriView.State.SPEAKING, showEyes = true
        )

        text.color = Theme.blush
        text.textAlign = Paint.Align.LEFT
        val textStart = r.left + orbPad + 6 * dp
        val topOffset = r.centerY() - (lines.size * step) / 2f + step * 0.72f
        lines.forEachIndexed { n, l -> canvas.drawText(l, textStart, topOffset + n * step, text) }
        text.typeface = bold
    }

    private fun drawBar(canvas: Canvas) {
        val bar = RectF(12 * dp, barTop() + 6 * dp, width - 12 * dp, height - 8 * dp)
        fill.color = Theme.glass
        canvas.drawRoundRect(bar, 34 * dp, 34 * dp, fill)
        line.color = Theme.edge; line.strokeWidth = dp
        canvas.drawRoundRect(bar, 34 * dp, 34 * dp, line)
        val slot = bar.width() / 4
        listOf("Vision", "Explore", "Cards", "Text").forEachIndexed { i, name ->
            val on = Mode.values()[i] == mode
            val cx = bar.left + slot * (i + 0.5f)
            val cy = bar.top + 24 * dp
            if (on) {
                fill.color = Theme.blush
                canvas.drawRoundRect(
                    cx - 34 * dp, cy - 16 * dp, cx + 34 * dp, cy + 16 * dp,
                    16 * dp, 16 * dp, fill
                )
            }
            icon(canvas, i, cx, cy, if (on) Theme.ink else Theme.blush)
            text.textSize = 12.5f * dp
            text.color = if (on) Theme.gold else Theme.blush
            canvas.drawText(name, cx - text.measureText(name) / 2, bar.bottom - 11 * dp, text)
        }
    }

    private fun icon(canvas: Canvas, i: Int, x: Float, y: Float, colour: Int) {
        val u = 10 * dp
        line.color = colour; line.strokeWidth = 2 * dp
        line.strokeCap = Paint.Cap.ROUND
        fill.color = colour
        val p = Path()
        when (i) {
            0 -> {          // eye (Vision)
                p.moveTo(x - u * 1.3f, y)
                p.quadTo(x, y - u * 1.3f, x + u * 1.3f, y)
                p.quadTo(x, y + u * 1.3f, x - u * 1.3f, y)
                canvas.drawPath(p, line)
                canvas.drawCircle(x, y, u * 0.35f, fill)
            }
            1 -> {          // sparkle (Explore)
                p.moveTo(x, y - u)
                p.quadTo(x, y, x + u, y)
                p.quadTo(x, y, x, y + u)
                p.quadTo(x, y, x - u, y)
                p.quadTo(x, y, x, y - u)
                canvas.drawPath(p, fill)
                canvas.drawPath(p, line)
            }
            else -> {       // stacked cards (Cards)
                if (i == 3) {
                    canvas.drawRoundRect(x - u, y - u * 1.1f, x + u, y + u * 1.1f, 3 * dp, 3 * dp, line)
                    for (row in -1..1) canvas.drawLine(x - u * 0.55f, y + row * u * 0.45f,
                        x + u * 0.55f, y + row * u * 0.45f, line)
                } else {
                    canvas.drawRoundRect(x - u, y - u * 0.5f, x + u * 0.4f, y + u, 3 * dp, 3 * dp, line)
                    canvas.drawLine(x - u * 0.4f, y - u, x + u, y - u, line)
                    canvas.drawLine(x + u, y - u, x + u, y + u * 0.4f, line)
                }
            }
        }
        line.strokeCap = Paint.Cap.BUTT
    }

    /** Brand chip at the top left featuring Iri's animated flower/orb, with live metrics underneath. */
    private fun drawHeader(canvas: Canvas, tSec: Float) {
        text.textSize = 11 * dp
        val w = max(text.measureText(status) + 50 * dp, 132 * dp)
        val r = RectF(10 * dp, 8 * dp, 10 * dp + w, 52 * dp)
        fill.color = Theme.glass
        canvas.drawRoundRect(r, 22 * dp, 22 * dp, fill)
        line.color = Theme.edge; line.strokeWidth = dp
        canvas.drawRoundRect(r, 22 * dp, 22 * dp, line)

        IriView.drawFlowerOrb(
            canvas, r.left + 21 * dp, r.centerY(), 8.5f * dp, dp,
            tSec, smooth = 0.14f, state = IriView.State.IDLE, showEyes = false
        )

        text.textSize = 15 * dp
        text.letterSpacing = 0.3f
        text.color = Theme.blush
        canvas.drawText("IRIS", r.left + 40 * dp, r.top + 19 * dp, text)
        text.letterSpacing = 0f
        text.textSize = 11 * dp
        text.color = Theme.gold
        canvas.drawText(status, r.left + 40 * dp, r.top + 35 * dp, text)
    }

    /** Lets a voice command change mode. */
    fun switchTo(m: Mode) {
        mode = m; boxes = emptyList(); cards = emptyList(); tiles = emptyList(); opened = null
        onMode(m)
        invalidate()
    }
}
