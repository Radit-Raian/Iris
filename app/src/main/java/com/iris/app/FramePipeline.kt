package com.iris.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.Image
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reusable YUV/ARGB frame storage and thread-safe pool for camera-to-AI preprocessing.
 *
 * Pure conversion math lives in [YuvConverter] so it can be verified on the JVM without Android.
 */
object YuvConverter {
    /**
     * Copies a plane into [dst] using bulk row reads instead of per-pixel ByteBuffer indexing.
     * Returns the number of bytes copied per row.
     */
    fun copyPlane(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        dst: ByteArray
    ): Int {
        val rowCopy = if (width > 0) (width - 1) * pixelStride + 1 else 0
        if (rowCopy <= 0 || height <= 0) return 0
        if (rowStride == rowCopy) {
            buffer.position(0)
            buffer.get(dst, 0, rowCopy * height)
        } else {
            for (row in 0 until height) {
                buffer.position(row * rowStride)
                buffer.get(dst, row * rowCopy, rowCopy)
            }
        }
        return rowCopy
    }

    /**
     * Converts packed/strided YUV_420_888 plane arrays directly into a 90-degree clockwise rotated
     * upright ARGB_8888 pixel array of dimensions ([height] x [width]).
     *
     * Computes chroma terms once per 2x2 luma block and writes directly into rotated coordinates,
     * avoiding intermediate NV21 and landscape ARGB allocations.
     */
    fun yuvToUprightArgb90(
        yArr: ByteArray,
        uArr: ByteArray,
        vArr: ByteArray,
        width: Int,
        height: Int,
        yRowBytes: Int,
        uRowBytes: Int,
        vRowBytes: Int,
        uPixelStride: Int,
        vPixelStride: Int,
        outArgb: IntArray
    ) {
        var row = 0
        while (row + 1 < height) {
            val uvRow = row shr 1
            val uBase = uvRow * uRowBytes
            val vBase = uvRow * vRowBytes
            val yRow0 = row * yRowBytes
            val yRow1 = yRow0 + yRowBytes
            val dstX0 = height - 1 - row
            val dstX1 = dstX0 - 1

            var col = 0
            var uIdx = uBase
            var vIdx = vBase
            while (col + 1 < width) {
                val u = (uArr[uIdx].toInt() and 255) - 128
                val v = (vArr[vIdx].toInt() and 255) - 128
                uIdx += uPixelStride
                vIdx += vPixelStride

                val rOff = 1436 * v shr 10
                val gOff = (352 * u + 731 * v) shr 10
                val bOff = 1815 * u shr 10

                val dstRow0 = col * height
                val dstRow1 = dstRow0 + height

                outArgb[dstRow0 + dstX0] = argbPixel(yArr[yRow0 + col].toInt() and 255, rOff, gOff, bOff)
                outArgb[dstRow1 + dstX0] = argbPixel(yArr[yRow0 + col + 1].toInt() and 255, rOff, gOff, bOff)
                outArgb[dstRow0 + dstX1] = argbPixel(yArr[yRow1 + col].toInt() and 255, rOff, gOff, bOff)
                outArgb[dstRow1 + dstX1] = argbPixel(yArr[yRow1 + col + 1].toInt() and 255, rOff, gOff, bOff)

                col += 2
            }
            if (col < width) {
                val lastUIdx = uBase + max(0, (width shr 1) - 1) * uPixelStride
                val lastVIdx = vBase + max(0, (width shr 1) - 1) * vPixelStride
                val u = (uArr[min(uIdx, lastUIdx)].toInt() and 255) - 128
                val v = (vArr[min(vIdx, lastVIdx)].toInt() and 255) - 128
                val rOff = 1436 * v shr 10
                val gOff = (352 * u + 731 * v) shr 10
                val bOff = 1815 * u shr 10
                val dstRow = col * height
                outArgb[dstRow + dstX0] = argbPixel(yArr[yRow0 + col].toInt() and 255, rOff, gOff, bOff)
                outArgb[dstRow + dstX1] = argbPixel(yArr[yRow1 + col].toInt() and 255, rOff, gOff, bOff)
            }
            row += 2
        }
        if (row < height && height >= 2) {
            val uvRow = min(row shr 1, max(0, (height shr 1) - 1))
            val uBase = uvRow * uRowBytes
            val vBase = uvRow * vRowBytes
            val lastUIdx = uBase + max(0, (width shr 1) - 1) * uPixelStride
            val lastVIdx = vBase + max(0, (width shr 1) - 1) * vPixelStride
            val yRow = row * yRowBytes
            val dstX = height - 1 - row
            var col = 0
            var uIdx = uBase
            var vIdx = vBase
            while (col < width) {
                val u = (uArr[min(uIdx, lastUIdx)].toInt() and 255) - 128
                val v = (vArr[min(vIdx, lastVIdx)].toInt() and 255) - 128
                val rOff = 1436 * v shr 10
                val gOff = (352 * u + 731 * v) shr 10
                val bOff = 1815 * u shr 10
                outArgb[col * height + dstX] = argbPixel(yArr[yRow + col].toInt() and 255, rOff, gOff, bOff)
                if ((col and 1) == 1) {
                    uIdx += uPixelStride
                    vIdx += vPixelStride
                }
                col++
            }
        }
    }

    private fun argbPixel(y: Int, rOff: Int, gOff: Int, bOff: Int): Int {
        val r = (y + rOff).coerceIn(0, 255)
        val g = (y - gOff).coerceIn(0, 255)
        val b = (y + bOff).coerceIn(0, 255)
        return (255 shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/**
 * Single reusable frame slot holding YUV staging buffers, rotated ARGB buffer, and an upright Bitmap.
 * A slot is owned by the GL thread while copying [Image] planes, then exclusively by the worker
 * (or async ML Kit reader) until released back to [FramePool].
 */
class FrameSlot {
    var width = 0
        private set
    var height = 0
        private set
    var y = ByteArray(0)
        private set
    var u = ByteArray(0)
        private set
    var v = ByteArray(0)
        private set
    var argb = IntArray(0)
        private set
    var bitmap: Bitmap? = null
        private set

    private var yRowBytes = 0
    private var uRowBytes = 0
    private var vRowBytes = 0
    private var uPixelStride = 1
    private var vPixelStride = 1

    /** Copies YUV_420_888 planes on the GL thread before closing [image]. */
    fun copyFrom(image: Image) {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val uvW = w / 2
        val uvH = h / 2
        val yRowNeed = if (w > 0) (w - 1) * yPlane.pixelStride + 1 else 0
        val uRowNeed = if (uvW > 0) (uvW - 1) * uPlane.pixelStride + 1 else 0
        val vRowNeed = if (uvW > 0) (uvW - 1) * vPlane.pixelStride + 1 else 0

        if (y.size < yRowNeed * h) y = ByteArray(yRowNeed * h)
        if (u.size < uRowNeed * uvH) u = ByteArray(uRowNeed * uvH)
        if (v.size < vRowNeed * uvH) v = ByteArray(vRowNeed * uvH)
        if (argb.size < w * h) argb = IntArray(w * h)

        width = w
        height = h
        uPixelStride = uPlane.pixelStride
        vPixelStride = vPlane.pixelStride
        yRowBytes = YuvConverter.copyPlane(yPlane.buffer, w, h, yPlane.rowStride, yPlane.pixelStride, y)
        uRowBytes = YuvConverter.copyPlane(uPlane.buffer, uvW, uvH, uPlane.rowStride, uPixelStride, u)
        vRowBytes = YuvConverter.copyPlane(vPlane.buffer, uvW, uvH, vPlane.rowStride, vPixelStride, v)
    }

    /** Populates and returns the upright ([height] x [width]) ARGB_8888 Bitmap on the worker thread. */
    fun buildUprightBitmap(): Bitmap {
        val outW = height
        val outH = width
        YuvConverter.yuvToUprightArgb90(
            y, u, v, width, height,
            yRowBytes, uRowBytes, vRowBytes,
            uPixelStride, vPixelStride, argb
        )
        var bmp = bitmap
        if (bmp == null || bmp.isRecycled || bmp.width != outW || bmp.height != outH) {
            bmp?.recycle()
            bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            bitmap = bmp
        }
        bmp.setPixels(argb, 0, outW, 0, 0, outW, outH)
        return bmp
    }
}

/** Fixed-capacity non-blocking pool of [FrameSlot] instances to avoid per-frame allocations. */
class FramePool(capacity: Int = 3) {
    private val slots = Array(capacity) { FrameSlot() }
    private val inUse = BooleanArray(capacity)

    @Synchronized
    fun acquire(): FrameSlot? {
        for (i in slots.indices) {
            if (!inUse[i]) {
                inUse[i] = true
                return slots[i]
            }
        }
        return null
    }

    @Synchronized
    fun release(slot: FrameSlot) {
        for (i in slots.indices) {
            if (slots[i] === slot) {
                inUse[i] = false
                return
            }
        }
    }
}

/**
 * Crops a bounded region from [image] for card thumbnails, downscaling oversized boxes directly
 * to [maxSide] to reduce thumbnail heap allocations.
 */
object ImageCrops {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val canvas = Canvas()
    private val srcRect = Rect()
    private val dstRect = Rect()

    @Synchronized
    fun cropExact(image: Bitmap, r: RectF): Bitmap {
        val x = r.left.toInt().coerceIn(0, max(0, image.width - 2))
        val y = r.top.toInt().coerceIn(0, max(0, image.height - 2))
        val cw = r.width().toInt().coerceIn(1, image.width - x)
        val ch = r.height().toInt().coerceIn(1, image.height - y)
        return Bitmap.createBitmap(image, x, y, cw, ch)
    }

    @Synchronized
    fun cropThumbnail(image: Bitmap, r: RectF, maxSide: Int = 512): Bitmap {
        val x = r.left.toInt().coerceIn(0, max(0, image.width - 2))
        val y = r.top.toInt().coerceIn(0, max(0, image.height - 2))
        val cw = r.width().toInt().coerceIn(1, image.width - x)
        val ch = r.height().toInt().coerceIn(1, image.height - y)
        val largest = max(cw, ch)
        if (largest <= maxSide) {
            return Bitmap.createBitmap(image, x, y, cw, ch)
        }
        val scale = maxSide.toFloat() / largest
        val dw = (cw * scale).roundToInt().coerceAtLeast(1)
        val dh = (ch * scale).roundToInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888)
        srcRect.set(x, y, x + cw, y + ch)
        dstRect.set(0, 0, dw, dh)
        canvas.setBitmap(out)
        canvas.drawBitmap(image, srcRect, dstRect, paint)
        canvas.setBitmap(null)
        return out
    }
}
