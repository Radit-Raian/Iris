package com.iris.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.Handler
import android.os.Looper
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/** Composes the visible square of standard OSM tiles matched to any Explore search radius. */
object NearbyMapTexture {
    private const val SIZE = 512
    private const val TILE_SIZE = 256
    private const val EARTH_CIRCUMFERENCE_M = 40_075_016.686
    private val jobs = Executors.newSingleThreadExecutor()
    private val tileJobs = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())

    private data class Tile(val x: Int, val y: Int, val left: Float, val top: Float)

    fun load(context: Context, latitude: Double, longitude: Double, radiusMeters: Int = 1000, done: (Bitmap) -> Unit) {
        val app = context.applicationContext
        jobs.execute {
            val safeRadiusMeters = radiusMeters.coerceAtLeast(100).toDouble()
            val clampedLat = latitude.coerceIn(-85.0, 85.0)
            val cosLat = cos(Math.toRadians(clampedLat)).coerceAtLeast(0.01)
            val targetMpp = safeRadiusMeters / (SIZE / 2.0)
            val exactZoom = ln(EARTH_CIRCUMFERENCE_M * cosLat / (TILE_SIZE * targetMpp)) / ln(2.0)
            val zoom = ceil(exactZoom).toInt().coerceIn(6, 18)
            val scale = 2.0.pow(zoom - exactZoom).toFloat()
            val spanPx = SIZE * scale.toDouble()

            val world = TILE_SIZE * (1 shl zoom).toDouble()
            val centerX = (longitude + 180.0) / 360.0 * world
            val sinLat = sin(Math.toRadians(clampedLat))
            val centerY = (0.5 - ln((1.0 + sinLat) / (1.0 - sinLat)) / (4.0 * PI)) * world
            val left = centerX - spanPx / 2.0
            val top = centerY - spanPx / 2.0
            val minX = floor(left / TILE_SIZE).toInt()
            val maxX = floor((left + spanPx - 1.0) / TILE_SIZE).toInt()
            val minY = floor(top / TILE_SIZE).toInt().coerceIn(0, (1 shl zoom) - 1)
            val maxY = floor((top + spanPx - 1.0) / TILE_SIZE).toInt().coerceIn(0, (1 shl zoom) - 1)
            val requests = mutableListOf<Pair<Tile, String>>()
            for (y in minY..maxY) for (rawX in minX..maxX) {
                val x = ((rawX % (1 shl zoom)) + (1 shl zoom)) % (1 shl zoom)
                requests += Tile(x, y, (rawX * TILE_SIZE - left).toFloat(), (y * TILE_SIZE - top).toFloat()) to "$zoom/$x/$y"
            }
            val cache = File(app.filesDir, "osm_explore_tiles").apply { mkdirs() }
            val images = arrayOfNulls<Bitmap>(requests.size)
            val latch = CountDownLatch(requests.size)
            requests.forEachIndexed { index, (tile, key) ->
                tileJobs.execute {
                    try { images[index] = loadTile(cache, tile, key) }
                    finally { latch.countDown() }
                }
            }
            latch.await(18, TimeUnit.SECONDS)
            val texture = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(texture)
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.save()
            canvas.clipPath(Path().apply { addCircle(SIZE / 2f, SIZE / 2f, SIZE * 0.48f, Path.Direction.CW) })
            canvas.scale(1f / scale, 1f / scale)
            requests.forEachIndexed { index, (tile, _) ->
                images[index]?.let { canvas.drawBitmap(it, tile.left, tile.top, paint) }
            }
            canvas.restore()
            val feather = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = android.graphics.RadialGradient(SIZE / 2f, SIZE / 2f, SIZE * 0.5f,
                    intArrayOf(Color.WHITE, Color.WHITE, Color.TRANSPARENT), floatArrayOf(0f, 0.9f, 1f),
                    android.graphics.Shader.TileMode.CLAMP)
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            canvas.drawRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), feather)
            main.post { done(texture) }
        }
    }

    private fun loadTile(cache: File, tile: Tile, key: String): Bitmap? {
        val file = File(cache, "$key.png")
        val cached = if (file.isFile) BitmapFactory.decodeFile(file.absolutePath) else null
        if (cached != null && System.currentTimeMillis() - file.lastModified() < 7L * 24 * 60 * 60 * 1000)
            return cached
        return try {
            val connection = URL("https://tile.openstreetmap.org/$key.png").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5000
                connection.readTimeout = 8000
                connection.setRequestProperty("User-Agent", "IRIS Android app (https://github.com/Radit-Raian/Iris)")
                if (connection.responseCode != HttpURLConnection.HTTP_OK) cached else {
                    val bitmap = connection.inputStream.use { BitmapFactory.decodeStream(it) } ?: return cached
                    val temporary = File(cache, "$key.tmp")
                    temporary.parentFile?.mkdirs()
                    temporary.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    if (!temporary.renameTo(file)) temporary.delete()
                    bitmap
                }
            } finally { connection.disconnect() }
        } catch (_: Exception) { cached }
    }
}
