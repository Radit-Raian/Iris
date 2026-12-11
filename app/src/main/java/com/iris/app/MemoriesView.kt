package com.iris.app

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.*

data class MemoryProjection(val x: Float, val y: Float, val width: Float, val depth: Float)

data class MemorySlot(val card: Saved, val lx: Float, val ly: Float, val lz: Float, val widthM: Float)

/** Builds an even, non-overlapping 3D gallery layout around the viewer. */
object MemoryLayout {
    fun build(cards: List<Saved>): List<MemorySlot> {
        if (cards.isEmpty()) return emptyList()
        val ordered = cards.sortedWith(compareBy<Saved> { it.name.lowercase() }.thenBy { it.id })
        val n = ordered.size
        val rows = when {
            n <= 4 -> 1
            n <= 10 -> 2
            else -> 3
        }
        val elevationsDeg = when (rows) {
            1 -> floatArrayOf(3f)
            2 -> floatArrayOf(-8f, 12f)
            else -> floatArrayOf(-16f, 2f, 20f)
        }
        val base = n / rows
        val rem = n % rows
        val rowCounts = IntArray(rows) { r ->
            when {
                rows == 3 && rem == 1 -> base + if (r == 1) 1 else 0
                rows == 3 && rem == 2 -> base + if (r != 1) 1 else 0
                else -> base + if (r < rem) 1 else 0
            }
        }
        val maxCols = rowCounts.maxOrNull() ?: 1
        val fullCircle = maxCols > 1 && maxCols * 20.4f >= 360f
        val allEqual = rowCounts.all { it == maxCols }

        val rowBuckets = Array(rows) { ArrayList<Saved>(rowCounts[it]) }
        var idx = 0
        for (c in 0 until maxCols) {
            for (r in 0 until rows) {
                if (rowBuckets[r].size < rowCounts[r] && idx < n) {
                    rowBuckets[r].add(ordered[idx++])
                }
            }
        }

        val slots = ArrayList<MemorySlot>(n)
        for (row in 0 until rows) {
            val rowCards = rowBuckets[row]
            val count = rowCards.size
            if (count == 0) continue
            val stepDeg = when {
                count <= 1 -> 0f
                fullCircle -> 360f / count
                else -> 20.4f
            }
            val halfCols = (count - 1) * 0.5f
            val staggerDeg = if (rows > 1 && count > 1 && allEqual) (row - (rows - 1) * 0.5f) * (stepDeg / rows) else 0f
            val elevRad = Math.toRadians(elevationsDeg[row].toDouble()).toFloat()
            // Subtle, regular per-row depth keeps card sizes harmonious while adding 3D parallax.
            val radius = 4.25f + (row - (rows - 1) * 0.5f) * 0.14f
            val horiz = radius * cos(elevRad)
            val ly = radius * sin(elevRad)

            for (col in rowCards.indices) {
                val thetaDeg = (col - halfCols) * stepDeg + staggerDeg
                val thetaRad = Math.toRadians(thetaDeg.toDouble()).toFloat()
                val lx = horiz * sin(thetaRad)
                val lz = -horiz * cos(thetaRad)
                slots.add(MemorySlot(rowCards[col], lx, ly, lz, 0.78f))
            }
        }
        return slots
    }
}

/**
 * Spatial 3D Memories gallery + foreground swipeable card deck.
 * All cards float spatially static in the 3D background; tapping a card or asking by voice
 * opens the foreground swipeable carousel while keeping the 3D background intact.
 */
class MemoriesView(
    context: Context,
    allCards: List<Saved>,
    carouselCards: List<Saved>,
    private val queryLabel: String,
    private val bold: Typeface,
    private val medium: Typeface,
    private val onUnsave: (Saved) -> Unit,
    private val onSpeak: (Saved) -> Unit,
    private val onShare: (Saved) -> Unit,
    private val onCarouselChanged: (Boolean) -> Unit = {},
    private val onCardsPruned: (all: List<Saved>, carousel: List<Saved>, removed: Saved) -> Unit = { _, _, _ -> },
    initialShowCarousel: Boolean
) : View(context) {

    private val dp = resources.displayMetrics.density
    private val allCards = allCards.filter { it.image.isNotBlank() }.toMutableList()
    private val carouselCards = carouselCards.filter { it.image.isNotBlank() }.toMutableList()
    private var slots = MemoryLayout.build(this.allCards)
    private var filterLabel = queryLabel.trim()

    private val bitmaps = ConcurrentHashMap<Long, Bitmap>()
    private val loadingBitmaps = ConcurrentHashMap.newKeySet<Long>()
    private val failedBitmaps = ConcurrentHashMap.newKeySet<Long>()
    private val bitmapLoader: ExecutorService = Executors.newFixedThreadPool(3) { task ->
        Thread(task, "memories-img").apply { isDaemon = true }
    }
    @Volatile
    private var disposed = false
    private val t0 = SystemClock.uptimeMillis()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val photoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clipPath = Path()
    private val tmpRect = RectF()
    private val picRect = RectF()
    private val srcRect = Rect()

    @Volatile
    private var spatialPositions: Map<Long, MemoryProjection> = emptyMap()
    private val fallbackPositions = LinkedHashMap<Long, MemoryProjection>()
    private var fallbackYaw = 0f
    private var fallbackPitch = 0f

    var showCarousel = initialShowCarousel
        private set

    private var scroll = 0f
    private var target = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downScroll = 0f
    private var dragging = false
    private var moved = false
    private var velocityTracker: VelocityTracker? = null

    private val hitBack = RectF()
    private val hitUnsave = RectF()
    private var activeIcons: RefCard.Icons? = null
    private val hitTiles = ArrayList<Pair<Long, RectF>>()
    private val hitCards = ArrayList<Pair<Int, RectF>>()

    init {
        preloadBitmaps(this.allCards)
        preloadBitmaps(this.carouselCards)
    }

    fun setSpatialPositions(positions: Map<Long, MemoryProjection>) {
        spatialPositions = positions
        postInvalidateOnAnimation()
    }

    fun closeCarousel(): Boolean {
        if (!showCarousel) return false
        showCarousel = false
        onCarouselChanged(false)
        invalidate()
        return true
    }

    private fun preloadBitmaps(list: List<Saved>) {
        list.forEach { requestBitmap(it) }
    }

    private fun requestBitmap(c: Saved): Bitmap? {
        bitmaps[c.id]?.let { if (!it.isRecycled) return it }
        if (disposed || c.image.isBlank() || failedBitmaps.contains(c.id) || !loadingBitmaps.add(c.id)) return null
        bitmapLoader.execute {
            if (disposed) { loadingBitmaps.remove(c.id); return@execute }
            val decoded = decodeDownsampled(c.image, 480)
            if (decoded != null && !decoded.isRecycled && !disposed) {
                bitmaps[c.id] = decoded
            } else {
                decoded?.recycle()
                failedBitmaps.add(c.id)
                if (!disposed) post {
                    if (disposed) return@post
                    val removedAll = allCards.removeAll { it.id == c.id }
                    val removedCar = carouselCards.removeAll { it.id == c.id }
                    if (removedAll || removedCar) {
                        if (removedAll) slots = MemoryLayout.build(allCards)
                        val maxIdx = max(0, carouselCards.size - 1).toFloat()
                        target = target.coerceIn(0f, maxIdx)
                        scroll = scroll.coerceIn(0f, maxIdx)
                        onCardsPruned(allCards.toList(), carouselCards.toList(), c)
                        invalidate()
                    }
                }
            }
            loadingBitmaps.remove(c.id)
            if (!disposed) postInvalidate()
        }
        return null
    }

    private fun decodeDownsampled(source: String, maxDim: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (source.startsWith("asset:")) {
                val assetPath = source.removePrefix("asset:")
                context.assets.open(assetPath).use { BitmapFactory.decodeStream(it, null, bounds) }
                val sample = computeSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                context.assets.open(assetPath).use { BitmapFactory.decodeStream(it, null, opts) }
            } else {
                BitmapFactory.decodeFile(source, bounds)
                val sample = computeSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeFile(source, opts)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun computeSampleSize(w: Int, h: Int, maxDim: Int): Int {
        var sample = 1
        var cw = w; var ch = h
        while (cw / 2 >= maxDim && ch / 2 >= maxDim) {
            cw /= 2; ch /= 2; sample *= 2
        }
        return sample
    }

    private fun ease(x: Float): Float {
        val p = x.coerceIn(0f, 1f)
        return 1f - (1f - p).pow(3)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val t = (SystemClock.uptimeMillis() - t0) / 1000f

        if (!dragging) scroll += (target - scroll) * 0.18f
        hitTiles.clear()
        hitCards.clear()
        hitBack.setEmpty()
        hitUnsave.setEmpty()
        activeIcons = null

        val positions = spatialPositions.ifEmpty { computeFallbackPositions(w, h) }
        val bgAlpha = if (showCarousel) 0.52f else 1f
        drawBackground3D(canvas, w, h, t, positions, bgAlpha)

        if (showCarousel) {
            drawCarousel(canvas, w, h, t)
        } else if (allCards.isEmpty()) {
            drawEmptyHint(canvas, w, h)
        }

        // Keep animating while scrolling or fading in
        if (abs(target - scroll) > 0.002f || dragging || t < 0.8f) {
            postInvalidateOnAnimation()
        }
    }

    /** Fallback 3D projection before ARCore tracking locks in, so cards always appear immediately. */
    private fun computeFallbackPositions(w: Float, h: Float): Map<Long, MemoryProjection> {
        fallbackPositions.clear()
        val cy = cos(fallbackYaw); val sy = sin(fallbackYaw)
        val cp = cos(fallbackPitch); val sp = sin(fallbackPitch)
        val focal = h / (2f * tan(Math.toRadians(31.0)).toFloat())
        for (slot in slots) {
            // World -> yaw -> pitch -> camera space
            val x1 = slot.lx * cy - slot.lz * sy
            val z1 = slot.lx * sy + slot.lz * cy
            val y2 = slot.ly * cp - z1 * sp
            val z2 = slot.ly * sp + z1 * cp
            val depth = -z2
            if (depth <= 0.35f) continue
            val sx = w * 0.5f + (x1 / depth) * focal
            val syScreen = h * 0.48f - (y2 / depth) * focal
            val tw = (slot.widthM / depth) * focal
            if (sx + tw < -40f || sx - tw > w + 40f || syScreen + tw * 1.4f < -40f || syScreen - tw * 1.4f > h + 40f) {
                continue
            }
            fallbackPositions[slot.card.id] = MemoryProjection(sx, syScreen, tw, depth)
        }
        return fallbackPositions
    }

    private fun drawBackground3D(
        canvas: Canvas,
        w: Float,
        h: Float,
        t: Float,
        positions: Map<Long, MemoryProjection>,
        layerAlpha: Float
    ) {
        val barTop = h - 84f * dp
        val sorted = slots.mapNotNull { slot ->
            val proj = positions[slot.card.id] ?: return@mapNotNull null
            slot to proj
        }.sortedByDescending { it.second.depth }

        for ((index, pair) in sorted.withIndex()) {
            val (slot, proj) = pair
            val appear = ease((t - (index % 6) * 0.03f) / 0.30f)
            if (appear <= 0f) continue
            val cardW = (proj.width * appear).coerceIn(44f * dp, w * 0.36f)
            val cardH = cardW * 150f / 110f
            val x = proj.x
            val y = proj.y + (1f - appear) * 14f * dp
            if (y - cardH * 0.5f > barTop + 12f * dp) continue

            tmpRect.set(x - cardW * 0.5f, y - cardH * 0.5f, x + cardW * 0.5f, y + cardH * 0.5f)
            drawBackgroundCard(canvas, tmpRect, slot.card, requestBitmap(slot.card), layerAlpha * appear)
            if (!showCarousel) {
                hitTiles.add(slot.card.id to RectF(tmpRect.left - 4f * dp, tmpRect.top - 4f * dp,
                    tmpRect.right + 4f * dp, tmpRect.bottom + 4f * dp))
            }
        }
    }

    /** Clean rounded glass photo frame matching the 3D background tiles in reference.png. */
    private fun drawBackgroundCard(
        canvas: Canvas,
        r: RectF,
        card: Saved,
        photo: Bitmap?,
        alpha: Float
    ) {
        val a = (alpha * 255f).toInt().coerceIn(0, 255)
        if (a <= 2) return
        val rad = max(6f, r.width() * 0.08f)
        val inset = max(3f, r.width() * 0.055f)
        val colour = Palette.of(card.name)

        fill.color = Color.argb((78 * alpha).toInt(), 10, 14, 22)
        canvas.drawRoundRect(r, rad, rad, fill)

        val footerH = max(inset * 4.4f, r.height() * 0.27f)
        picRect.set(r.left + inset, r.top + inset, r.right - inset, r.bottom - footerH)
        canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(picRect, rad * 0.65f, rad * 0.65f, Path.Direction.CW)
        canvas.clipPath(clipPath)
        if (photo != null && !photo.isRecycled) {
            photoPaint.alpha = (232 * alpha).toInt()
            val ratio = picRect.width() / max(1f, picRect.height())
            val cw = min(photo.width.toFloat(), photo.height * ratio).toInt().coerceAtLeast(1)
            val ch = min(photo.height.toFloat(), photo.width / ratio).toInt().coerceAtLeast(1)
            srcRect.set((photo.width - cw) / 2, (photo.height - ch) / 2, (photo.width + cw) / 2, (photo.height + ch) / 2)
            canvas.drawBitmap(photo, srcRect, picRect, photoPaint)
            photoPaint.alpha = 255
        } else {
            fill.color = Color.argb((95 * alpha).toInt(), Color.red(colour), Color.green(colour), Color.blue(colour))
            canvas.drawRect(picRect, fill)
        }
        canvas.restore()

        // Crisp subtle corner brackets inside photo
        val cornerLen = picRect.width() * 0.10f
        val pad = picRect.width() * 0.05f
        line.color = Color.argb((210 * alpha).toInt(), 255, 255, 255)
        line.strokeWidth = max(1f, r.width() * 0.015f)
        val l = picRect.left + pad; val rr = picRect.right - pad
        val tp = picRect.top + pad; val bt = picRect.bottom - pad
        canvas.drawLine(l, tp, l + cornerLen, tp, line); canvas.drawLine(l, tp, l, tp + cornerLen, line)
        canvas.drawLine(rr, tp, rr - cornerLen, tp, line); canvas.drawLine(rr, tp, rr, tp + cornerLen, line)
        canvas.drawLine(l, bt, l + cornerLen, bt, line); canvas.drawLine(l, bt, l, bt - cornerLen, line)
        canvas.drawLine(rr, bt, rr - cornerLen, bt, line); canvas.drawLine(rr, bt, rr, bt - cornerLen, line)

        // Glowing glass border
        line.color = Color.argb((200 * alpha).toInt(), 230, 245, 255)
        line.strokeWidth = max(1.1f, r.width() * 0.018f)
        canvas.drawRoundRect(r, rad, rad, line)

        // Two descriptive caption lines in the card footer; filenames stay hidden.
        val maxTextW = (r.width() - inset * 2.2f).coerceAtLeast(16f)
        txt.textAlign = Paint.Align.CENTER
        txt.typeface = medium
        txt.textSize = (r.width() * 0.068f).coerceIn(5.0f * dp, 8.8f * dp)
        txt.color = Color.argb((210 * alpha).toInt(), 220, 232, 248)
        val twoLines = twoCaptionLines(MemorySamples.captionFor(card), maxTextW)
        val lineStep = txt.textSize * 1.22f
        val line1Y = picRect.bottom + footerH * 0.43f
        twoLines.forEachIndexed { idx, lineText ->
            canvas.drawText(lineText, r.centerX(), line1Y + idx * lineStep, txt)
        }
    }

    private fun ellipsize(value: String, maxW: Float): String {
        if (txt.measureText(value) <= maxW) return value
        var end = value.length
        while (end > 1 && txt.measureText(value.substring(0, end) + "…") > maxW) end--
        return value.substring(0, end).trimEnd() + "…"
    }

    private fun twoCaptionLines(caption: String, maxW: Float): List<String> {
        val rawLines = caption.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
        if (rawLines.size >= 2) {
            return listOf(ellipsize(rawLines[0], maxW), ellipsize(rawLines[1], maxW))
        }
        val words = caption.replace('\n', ' ').trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return listOf("A saved moment", "Kept in memories")
        val first = StringBuilder()
        var i = 0
        while (i < words.size) {
            val cand = if (first.isEmpty()) words[i] else "$first ${words[i]}"
            if (txt.measureText(cand) <= maxW) {
                first.clear(); first.append(cand); i++
            } else break
        }
        if (first.isEmpty()) {
            return listOf(ellipsize(words.joinToString(" "), maxW), "A moment to remember")
        }
        val rest = words.drop(i).joinToString(" ")
        return listOf(
            ellipsize(first.toString(), maxW),
            ellipsize(rest.ifBlank { "A moment to remember" }, maxW)
        )
    }

    private fun drawCarousel(canvas: Canvas, w: Float, h: Float, t: Float) {
        // Subtle atmospheric backdrop so foreground cards pop cleanly over 3D background
        fill.color = Color.argb(65, 6, 10, 18)
        canvas.drawRect(0f, 0f, w, h, fill)

        val topY = 22f * dp
        hitBack.set(14f * dp, topY, 128f * dp, topY + 34f * dp)
        pill(canvas, hitBack, "← All cards", Color.argb(150, 18, 24, 34), 1f)

        if (carouselCards.isEmpty()) {
            drawEmptyHint(canvas, w, h, "No matching memories found")
            return
        }

        val focusedIdx = scroll.roundToInt().coerceIn(0, carouselCards.size - 1)
        val badgeText = if (filterLabel.isNotEmpty()) {
            "${filterLabel.replaceFirstChar { it.uppercase() }}  ·  ${focusedIdx + 1} / ${carouselCards.size}"
        } else {
            "${focusedIdx + 1} / ${carouselCards.size}"
        }
        txt.typeface = medium; txt.textSize = 12f * dp
        val badgeW = max(72f * dp, txt.measureText(badgeText) + 26f * dp)
        tmpRect.set(w - 14f * dp - badgeW, topY, w - 14f * dp, topY + 34f * dp)
        pill(canvas, tmpRect, badgeText, Color.argb(140, 18, 24, 34), 1f)

        target = target.coerceIn(0f, (carouselCards.size - 1).toFloat())
        val cw = min(w * 0.56f, 250f * dp).coerceAtLeast(165f * dp)
        val ch = cw * 157f / 110f
        val step = cw * 1.06f
        val cyRow = min(h * 0.50f, (h - 84f * dp - ch * 0.5f - 46f * dp).coerceAtLeast(h * 0.44f))

        val order = carouselCards.indices.sortedByDescending { abs(it - scroll) }
        for (i in order) {
            val d = i - scroll
            if (abs(d) > 1.75f) continue
            val sc = 1f - 0.14f * min(abs(d), 1f)
            val al = 1f - 0.28f * min(abs(d), 1f)
            val cx = w * 0.5f + d * step
            val c = carouselCards[i]
            val photo = requestBitmap(c)
            val drawnW = cw * sc
            val drawnH = ch * sc
            val r = RectF(cx - drawnW / 2f, cyRow - drawnH / 2f, cx + drawnW / 2f, cyRow + drawnH / 2f)
            val tags = MemorySamples.regionFor(c)?.let { "#${it.id.replaceFirstChar { ch -> ch.uppercase() }} #Memories" }
                ?: "#${c.name.replace(Regex("[^A-Za-z0-9]"), "")} #Memories"

            val icons = RefCard.draw(
                canvas, r, true, Palette.of(c.name), photo, MemorySamples.captionFor(c), tags,
                saved = true, t = t, medium = medium, alpha = al, preservePhotoAspect = false
            )
            hitCards.add(i to r)
            if (i == focusedIdx && abs(d) < 0.35f) {
                activeIcons = icons
                if (c.id > 0L) {
                    val pw = 92f * dp; val ph = 30f * dp
                    hitUnsave.set(cx - pw / 2f, r.bottom + 12f * dp, cx + pw / 2f, r.bottom + 12f * dp + ph)
                    pill(canvas, hitUnsave, "Unsave", Color.argb(120, 22, 26, 36), al)
                }
            }
        }
    }

    private fun drawEmptyHint(canvas: Canvas, w: Float, h: Float, text: String = "No saved memories yet") {
        txt.typeface = medium; txt.textAlign = Paint.Align.CENTER; txt.textSize = 15f * dp
        txt.color = Color.argb(220, 255, 255, 255)
        canvas.drawText(text, w * 0.5f, h * 0.48f, txt)
    }

    private fun pill(canvas: Canvas, r: RectF, label: String, bg: Int, alpha: Float = 1f) {
        fill.color = bg; fill.alpha = (Color.alpha(bg) * alpha).toInt()
        canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, fill); fill.alpha = 255
        line.color = Color.argb((150 * alpha).toInt(), 255, 255, 255); line.strokeWidth = 1f * dp
        canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, line)
        txt.typeface = medium; txt.textAlign = Paint.Align.CENTER; txt.textSize = 12f * dp
        txt.color = Color.argb((255 * alpha).toInt(), 255, 255, 255)
        canvas.drawText(label, r.centerX(), r.centerY() + 4.2f * dp, txt)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && e.y >= height - 84f * dp) {
            return false
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                downScroll = scroll; dragging = true; moved = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(e)
                val dx = e.x - downX
                val dy = e.y - downY
                if (hypot(dx, dy) > 8f * dp) moved = true
                if (moved) {
                    if (showCarousel) {
                        val stepPx = max(180f * dp, min(width * 0.56f, 250f * dp) * 1.06f)
                        scroll = (downScroll - dx / stepPx).coerceIn(-0.35f, max(0, carouselCards.size - 1) + 0.35f)
                    } else if (spatialPositions.isEmpty()) {
                        fallbackYaw -= (e.x - lastX) * 0.0045f
                        fallbackPitch = (fallbackPitch + (e.y - lastY) * 0.0035f).coerceIn(-0.65f, 0.65f)
                    }
                    invalidate()
                }
                lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                velocityTracker?.addMovement(e)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                if (moved && showCarousel && carouselCards.isNotEmpty()) {
                    val fling = when {
                        vx < -450f -> 1
                        vx > 450f -> -1
                        else -> 0
                    }
                    val base = if (fling != 0) downScroll.roundToInt() + fling else scroll.roundToInt()
                    target = base.coerceIn(0, carouselCards.size - 1).toFloat()
                    invalidate()
                } else if (!moved && e.actionMasked == MotionEvent.ACTION_UP) {
                    tap(e.x, e.y)
                }
            }
        }
        return true
    }

    private fun tap(x: Float, y: Float) {
        if (showCarousel) {
            if (!hitBack.isEmpty && hitBack.contains(x, y)) {
                closeCarousel()
                return
            }
            val focusedIdx = scroll.roundToInt().coerceIn(0, max(0, carouselCards.size - 1))
            val focusedCard = carouselCards.getOrNull(focusedIdx)
            val icons = activeIcons
            if (focusedCard != null && icons != null) {
                when {
                    icons.close.contains(x, y) -> { closeCarousel(); return }
                    icons.chat.contains(x, y) -> { onSpeak(focusedCard); return }
                    icons.share.contains(x, y) -> { onShare(focusedCard); return }
                    icons.heart.contains(x, y) -> {
                        if (focusedCard.id > 0L) onUnsave(focusedCard) else onSpeak(focusedCard)
                        return
                    }
                }
            }
            if (!hitUnsave.isEmpty && hitUnsave.contains(x, y) && focusedCard != null) {
                onUnsave(focusedCard)
                return
            }
            hitCards.lastOrNull { it.second.contains(x, y) }?.let { (idx, _) ->
                if (idx != focusedIdx) {
                    target = idx.toFloat()
                    invalidate()
                }
                return
            }
            // Tapping outside the cards closes swipeable mode back to the 3D wall
            closeCarousel()
            return
        }

        val tappedTile = hitTiles.lastOrNull { it.second.contains(x, y) } ?: return
        val cardIndex = allCards.indexOfFirst { it.id == tappedTile.first }
        if (cardIndex < 0) return
        carouselCards.clear()
        carouselCards.addAll(allCards)
        filterLabel = ""
        target = cardIndex.toFloat()
        scroll = cardIndex.toFloat()
        showCarousel = true
        onCarouselChanged(true)
        invalidate()
    }

    /** Called by Library when memories or query change. */
    fun refresh(
        newAllCards: List<Saved>,
        newCarouselCards: List<Saved>,
        newQuery: String,
        resetPosition: Boolean = false,
        showCarousel: Boolean? = null
    ) {
        allCards.clear(); allCards.addAll(newAllCards.filter { it.image.isNotBlank() && !failedBitmaps.contains(it.id) })
        carouselCards.clear(); carouselCards.addAll(newCarouselCards.filter { it.image.isNotBlank() && !failedBitmaps.contains(it.id) })
        filterLabel = newQuery.trim()
        slots = MemoryLayout.build(allCards)

        val validIds = (allCards + carouselCards).mapTo(HashSet()) { it.id }
        bitmaps.keys.retainAll(validIds)
        loadingBitmaps.retainAll(validIds)
        failedBitmaps.retainAll(validIds)
        preloadBitmaps(allCards)
        preloadBitmaps(carouselCards)

        if (showCarousel != null) {
            this.showCarousel = showCarousel
            onCarouselChanged(showCarousel)
        }
        if (resetPosition) {
            target = 0f; scroll = 0f
        } else {
            val maxIdx = max(0, carouselCards.size - 1).toFloat()
            target = target.coerceIn(0f, maxIdx)
            scroll = scroll.coerceIn(0f, maxIdx)
        }
        invalidate()
    }

    fun dispose() {
        disposed = true
        bitmapLoader.shutdownNow()
        bitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        bitmaps.clear()
    }
}
