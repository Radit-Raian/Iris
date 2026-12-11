package com.iris.app

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class Mode { VISION, EXPLORE, CARDS, TEXT }
enum class NavTab { HOME, EXPLORE, MEMORIES, DISCOVER, SETTINGS }

/** A saved card floating on the wall. */
data class Tile(
    val id: Long, val x: Float, val y: Float, val w: Float,
    val name: String, val body: String, val picture: Bitmap?
)
data class NearbyMarker(val id: String, val name: String, val distance: String, val x: Float, val y: Float)

data class Box(
    val name: String, val score: Float, val rect: RectF, val metres: Float?,
    val picture: Bitmap? = null,
    val inferred: Boolean = false,
    val transcript: String? = null
)

data class Card(
    val id: Int, val x: Float, val y: Float, val metres: Float,
    val title: String, val body: String,
    val objectW: Float, val objectH: Float, val saved: Boolean,
    val picture: Bitmap? = null, val loading: Boolean = false,
    val obj: String = "", val topic: String = ""
)

/** Draws all HUD labels, AR cards, and Iri's visual identity. Runs on the main thread. */
class OverlayView(context: Context) : View(context) {
    var memoriesMode = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var mode = Mode.VISION
        private set
    var onMode: (Mode) -> Unit = {}
    var onPick: (Box, Float, Float) -> Unit = { _, _, _ -> }
    var onClose: (Int) -> Unit = {}
    var onSave: (Int) -> Unit = {}
    var onSpeak: (Card) -> Unit = {}
    var onLibrary: () -> Unit = {}
    var onNavigate: (NavTab) -> Unit = {}
    var onTileUnsave: (Tile) -> Unit = {}
    var onLocationSelect: (NearbyMarker) -> Unit = {}
    var onMarkerTap: (Int) -> Unit = {}
    private val fx by lazy { DiscoverFx(dp, medium) }
    fun startPing() { fx.start(SystemClock.uptimeMillis()); invalidate() }
    fun stopPing() { fx.stop(); invalidate() }
    fun setMarkers(list: List<MarkerView>) { fx.setMarkers(list); if (list.isNotEmpty()) invalidate() }
    var onShare: (String) -> Unit = {}
    var onRead: (String) -> Unit = {}
    var onReadText: (String) -> Unit = onRead
    var onChrome: (Boolean) -> Unit = {}
    var onTopics: (List<String>) -> Unit = {}
    fun addTopic(name: String) { intro.addCustom(name); invalidate() }
    fun setTopics(names: List<String>) { intro.setTopics(names); invalidate() }
    fun removeTopic(name: String) { intro.removeTopic(name); invalidate() }
    fun selectedTopics(): List<String> = intro.selectedTopics()

    /** Launch panel (topics + Iri), matched to frame 11 of the reference capture. */
    val intro: TopicPanel = TopicPanel(context).also {
        it.postRedraw = { postInvalidateOnAnimation() }
        it.onStart = { list -> onTopics(list) }
    }

    /** Header chip and mode bar stay hidden (bare camera) until a long press reveals them. */
    var chrome = false
        private set
    var navTab: NavTab? = NavTab.HOME
        private set
    private var exploreMode = false
    private var longPressFired = false
    private val longPress = Runnable {
        longPressFired = true
        chrome = !chrome
        onChrome(chrome)
        invalidate()
    }

    private class DismissAnim(val card: Card, val dir: Int, val startMs: Long)

    private val shareAreas = mutableListOf<Pair<Card, RectF>>()
    private val locationAreas = mutableListOf<Pair<NearbyMarker, RectF>>()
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
    private val navIcons = listOf(
        R.drawable.nav_home, R.drawable.nav_explore, R.drawable.nav_memories,
        R.drawable.nav_discover, R.drawable.nav_settings
    ).map { BitmapFactory.decodeResource(resources, it) }
    private val navIconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val exploreGlobeBitmap = BitmapFactory.decodeResource(resources, R.drawable.gemini_globe)
    private val exploreGlobePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun scene(newBoxes: List<Box>, newCards: List<Card>, info: String) {
        boxes = newBoxes
        cards = newCards
        status = info
        invalidate()
    }

    /** Updates HUD scene and AR wall in a single invalidation pass. */
    fun update(
        newBoxes: List<Box>,
        newCards: List<Card>,
        info: String,
        newTiles: List<Tile>,
        newLocations: List<NearbyMarker> = locationMarkers,
        newNearbyCards: List<Card> = nearbyCards,
        newNearbySearchId: Int = nearbySearchId,
        newNearbyLabel: String = nearbyLabel
    ) {
        val searchChanged = newNearbySearchId != nearbySearchId
        val nearbyChanged = nearbyCards != newNearbyCards || searchChanged || nearbyLabel != newNearbyLabel
        val changed = status != info || boxes !== newBoxes || cards !== newCards ||
            tiles !== newTiles || dismissing.isNotEmpty() || note != null ||
            boxes.isNotEmpty() || cards.isNotEmpty() || newTiles.isNotEmpty() ||
            locationMarkers != newLocations || nearbyChanged || fx.hasObjectWaves ||
            abs(nearbyTarget - nearbyScroll) > 0.002f || nearbyDragging
        boxes = newBoxes
        cards = newCards
        status = info
        tiles = newTiles
        locationMarkers = newLocations
        nearbyCards = newNearbyCards
        nearbyLabel = newNearbyLabel
        if (searchChanged) {
            nearbySearchId = newNearbySearchId
            nearbyScroll = 0f
            nearbyTarget = 0f
            showNearbyCarousel = newNearbyCards.isNotEmpty()
            if (newNearbyCards.isNotEmpty()) focusedId = newNearbyCards.first().id
        } else if (newNearbyCards.isEmpty()) {
            showNearbyCarousel = false
            nearbyScroll = 0f
            nearbyTarget = 0f
        } else {
            val maxIdx = (newNearbyCards.size - 1).toFloat()
            nearbyTarget = nearbyTarget.coerceIn(0f, maxIdx)
            if (!nearbyDragging) nearbyScroll = nearbyScroll.coerceIn(-0.35f, maxIdx + 0.35f)
        }
        if (changed) invalidate()
    }

    /** Plays a swipe-away animation for a card dismissed via a real-life hand gesture. */
    fun animateDismiss(card: Card, dir: Int) {
        dismissing.add(DismissAnim(card, if (dir >= 0) 1 else -1, SystemClock.uptimeMillis()))
        if (focusedId == card.id) focusedId = -1
        invalidate()
    }

    private var tiles = listOf<Tile>()
    private var locationMarkers = listOf<NearbyMarker>()
    private var nearbyCards = listOf<Card>()
    private var nearbyLabel = ""
    private var nearbySearchId = 0
    private var showNearbyCarousel = false
    private var nearbyScroll = 0f
    private var nearbyTarget = 0f
    private var nearbyDownScroll = 0f
    private var nearbyDragging = false
    private var nearbyMoved = false
    private var nearbyVelocityTracker: VelocityTracker? = null
    private val nearbyHitBack = RectF()
    private val nearbyHitShowCards = RectF()
    private val nearbyHitCards = ArrayList<Pair<Int, RectF>>()
    private var nearbyActiveIcons: RefCard.Icons? = null
    private val nearbyTmpRect = RectF()
    private var exploreGlobeVisible = false
    private var exploreGlobeX = 0f
    private var exploreGlobeY = 0f
    private var exploreMapBitmap: Bitmap? = null
    private var exploreMapCorners: FloatArray? = null
    private var exploreMapRadiusMeters: Int = 1000
    private var exploreTransitionAt = 0L
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var opened: Tile? = null
    private val searchArea = RectF()

    fun wall(t: List<Tile>) { tiles = t; invalidate() }

    fun setNavTab(tab: NavTab?) { navTab = tab; invalidate() }

    fun setExploreMode(active: Boolean) {
        if (exploreMode != active) {
            exploreMode = active
            if (!active) showNearbyCarousel = false
            invalidate()
        }
    }

    fun focusCard(id: Int) { focusedId = id; invalidate() }

    fun clearNearby() {
        nearbyCards = emptyList()
        nearbyLabel = ""
        showNearbyCarousel = false
        nearbyScroll = 0f
        nearbyTarget = 0f
        nearbyDragging = false
        nearbyMoved = false
        nearbyVelocityTracker?.recycle()
        nearbyVelocityTracker = null
        invalidate()
    }

    fun closeNearbyCarousel(): Boolean {
        if (!showNearbyCarousel) return false
        showNearbyCarousel = false
        invalidate()
        return true
    }

    fun focusNearbyCard(id: Int, openCarousel: Boolean = true) {
        val idx = nearbyCards.indexOfFirst { it.id == id }
        if (idx < 0) return
        if (!showNearbyCarousel && openCarousel) {
            nearbyScroll = idx.toFloat()
        }
        nearbyTarget = idx.toFloat()
        focusedId = id
        if (openCarousel) showNearbyCarousel = true
        invalidate()
    }

    fun setExploreGlobe(visible: Boolean, x: Float = 0f, y: Float = 0f) {
        exploreGlobeVisible = visible
        if (visible) { exploreGlobeX = x; exploreGlobeY = y }
        invalidate()
    }

    fun setExploreMap(bitmap: Bitmap?, corners: FloatArray?, radiusMeters: Int = 1000) {
        if (exploreMapCorners == null && corners != null) exploreTransitionAt = SystemClock.uptimeMillis()
        if (corners == null && bitmap == null) exploreTransitionAt = 0L
        exploreMapBitmap = bitmap
        exploreMapCorners = corners
        exploreMapRadiusMeters = radiusMeters.coerceAtLeast(100)
        invalidate()
    }

    fun removeTile(id: Long) {
        tiles = tiles.filterNot { it.id == id }
        if (opened?.id == id) opened = null
        invalidate()
    }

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

    private var noteAt = 0L
    fun note(message: String?) { if (message != note) noteAt = SystemClock.uptimeMillis(); note = message; invalidate() }

    private fun barTop() = height - 84 * dp

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val bar = RectF(12 * dp, barTop() + 6 * dp, width - 12 * dp, height - 8 * dp)
        if (memoriesMode) {
            if (e.actionMasked == MotionEvent.ACTION_DOWN && bar.contains(e.x, e.y)) {
                val slot = ((e.x - bar.left) / bar.width() * NavTab.values().size).toInt()
                    .coerceIn(0, NavTab.values().lastIndex)
                val tab = NavTab.values()[slot]
                navTab = tab
                opened = null
                onNavigate(tab)
                performClick()
                return true
            }
            return false
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN && bar.contains(e.x, e.y)) {
            removeCallbacks(longPress)
            nearbyDragging = false
            val slot = ((e.x - bar.left) / bar.width() * NavTab.values().size).toInt()
                .coerceIn(0, NavTab.values().lastIndex)
            val tab = NavTab.values()[slot]
            navTab = tab
            opened = null
            onNavigate(tab)
            invalidate()
            performClick()
            return true
        }
        if (nearbyCards.isNotEmpty() && showNearbyCarousel && (navTab == NavTab.EXPLORE || exploreMode) && !intro.active) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchStartX = e.x
                    touchStartY = e.y
                    longPressFired = false
                    nearbyDownScroll = nearbyScroll
                    nearbyDragging = true
                    nearbyMoved = false
                    nearbyVelocityTracker?.recycle()
                    nearbyVelocityTracker = VelocityTracker.obtain().also { it.addMovement(e) }
                    postDelayed(longPress, 600)
                }
                MotionEvent.ACTION_MOVE -> if (nearbyDragging) {
                    nearbyVelocityTracker?.addMovement(e)
                    val dx = e.x - touchStartX
                    val dy = e.y - touchStartY
                    if (hypot(dx, dy) > 8f * dp) {
                        nearbyMoved = true
                        removeCallbacks(longPress)
                    }
                    if (nearbyMoved) {
                        val stepPx = max(180f * dp, min(width * 0.56f, 250f * dp) * 1.06f)
                        nearbyScroll = (nearbyDownScroll - dx / stepPx)
                            .coerceIn(-0.35f, max(0, nearbyCards.size - 1) + 0.35f)
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    if (nearbyDragging) {
                        nearbyDragging = false
                        nearbyVelocityTracker?.addMovement(e)
                        nearbyVelocityTracker?.computeCurrentVelocity(1000)
                        val vx = nearbyVelocityTracker?.xVelocity ?: 0f
                        nearbyVelocityTracker?.recycle()
                        nearbyVelocityTracker = null

                        if (nearbyMoved && nearbyCards.isNotEmpty()) {
                            val fling = when {
                                vx < -450f -> 1
                                vx > 450f -> -1
                                else -> 0
                            }
                            val base = if (fling != 0) nearbyDownScroll.roundToInt() + fling else nearbyScroll.roundToInt()
                            nearbyTarget = base.coerceIn(0, nearbyCards.size - 1).toFloat()
                            focusedId = nearbyCards[nearbyTarget.toInt()].id
                            invalidate()
                        } else if (!nearbyMoved && !longPressFired && e.actionMasked == MotionEvent.ACTION_UP) {
                            tapNearbyCarousel(e.x, e.y)
                            performClick()
                        }
                    }
                }
            }
            return true
        }
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = e.x
                touchStartY = e.y
                longPressFired = false
                postDelayed(longPress, 600)
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                val dx = e.x - touchStartX
                val startsOnAction = closeAreas.any { it.second.contains(touchStartX, touchStartY) } ||
                    saveAreas.any { it.second.contains(touchStartX, touchStartY) } ||
                    speakAreas.any { it.second.contains(touchStartX, touchStartY) } ||
                    shareAreas.any { it.second.contains(touchStartX, touchStartY) } ||
                    locationAreas.any { it.second.contains(touchStartX, touchStartY) }
                // slide a card sideways to dismiss it; Discover then brings up the next one
                val dy = e.y - touchStartY
                val under = cardAreas.lastOrNull { it.second.contains(touchStartX, touchStartY) }
                if (under != null && !startsOnAction && abs(dx) > 64 * dp && abs(dx) > abs(dy) * 1.4f &&
                    touchStartY < barTop()) {
                    cards.firstOrNull { it.id == under.first }?.let { c ->
                        animateDismiss(c, if (dx > 0f) 1 else -1)
                        onClose(c.id)
                    }
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> removeCallbacks(longPress)
        }
        if (e.action != MotionEvent.ACTION_DOWN) return true
        if (intro.tap(e.x, e.y)) {
            invalidate()
            return true
        } else if (mode == Mode.CARDS) {
            val t = opened
            if (t != null) {
                when (openButtons.indexOfFirst { it.contains(e.x, e.y) }) {
                    1 -> onRead(t.body.substringBeforeLast('\n'))
                    2 -> onShare("${t.name}: ${t.body}")
                    0 -> onTileUnsave(t)
                    else -> opened = null
                }
            } else if (searchArea.contains(e.x, e.y)) onLibrary()
            else opened = tiles.lastOrNull { area(it).contains(e.x, e.y) }
        } else {
            val inExplore = navTab == NavTab.EXPLORE || exploreMode
            val showCardsTap = inExplore && !nearbyHitShowCards.isEmpty && nearbyHitShowCards.contains(e.x, e.y)
            val location = if (inExplore) locationAreas.lastOrNull { it.second.contains(e.x, e.y) } else null
            val close = closeAreas.lastOrNull { it.second.contains(e.x, e.y) }
            val card = cardAreas.lastOrNull { it.second.contains(e.x, e.y) }
            val save = saveAreas.lastOrNull { it.second.contains(e.x, e.y) }
            val speak = speakAreas.lastOrNull { it.second.contains(e.x, e.y) }
            val share = shareAreas.lastOrNull { it.second.contains(e.x, e.y) }
            when {
                showCardsTap -> {
                    showNearbyCarousel = true
                    if (nearbyCards.isNotEmpty()) {
                        focusedId = nearbyCards[nearbyTarget.roundToInt().coerceIn(0, nearbyCards.lastIndex)].id
                    }
                }
                location != null -> onLocationSelect(location.first)
                navTab == NavTab.DISCOVER && !inExplore && fx.hit(e.x, e.y)?.let { id -> onMarkerTap(id); true } == true -> {}
                share != null -> onShare("${share.first.title}: ${share.first.body}")
                save != null -> onSave(save.first)
                speak != null -> onSpeak(speak.first)
                close != null -> onClose(close.first)
                card != null -> focusedId = card.first
                else -> {
                    val box = boxes.filter { it.rect.contains(e.x, e.y) }
                        .minByOrNull { it.rect.width() * it.rect.height() }
                        ?: boxes.filter { b ->
                            val mx = max(28 * dp, b.rect.width() * 0.12f)
                            val my = max(28 * dp, b.rect.height() * 0.12f)
                            e.x >= b.rect.left - mx && e.x <= b.rect.right + mx &&
                                e.y >= b.rect.top - my && e.y <= b.rect.bottom + my
                        }.minByOrNull { b ->
                            val dx = max(max(b.rect.left - e.x, 0f), e.x - b.rect.right)
                            val dy = max(max(b.rect.top - e.y, 0f), e.y - b.rect.bottom)
                            dx * dx + dy * dy
                        }
                    box?.let {
                        if (mode == Mode.TEXT) it.transcript?.let(onReadText)
                        else onPick(it, e.x, e.y)
                    }
                }
            }
        }
        invalidate()
        performClick()
        return true
    }

    private fun tapNearbyCarousel(x: Float, y: Float) {
        if (!nearbyHitBack.isEmpty && nearbyHitBack.contains(x, y)) {
            closeNearbyCarousel()
            return
        }
        val focusedIdx = nearbyScroll.roundToInt().coerceIn(0, max(0, nearbyCards.size - 1))
        val focusedCard = nearbyCards.getOrNull(focusedIdx)
        val icons = nearbyActiveIcons
        if (focusedCard != null && icons != null) {
            when {
                icons.close.contains(x, y) -> { closeNearbyCarousel(); return }
                icons.chat.contains(x, y) -> { onSpeak(focusedCard); return }
                icons.share.contains(x, y) -> { onShare("${focusedCard.title}: ${focusedCard.body}"); return }
                icons.heart.contains(x, y) -> { onSave(focusedCard.id); return }
            }
        }
        nearbyHitCards.lastOrNull { it.second.contains(x, y) }?.let { (idx, _) ->
            if (idx != focusedIdx) {
                nearbyTarget = idx.toFloat()
                focusedId = nearbyCards[idx].id
                invalidate()
            }
            return
        }
        locationAreas.lastOrNull { it.second.contains(x, y) }?.let { (marker, _) ->
            onLocationSelect(marker)
            return
        }
        closeNearbyCarousel()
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
        closeAreas.clear(); cardAreas.clear(); saveAreas.clear(); speakAreas.clear(); shareAreas.clear(); locationAreas.clear()
        nearbyHitBack.setEmpty(); nearbyHitShowCards.setEmpty(); nearbyHitCards.clear(); nearbyActiveIcons = null
        if (memoriesMode) {
            intro.draw(canvas, width, height, now)
            note?.let { drawNote(canvas, it, tSec) }
            if (chrome) drawHeader(canvas, tSec)
            drawBar(canvas)
            if (note != null) postInvalidateOnAnimation()
            return
        }
        // Vision mode keeps its detections for touch only; the blue boxes are drawn in Text mode alone.
        if (mode == Mode.TEXT) boxes.forEach { b ->
            line.color = Color.rgb(0, 220, 255); line.strokeWidth = 2.5f * dp
            canvas.drawRoundRect(b.rect, 4 * dp, 4 * dp, line)
            val d = b.metres?.let { "  d: %.1f m".format(it) } ?: ""
            val caption = if (mode == Mode.TEXT) "READ ${b.name.uppercase()}"
            else "${if (b.inferred) "POSSIBLE " else ""}${b.name.uppercase()} ${(b.score * 100).toInt()}%$d"
            label(canvas, caption,
                b.rect.left, b.rect.top - 28 * dp, line.color)
        }
        val inExplore = navTab == NavTab.EXPLORE || exploreMode
        val inDiscover = navTab == NavTab.DISCOVER && !inExplore && !intro.active
        if (inExplore) {
            drawExploreMap(canvas)
            val globeAlpha = if (exploreTransitionAt == 0L) 1f else
                (1f - (now - exploreTransitionAt) / 850f).coerceIn(0f, 1f)
            if (exploreGlobeVisible) drawExploreGlobe(canvas, exploreGlobeX, exploreGlobeY, 1f)
            else if (globeAlpha > 0f && exploreTransitionAt != 0L)
                drawExploreGlobe(canvas, exploreGlobeX, exploreGlobeY, globeAlpha)
        }
        if (inDiscover) fx.draw(canvas, width, height, now)
        else if (mode == Mode.VISION && !inExplore && !intro.active) fx.drawObjectWaves(canvas, width, height, now)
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
        if (inExplore) {
            drawLocationPins(canvas)
            if (nearbyCards.isNotEmpty()) drawNearbyCarousel(canvas, tSec)
        }
        intro.draw(canvas, width, height, now)
        val latest = if (mode == Mode.CARDS || inExplore || exploreMapCorners != null || nearbyCards.isNotEmpty()) null else
            cards.firstOrNull { it.id == focusedId } ?: cards.maxByOrNull { it.id }
        if (latest != null) {
            drawCaption(canvas, latest.x, latest.y,
                latest.obj.ifEmpty { latest.title.lowercase() }.replaceFirstChar { it.uppercase() },
                latest.topic.ifEmpty { Knowledge.facts[latest.obj.ifEmpty { latest.title.lowercase() }]?.title ?: "Explore" }
                    .replaceFirstChar { it.uppercase() })
            rects[latest.id]?.let { drawIriSubtitle(canvas, it, tSec) }
        } else if (note != null && !intro.active && !inExplore && exploreMapCorners == null && nearbyCards.isEmpty()) {
            // no card yet: Iri sits left of centre and talks, as in frames 42-51 of the capture
            drawIriSubtitle(canvas, RectF(width * 0.12f, height * 0.58f, width * 0.12f + 1f, height * 0.58f + 1f), tSec)
        }
        if (chrome) drawHeader(canvas, tSec)
        if (latest == null && intro.active) note?.let { drawNote(canvas, it, tSec) }
        drawBar(canvas)

        if (dismissing.isNotEmpty() || note != null || latest != null || fx.hasObjectWaves || (inDiscover && fx.active) ||
            (inExplore && exploreTransitionAt != 0L && now - exploreTransitionAt < 850L) ||
            (inExplore && nearbyCards.isNotEmpty() && showNearbyCarousel && (abs(nearbyTarget - nearbyScroll) > 0.002f || nearbyDragging))) {
            postInvalidateOnAnimation()
        }
    }

    private val rects = HashMap<Int, RectF>()

    private fun drawExploreMap(canvas: Canvas) {
        val corners = exploreMapCorners ?: return
        if (corners.size < 8) return
        val progress = if (exploreTransitionAt == 0L) 1f else
            ((SystemClock.uptimeMillis() - exploreTransitionAt) / 850f).coerceIn(0f, 1f)
        val alphaSave = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (progress * 255).toInt())
        val path = Path().apply {
            moveTo(corners[0], corners[1]); lineTo(corners[2], corners[3])
            lineTo(corners[4], corners[5]); lineTo(corners[6], corners[7]); close()
        }
        val save = canvas.save()
        canvas.clipPath(path)
        val bitmap = exploreMapBitmap
        if (bitmap != null && !bitmap.isRecycled) {
            val source = floatArrayOf(0f, 0f, bitmap.width.toFloat(), 0f,
                bitmap.width.toFloat(), bitmap.height.toFloat(), 0f, bitmap.height.toFloat())
            val matrix = Matrix()
            if (matrix.setPolyToPoly(source, 0, corners, 0, 4)) {
                fill.color = Color.WHITE
                canvas.drawBitmap(bitmap, matrix, fill)
            }
        } else {
            fill.color = Color.argb(205, 48, 76, 72)
            canvas.drawPath(path, fill)
            line.color = Color.argb(180, 184, 239, 202)
            line.strokeWidth = 2 * dp
            for (i in 1..5) {
                val f = i / 6f
                val x1 = corners[0] + (corners[2] - corners[0]) * f
                val y1 = corners[1] + (corners[3] - corners[1]) * f
                val x2 = corners[6] + (corners[4] - corners[6]) * f
                val y2 = corners[7] + (corners[5] - corners[7]) * f
                canvas.drawLine(x1, y1, x2, y2, line)
                val ax = corners[0] + (corners[6] - corners[0]) * f
                val ay = corners[1] + (corners[7] - corners[1]) * f
                val bx = corners[2] + (corners[4] - corners[2]) * f
                val by = corners[3] + (corners[5] - corners[3]) * f
                canvas.drawLine(ax, ay, bx, by, line)
            }
        }
        canvas.restoreToCount(save)
        line.color = Color.argb(205, 209, 255, 218)
        line.strokeWidth = 2.5f * dp
        canvas.drawPath(path, line)
        val cx = (corners[0] + corners[2] + corners[4] + corners[6]) * 0.25f
        val cy = (corners[1] + corners[3] + corners[5] + corners[7]) * 0.25f
        val radius = (0..3).map { i -> hypot(corners[i * 2] - cx, corners[i * 2 + 1] - cy) }
            .average().toFloat().coerceAtLeast(1f)
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(cx, cy, radius * 1.35f,
                intArrayOf(Color.argb(115, 255, 248, 211), Color.argb(65, 132, 215, 255), Color.TRANSPARENT),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(cx, cy, radius * 1.35f, glow)
        fill.color = Color.argb(200, 255, 255, 255)
        canvas.drawCircle(cx, cy, 3.5f * dp, fill)
        text.textAlign = Paint.Align.LEFT
        text.textSize = 10f * dp
        text.color = Color.WHITE
        val radiusLabel = when {
            exploreMapRadiusMeters < 1000 -> "$exploreMapRadiusMeters m"
            exploreMapRadiusMeters % 1000 == 0 -> "${exploreMapRadiusMeters / 1000} km"
            else -> "%.1f km".format(exploreMapRadiusMeters / 1000f)
        }
        val labelX = corners[6].coerceIn(8 * dp, max(8 * dp, width - 160 * dp))
        val labelY = min(barTop() - 10 * dp, max(24 * dp, corners[7] - 8 * dp))
        canvas.drawText("$radiusLabel radius  ·  © OpenStreetMap", labelX, labelY, text)
        text.textAlign = Paint.Align.CENTER
        text.typeface = bold
        canvas.restoreToCount(alphaSave)
    }

    private fun drawExploreGlobe(canvas: Canvas, x: Float, y: Float, alpha: Float) {
        val radius = 52 * dp
        val layer = canvas.saveLayerAlpha(x - 145 * dp, y - 90 * dp, x + 145 * dp,
            y + 120 * dp, (alpha.coerceIn(0f, 1f) * 255).toInt())
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(x, y, radius * 1.5f,
                intArrayOf(Color.argb(105, 116, 201, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(x, y, radius * 1.5f, halo)
        canvas.drawBitmap(exploreGlobeBitmap, null,
            RectF(x - radius, y - radius, x + radius, y + radius), exploreGlobePaint)
        fill.color = Color.argb(220, 24, 20, 31)
        val label = RectF(x - 132 * dp, y + radius + 10 * dp, x + 132 * dp, y + radius + 46 * dp)
        canvas.drawRoundRect(label, 18 * dp, 18 * dp, fill)
        text.textAlign = Paint.Align.CENTER
        text.textSize = 14f * dp
        text.color = Color.WHITE
        canvas.drawText("What would you like to explore?", x, label.centerY() + 5 * dp, text)
        text.typeface = bold
        canvas.restoreToCount(layer)
    }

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
            cardAreas.add(c.id to r)
        }
    }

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
        val slot = bar.width() / NavTab.values().size
        val halfPill = min(34 * dp, slot * 0.44f)
        NavTab.values().forEachIndexed { i, tab ->
            val on = tab == navTab
            val cx = bar.left + slot * (i + 0.5f)
            val cy = bar.centerY()
            if (on) {
                fill.color = Theme.blush
                canvas.drawRoundRect(
                    cx - halfPill, cy - 16 * dp, cx + halfPill, cy + 16 * dp,
                    16 * dp, 16 * dp, fill
                )
            }
            icon(canvas, i, cx, cy, if (on) Theme.ink else Theme.blush)
        }
    }

    private fun drawNearbyCarousel(canvas: Canvas, tSec: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || nearbyCards.isEmpty()) return
        val topY = if (chrome) 62f * dp else 22f * dp

        if (!showNearbyCarousel) {
            val label = "Cards  ·  ${nearbyCards.size}"
            text.typeface = medium; text.textSize = 12f * dp
            val pw = max(108f * dp, text.measureText(label) + 26f * dp)
            nearbyHitShowCards.set(14f * dp, topY, 14f * dp + pw, topY + 34f * dp)
            drawPill(canvas, nearbyHitShowCards, label, Color.argb(150, 18, 24, 34), 1f)
            text.typeface = bold
            text.textAlign = Paint.Align.CENTER
            return
        }

        if (!nearbyDragging) nearbyScroll += (nearbyTarget - nearbyScroll) * 0.18f

        fill.color = Color.argb(52, 6, 10, 18)
        canvas.drawRect(0f, 0f, w, h, fill)

        nearbyHitBack.set(14f * dp, topY, 106f * dp, topY + 34f * dp)
        drawPill(canvas, nearbyHitBack, "← Map", Color.argb(150, 18, 24, 34), 1f)

        val focusedIdx = nearbyScroll.roundToInt().coerceIn(0, nearbyCards.size - 1)
        val prefix = if (nearbyLabel.isNotEmpty()) nearbyLabel.replaceFirstChar { it.uppercase() } else "Explore"
        val badgeText = "$prefix  ·  ${focusedIdx + 1} / ${nearbyCards.size}"
        text.typeface = medium; text.textSize = 12f * dp
        val badgeW = max(72f * dp, text.measureText(badgeText) + 26f * dp)
        nearbyTmpRect.set(w - 14f * dp - badgeW, topY, w - 14f * dp, topY + 34f * dp)
        drawPill(canvas, nearbyTmpRect, badgeText, Color.argb(140, 18, 24, 34), 1f)

        nearbyTarget = nearbyTarget.coerceIn(0f, (nearbyCards.size - 1).toFloat())
        val cw = min(w * 0.56f, 250f * dp).coerceAtLeast(165f * dp)
        val ch = cw * 157f / 110f
        val step = cw * 1.06f
        val cyRow = min(h * 0.50f, (h - 84f * dp - ch * 0.5f - 46f * dp).coerceAtLeast(h * 0.44f))

        val order = nearbyCards.indices.sortedByDescending { abs(it - nearbyScroll) }
        for (i in order) {
            val d = i - nearbyScroll
            if (abs(d) > 1.75f) continue
            val sc = 1f - 0.14f * min(abs(d), 1f)
            val al = 1f - 0.28f * min(abs(d), 1f)
            val cx = w * 0.5f + d * step
            val c = nearbyCards[i]
            val drawnW = cw * sc
            val drawnH = ch * sc
            val r = RectF(cx - drawnW / 2f, cyRow - drawnH / 2f, cx + drawnW / 2f, cyRow + drawnH / 2f)
            val colour = Palette.of(c.title)
            val cleanTag = c.title.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotBlank() }
                .joinToString("") { it.replaceFirstChar { ch -> ch.uppercase() } }
            val tags = if (cleanTag.isNotEmpty()) "#$cleanTag #Explore" else "#Explore"
            val body = c.body.substringBeforeLast('\n')

            val icons = RefCard.draw(
                canvas, r, true, colour, c.picture, body, tags,
                saved = c.saved, t = tSec, medium = medium, alpha = al, preservePhotoAspect = false
            )
            nearbyHitCards.add(i to r)
            if (i == focusedIdx && abs(d) < 0.35f) {
                nearbyActiveIcons = icons
            }
        }
        text.typeface = bold
        text.textAlign = Paint.Align.CENTER
    }

    private fun drawPill(canvas: Canvas, r: RectF, label: String, bg: Int, alpha: Float = 1f) {
        fill.color = bg; fill.alpha = (Color.alpha(bg) * alpha).toInt()
        canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, fill); fill.alpha = 255
        line.color = Color.argb((150 * alpha).toInt(), 255, 255, 255); line.strokeWidth = 1f * dp
        canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, line)
        text.typeface = medium; text.textAlign = Paint.Align.CENTER; text.textSize = 12f * dp
        text.color = Color.argb((255 * alpha).toInt(), 255, 255, 255)
        canvas.drawText(label, r.centerX(), r.centerY() + 4.2f * dp, text)
    }

    private fun drawLocationPins(canvas: Canvas) {
        val activeNearbyId = if (nearbyCards.isNotEmpty()) {
            val idx = nearbyTarget.roundToInt().coerceIn(0, nearbyCards.lastIndex)
            nearbyCards[idx].id
        } else -1
        locationMarkers.forEach { marker ->
            if (marker.x !in 0f..width.toFloat() || marker.y !in 0f..barTop().toFloat()) return@forEach
            val selected = marker.id.substringBefore(':').toIntOrNull() == activeNearbyId
            if (selected) {
                line.color = Color.argb(220, 255, 255, 255)
                line.strokeWidth = 2f * dp
                canvas.drawCircle(marker.x, marker.y - 8 * dp, 12 * dp, line)
            }
            fill.color = if (selected) Color.rgb(255, 110, 130) else Color.rgb(255, 74, 104)
            canvas.drawCircle(marker.x, marker.y - 8 * dp, 8 * dp, fill)
            canvas.drawPath(Path().apply {
                moveTo(marker.x - 5 * dp, marker.y - 3 * dp)
                lineTo(marker.x, marker.y + 5 * dp)
                lineTo(marker.x + 5 * dp, marker.y - 3 * dp)
                close()
            }, fill)
            fill.color = Color.WHITE
            canvas.drawCircle(marker.x, marker.y - 8 * dp, 3 * dp, fill)
            locationAreas += marker to RectF(marker.x - 20 * dp, marker.y - 31 * dp,
                marker.x + 20 * dp, marker.y + 13 * dp)
        }
        text.typeface = bold
        text.textAlign = Paint.Align.CENTER
    }

    private fun icon(canvas: Canvas, i: Int, x: Float, y: Float, colour: Int) {
        val bitmap = navIcons[i]
        val size = 31 * dp
        navIconPaint.colorFilter = PorterDuffColorFilter(colour, PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(bitmap, null, RectF(x - size / 2f, y - size / 2f, x + size / 2f, y + size / 2f), navIconPaint)
        navIconPaint.colorFilter = null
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
