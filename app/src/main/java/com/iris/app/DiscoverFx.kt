package com.iris.app

import android.graphics.*
import android.os.Build
import android.os.SystemClock
import kotlin.math.*

/** One nearby thing found by Discover, already projected to the screen. */
data class MarkerView(
    val id: Int, val x: Float, val y: Float, val metres: Float,
    val name: String, val bornMs: Long, val colour: Int, val touchY: Float = y
)

/**
 * Spatial wave effects matching the reference captures:
 * 1) 3D perspective cyan ripples with 2D Ken Perlin fBm + harmonic angular deformation and
 *    above-horizon volumetric surface wisps.
 * 2) Object-detection-triggered Perlin + harmonic ripple shells that shimmer around newly
 *    spotted objects in both Vision and Discover modes.
 */
class DiscoverFx(private val dp: Float, private val medium: Typeface) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val glowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    }
    private val glowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = medium; textAlign = Paint.Align.CENTER }
    private val wavePath = Path()

    private class ObjectWave(
        val cx: Float,
        val cy: Float,
        val baseRadius: Float,
        val colour: Int,
        val startMs: Long,
        val seed: Float
    )

    private var pingStart = 0L
    private var markers = listOf<MarkerView>()
    private val hits = mutableListOf<Pair<Int, RectF>>()
    private val revealedAt = HashMap<Int, Long>()
    private val objectWaves = mutableListOf<ObjectWave>()

    val active: Boolean get() = pingStart > 0L || markers.isNotEmpty() || objectWaves.isNotEmpty()
    val hasObjectWaves: Boolean get() = objectWaves.isNotEmpty()

    fun start(now: Long) { pingStart = now; revealedAt.clear() }
    fun stop() { pingStart = 0L; markers = emptyList(); revealedAt.clear(); objectWaves.clear() }
    fun setMarkers(list: List<MarkerView>) {
        markers = list
        if (list.isEmpty()) revealedAt.clear()
    }
    fun hit(x: Float, y: Float): Int? = hits.lastOrNull { it.second.contains(x, y) }?.first

    /** Emits a localized Perlin + harmonic wave shell centered on a newly detected object. */
    fun emitObjectWave(cx: Float, cy: Float, boxExtent: Float, colour: Int, now: Long = SystemClock.uptimeMillis()) {
        if (objectWaves.size >= 4) objectWaves.removeAt(0)
        val r = (boxExtent * 0.42f).coerceIn(24f * dp, 130f * dp)
        val seed = ((cx * 0.013f + cy * 0.021f) % 10f)
        objectWaves.add(ObjectWave(cx, cy, r, colour, now, seed))
    }

    fun draw(canvas: Canvas, w: Int, h: Int, now: Long) {
        hits.clear()
        val frontR = if (pingStart > 0L) {
            val t = (now - pingStart) / 1000f
            drawPing(canvas, w, h, t)
            1.6f + t * 5.0f
        } else Float.POSITIVE_INFINITY
        markers.forEach { m ->
            val popStart = revealedAt[m.id] ?: run {
                val touchR = waveRadiusForMarker(m, w, h)
                if (frontR >= touchR + 0.85f) {
                    revealedAt[m.id] = now
                    emitObjectWave(m.x, m.y, 64f * dp, m.colour, now)
                    now
                } else return@forEach
            }
            drawMarker(canvas, m, popStart, now, w, h)
        }
        drawObjectWaves(canvas, w, h, now)
    }

    /** Renders localized Perlin + harmonic wave bursts around detected objects in Vision mode. */
    fun drawObjectWaves(canvas: Canvas, w: Int, h: Int, now: Long) {
        if (objectWaves.isEmpty() || w <= 0 || h <= 0) return
        val it = objectWaves.iterator()
        while (it.hasNext()) {
            val ow = it.next()
            val ageSec = (now - ow.startMs) / 1000f
            if (ageSec < 0f || ageSec > OBJECT_WAVE_SEC) {
                it.remove()
                continue
            }
            val p = (ageSec / OBJECT_WAVE_SEC).coerceIn(0f, 1f)
            val env = sin(p * PI.toFloat()).coerceIn(0f, 1f)

            // Volumetric cyan-aqua caustic shell shimmering briefly over the detected object
            val shellR = ow.baseRadius * (0.72f + p * 0.95f)
            buildDeformedLoop(wavePath, ow.cx, ow.cy, shellR, ageSec, ow.seed, harmonicAmp = 0.20f, noiseAmp = 0.14f)
            val shellAlpha = (env * 78f).toInt().coerceIn(0, 255)
            glowFill.shader = RadialGradient(
                ow.cx, ow.cy, shellR * 1.2f,
                intArrayOf(
                    Color.argb((shellAlpha * 0.35f).toInt(), 180, 245, 255),
                    Color.argb(shellAlpha, 45, 215, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(wavePath, glowFill)
            glowFill.shader = null

            // Three concentric harmonic + Perlin deformed wave crests expanding outward
            for (ringIdx in 0..2) {
                val delay = ringIdx * 0.14f
                val rp = ((p - delay) / (1f - delay)).coerceIn(0f, 1f)
                if (rp <= 0.01f || rp >= 0.99f) continue
                val rEnv = sin(rp * PI.toFloat()).pow(0.85f)
                val ringR = ow.baseRadius * (0.45f + rp * (1.75f - ringIdx * 0.22f))
                buildDeformedLoop(
                    wavePath, ow.cx, ow.cy, ringR,
                    ageSec + ringIdx * 0.23f, ow.seed + ringIdx * 1.7f,
                    harmonicAmp = 0.14f + ringIdx * 0.025f,
                    noiseAmp = 0.11f
                )
                val a = (rEnv * (175f - ringIdx * 42f)).toInt().coerceIn(0, 255)
                val cr = if (ringIdx == 0) 145 else 45
                val cg = if (ringIdx == 0) 242 else 212
                glowStroke.color = Color.argb(a, cr, cg, 255)
                glowStroke.strokeWidth = (3.4f - ringIdx * 0.8f) * dp
                canvas.drawPath(wavePath, glowStroke)
            }
        }
    }

    private fun buildDeformedLoop(
        path: Path,
        cx: Float,
        cy: Float,
        baseR: Float,
        t: Float,
        seed: Float,
        harmonicAmp: Float,
        noiseAmp: Float
    ) {
        path.reset()
        val steps = 56
        for (i in 0..steps) {
            val theta = (i.toFloat() / steps) * 2f * PI.toFloat()
            val nx = cos(theta) * 1.35f + seed
            val ny = sin(theta) * 1.35f - t * 0.9f
            val n = sampleFbm(nx, ny)
            val r = harmonicPerlinRadius(baseR, theta, t, n, harmonicAmp, noiseAmp)
            val px = cx + cos(theta) * r
            val py = cy + sin(theta) * r
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
    }

    // ---- 3D ground-plane + upward caustic Perlin & harmonic ripple ping ----

    companion object {
        const val HORIZON_Y = 0.405f
        const val PING_DURATION_SEC = 6.5f
        const val OBJECT_WAVE_SEC = 1.15f
        const val LUT_SIZE = 128
        const val LUT_MASK = LUT_SIZE - 1
        const val FB_W = 256
        const val FB_H = 144

        /** Pure-JVM helper combining harmonic angular lobes with Perlin/fBm displacement. */
        fun harmonicPerlinRadius(
            baseRadius: Float,
            theta: Float,
            t: Float,
            perlinSample: Float,
            harmonicAmp: Float = 0.14f,
            noiseAmp: Float = 0.11f
        ): Float {
            val harmonic = 0.62f * sin(3f * theta + t * 2.3f) +
                0.38f * cos(5f * theta - t * 3.1f)
            return baseRadius * (1f + harmonic * harmonicAmp + perlinSample * noiseAmp).coerceAtLeast(0.35f)
        }

        // AGSL fragment shader for API 33+: 2D Ken Perlin fBm + harmonic angular deformation +
        // subtle above-horizon volumetric caustic wisps for upright structures.
        const val PING_AGSL = """
            uniform float2 uRes;
            uniform float uTime;

            float2 grad2(float2 p) {
                float a = fract(sin(dot(p, float2(127.1, 311.7))) * 4375.5453123) * 6.2831853;
                return float2(cos(a), sin(a));
            }

            float perlin(float2 p) {
                float2 i = floor(p);
                float2 f = p - i;
                float2 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
                float n00 = dot(grad2(i), f);
                float n10 = dot(grad2(i + float2(1.0, 0.0)), f - float2(1.0, 0.0));
                float n01 = dot(grad2(i + float2(0.0, 1.0)), f - float2(0.0, 1.0));
                float n11 = dot(grad2(i + float2(1.0, 1.0)), f - float2(1.0, 1.0));
                return mix(mix(n00, n10, u.x), mix(n01, n11, u.x), u.y) * 1.4142;
            }

            float fbm(float2 p) {
                return 0.56 * perlin(p)
                     + 0.29 * perlin(p * 2.07 + float2(11.7, 5.3))
                     + 0.15 * perlin(p * 4.13 + float2(23.1, 17.9));
            }

            half4 main(float2 fragCoord) {
                float aspect = max(uRes.x / max(uRes.y, 1.0), 1.05);
                float nx = (fragCoord.x / max(uRes.x, 1.0) - 0.5) * aspect;
                float ny = fragCoord.y / max(uRes.y, 1.0);
                float vy = ny - 0.405;
                float t = uTime;

                float fadeIn = clamp(t / 0.28, 0.0, 1.0);
                float fadeOut = 1.0 - smoothstep(4.4, 6.5, t);
                float globalAlpha = fadeIn * fadeOut;

                // Subtle volumetric caustic wisps rising over upper vertical surfaces when vy < 0
                float upperMask = smoothstep(0.06, -0.18, vy) * (1.0 - smoothstep(-0.22, -0.39, vy));
                float sideWeight = smoothstep(0.16 * aspect, 0.48 * aspect, abs(nx));
                float skyCurl = fbm(float2(nx * 3.1 + t * 0.18, ny * 3.6 - t * 0.42));
                float skyHarm = sin(nx * 6.0 + ny * 4.5 - t * 2.1 + skyCurl * 2.2);
                float skyWisp = pow(max(0.5 + 0.5 * skyHarm, 0.001), 3.0) * smoothstep(-0.15, 0.55, skyCurl);
                float upperWaveEnv = smoothstep(0.35, 1.3, t) * (1.0 - smoothstep(2.6, 5.4, t));
                float upperAlpha = upperMask * sideWeight * skyWisp * upperWaveEnv * globalAlpha * 0.34;

                float maskGround = smoothstep(0.015, 0.135, vy);
                if (maskGround <= 0.001 && upperAlpha <= 0.001) return half4(0.0);

                float z = 0.90 / max(vy, 0.02);
                float gx = nx * z * 1.56;
                float gz = z + 0.18;
                float r = sqrt(gx * gx + gz * gz);
                float theta = atan(gx, gz);

                float frontR = 1.6 + t * 5.0;
                float innerR = max(0.0, (t - 1.9) * 1.1);

                // Perlin/fBm domain warp + harmonic angular undulation
                float warpFbm = fbm(float2(gx * 0.65 + t * 0.07, gz * 0.52 - t * 0.22));
                float warpFine = perlin(float2(gx * 1.50 - t * 0.14 + warpFbm * 0.4, gz * 1.20 - t * 0.32));
                float harmonic = 0.21 * sin(4.0 * theta + t * 1.35 + warpFbm * 1.9)
                               + 0.12 * cos(7.0 * theta - t * 2.05);
                float rWarped = r + warpFbm * (0.25 + 0.03 * r) + warpFine * 0.08 + harmonic * (0.38 + 0.04 * r);

                float phase = fract(rWarped * 0.85 - t * 1.75);
                float body = smoothstep(0.14, 0.88, phase);
                float drop = 1.0 - smoothstep(0.88, 0.985, phase);
                float band = body * drop;
                float crest = pow(max(smoothstep(0.58, 0.89, phase), 0.0001), 2.0) * drop;

                float cloud = fbm(float2(gx * 0.85 + 7.3, gz * 0.78 - t * 0.36));
                float mist = 0.44 + 0.56 * smoothstep(-0.35, 0.55, cloud);
                float ridgeN = perlin(float2(gx * 1.45 + warpFbm * 0.85 + t * 0.16, gz * 1.35 - t * 0.44));
                float caustic = pow(max(1.0 - abs(ridgeN), 0.0001), 2.8);
                float nearBoost = exp(-max(0.0, r - 1.6) * 0.34);

                float frontEnv = 1.0 - smoothstep(frontR - 2.0, frontR + 0.5, rWarped);
                float innerEnv = t > 1.9 ? smoothstep(innerR - 1.1, innerR + 1.5, r) : 1.0;
                float distFade = exp(-max(0.0, r - 2.2) * 0.10);
                float sideFade = 1.0 - smoothstep(0.42 * aspect, 0.68 * aspect, abs(nx)) * 0.24;

                float wisp = caustic * band * mist * (0.36 * nearBoost + 0.08);
                float bandAlpha = band * 0.34 * mist + crest * (0.38 + 0.18 * nearBoost) + wisp;
                float sheetGlow = 0.055 * (0.55 + 0.45 * mist);
                float groundAlpha = (bandAlpha + sheetGlow) * maskGround * frontEnv * innerEnv * distFade * sideFade * globalAlpha;
                float totalA = clamp(groundAlpha + upperAlpha, 0.0, 0.90);

                float hi = clamp(crest * (0.48 + 0.34 * nearBoost) + wisp * 1.1 + upperAlpha * 1.2, 0.0, 1.0);
                float3 col = float3(42.0 + hi * 168.0, 200.0 + hi * 52.0, 255.0) / 255.0;
                return half4(col * totalA, totalA);
            }
        """

        /** Seamless tileable 2D Perlin table for the API < 33 fallback path and object waves. */
        private val perlinLut: FloatArray by lazy {
            val perm = IntArray(512).also { p ->
                val base = IntArray(256) { it }
                val r = java.util.Random(2024)
                for (i in 255 downTo 1) {
                    val j = r.nextInt(i + 1)
                    val tmp = base[i]; base[i] = base[j]; base[j] = tmp
                }
                for (i in 0 until 512) p[i] = base[i and 255]
            }
            fun fade(t: Float) = t * t * t * (t * (t * 6f - 15f) + 10f)
            fun lerp(a: Float, b: Float, t: Float) = a + t * (b - a)
            fun grad(h: Int, x: Float, y: Float): Float = when (h and 7) {
                0 -> x + y; 1 -> -x + y; 2 -> x - y; 3 -> -x - y
                4 -> x; 5 -> -x; 6 -> y; else -> -y
            }
            fun periodicNoise(x: Float, y: Float, period: Int): Float {
                val xi = floor(x).toInt(); val yi = floor(y).toInt()
                val xf = x - xi; val yf = y - yi
                val x0 = ((xi % period) + period) % period
                val y0 = ((yi % period) + period) % period
                val x1 = (x0 + 1) % period
                val y1 = (y0 + 1) % period
                val u = fade(xf); val v = fade(yf)
                val aa = perm[perm[x0 and 255] + (y0 and 255)]
                val ab = perm[perm[x0 and 255] + (y1 and 255)]
                val ba = perm[perm[x1 and 255] + (y0 and 255)]
                val bb = perm[perm[x1 and 255] + (y1 and 255)]
                return lerp(
                    lerp(grad(aa, xf, yf), grad(ba, xf - 1f, yf), u),
                    lerp(grad(ab, xf, yf - 1f), grad(bb, xf - 1f, yf - 1f), u),
                    v
                ) * 1.4142f
            }
            val period = 16f
            FloatArray(LUT_SIZE * LUT_SIZE).also { table ->
                for (py in 0 until LUT_SIZE) {
                    val ny = py / LUT_SIZE.toFloat() * period
                    for (px in 0 until LUT_SIZE) {
                        val nx = px / LUT_SIZE.toFloat() * period
                        table[py * LUT_SIZE + px] = periodicNoise(nx, ny, period.toInt()).coerceIn(-1f, 1f)
                    }
                }
            }
        }
    }

    private val pingPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    }
    private val runtimeShader: Any? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try { RuntimeShader(PING_AGSL) } catch (_: Throwable) { null }
        } else null
    }
    private var fallbackBitmap: Bitmap? = null
    private var fallbackPixels: IntArray? = null
    private val dstRect = RectF()

    private fun samplePerlin(x: Float, y: Float): Float {
        val sx = x * (LUT_SIZE / 16f)
        val sy = y * (LUT_SIZE / 16f)
        val x0f = floor(sx); val y0f = floor(sy)
        val fx = sx - x0f; val fy = sy - y0f
        val x0 = x0f.toInt() and LUT_MASK
        val y0 = y0f.toInt() and LUT_MASK
        val x1 = (x0 + 1) and LUT_MASK
        val y1 = (y0 + 1) and LUT_MASK
        val lut = perlinLut
        val a = lut[y0 * LUT_SIZE + x0]
        val b = lut[y0 * LUT_SIZE + x1]
        val c = lut[y1 * LUT_SIZE + x0]
        val d = lut[y1 * LUT_SIZE + x1]
        val nx0 = a + fx * (b - a)
        val nx1 = c + fx * (d - c)
        return nx0 + fy * (nx1 - nx0)
    }

    private fun sampleFbm(x: Float, y: Float): Float =
        0.56f * samplePerlin(x, y) +
            0.29f * samplePerlin(x * 2.07f + 11.7f, y * 2.07f + 5.3f) +
            0.15f * samplePerlin(x * 4.13f + 23.1f, y * 4.13f + 17.9f)

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val u = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    private fun drawPing(canvas: Canvas, w: Int, h: Int, t: Float) {
        if (w <= 0 || h <= 0) return
        if (t > PING_DURATION_SEC) { pingStart = 0L; return }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val shader = runtimeShader as? RuntimeShader
            if (shader != null) {
                shader.setFloatUniform("uRes", w.toFloat(), h.toFloat())
                shader.setFloatUniform("uTime", t)
                pingPaint.shader = shader
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), pingPaint)
                pingPaint.shader = null
                return
            }
        }
        drawPingFallback(canvas, w, h, t, h * HORIZON_Y)
    }

    private fun drawPingFallback(canvas: Canvas, w: Int, h: Int, t: Float, topY: Float) {
        val bmp = fallbackBitmap ?: Bitmap.createBitmap(FB_W, FB_H, Bitmap.Config.ARGB_8888).also {
            fallbackBitmap = it
            fallbackPixels = IntArray(FB_W * FB_H)
        }
        val pixels = fallbackPixels!!

        val aspect = max(w / h.toFloat(), 1.05f)
        val frontR = 1.6f + t * 5.0f
        val innerR = max(0f, (t - 1.9f) * 1.1f)
        val fadeIn = (t / 0.28f).coerceIn(0f, 1f)
        val fadeOut = 1f - smoothstep(4.4f, 6.5f, t)
        val globalAlpha = fadeIn * fadeOut
        val sideEdge0 = 0.42f * aspect
        val sideEdge1 = 0.68f * aspect

        for (py in 0 until FB_H) {
            val ny = HORIZON_Y + (py + 0.5f) / FB_H * (1f - HORIZON_Y)
            val vy = ny - HORIZON_Y
            val maskGround = smoothstep(0.015f, 0.135f, vy)
            if (maskGround <= 0.001f) {
                pixels.fill(0, py * FB_W, (py + 1) * FB_W)
                continue
            }
            val z = 0.90f / max(vy, 0.02f)
            val gz = z + 0.18f
            val rowOff = py * FB_W
            for (px in 0 until FB_W) {
                val nx = ((px + 0.5f) / FB_W - 0.5f) * aspect
                val gx = nx * z * 1.56f
                val r = sqrt(gx * gx + gz * gz)
                val theta = atan2(gx, gz)

                val warpFbm = sampleFbm(gx * 0.65f + t * 0.07f, gz * 0.52f - t * 0.22f)
                val warpFine = samplePerlin(gx * 1.50f - t * 0.14f + warpFbm * 0.4f, gz * 1.20f - t * 0.32f)
                val harmonic = 0.21f * sin(4f * theta + t * 1.35f + warpFbm * 1.9f) +
                    0.12f * cos(7f * theta - t * 2.05f)
                val rWarped = r + warpFbm * (0.25f + 0.03f * r) + warpFine * 0.08f + harmonic * (0.38f + 0.04f * r)

                val rawPhase = rWarped * 0.85f - t * 1.75f
                val phase = rawPhase - floor(rawPhase)
                val body = smoothstep(0.14f, 0.88f, phase)
                val drop = 1f - smoothstep(0.88f, 0.985f, phase)
                val band = body * drop
                val crest = smoothstep(0.58f, 0.89f, phase).let { it * it } * drop

                val cloud = sampleFbm(gx * 0.85f + 7.3f, gz * 0.78f - t * 0.36f)
                val mist = 0.44f + 0.56f * smoothstep(-0.35f, 0.55f, cloud)
                val ridgeN = samplePerlin(gx * 1.45f + warpFbm * 0.85f + t * 0.16f, gz * 1.35f - t * 0.44f)
                val caustic = (1f - abs(ridgeN)).coerceAtLeast(0f).let { it * it * it }
                val nearBoost = exp(-max(0f, r - 1.6f) * 0.34f)

                val frontEnv = 1f - smoothstep(frontR - 2.0f, frontR + 0.5f, rWarped)
                val innerEnv = if (t > 1.9f) smoothstep(innerR - 1.1f, innerR + 1.5f, r) else 1f
                val distFade = exp(-max(0f, r - 2.2f) * 0.10f)
                val sideFade = 1f - smoothstep(sideEdge0, sideEdge1, abs(nx)) * 0.24f

                val wisp = caustic * band * mist * (0.36f * nearBoost + 0.08f)
                val bandAlpha = band * 0.34f * mist + crest * (0.38f + 0.18f * nearBoost) + wisp
                val sheetGlow = 0.055f * (0.55f + 0.45f * mist)
                val totalA = ((bandAlpha + sheetGlow) * maskGround * frontEnv * innerEnv * distFade * sideFade * globalAlpha)
                    .coerceIn(0f, 0.90f)

                val hi = (crest * (0.48f + 0.34f * nearBoost) + wisp * 1.1f).coerceIn(0f, 1f)
                val a = (totalA * 255f).toInt().coerceIn(0, 255)
                val cr = (42f + hi * 168f).toInt().coerceIn(0, 255)
                val cg = (200f + hi * 52f).toInt().coerceIn(0, 255)
                val cb = 255
                pixels[rowOff + px] = (a shl 24) or (cr shl 16) or (cg shl 8) or cb
            }
        }
        bmp.setPixels(pixels, 0, FB_W, 0, 0, FB_W, FB_H)
        dstRect.set(0f, topY, w.toFloat(), h.toFloat())
        canvas.drawBitmap(bmp, null, dstRect, pingPaint)
    }

    private fun waveRadiusForMarker(m: MarkerView, w: Int, h: Int): Float {
        if (w <= 0 || h <= 0) return 0f
        if (m.touchY < h * (HORIZON_Y + 0.08f)) {
            return (2.2f + m.metres * 1.6f).coerceIn(2.4f, 9.0f)
        }
        val aspect = max(w / h.toFloat(), 1.05f)
        val nx = (m.x / w - 0.5f) * aspect
        val ny = (m.touchY / h).coerceIn(HORIZON_Y + 0.08f, 1.0f)
        val vy = ny - HORIZON_Y
        val z = 0.90f / max(vy, 0.02f)
        val gx = nx * z * 1.56f
        val gz = z + 0.18f
        return sqrt(gx * gx + gz * gz)
    }

    private fun drawMarker(canvas: Canvas, m: MarkerView, popStartMs: Long, now: Long, w: Int, h: Int) {
        val age = now - popStartMs
        if (age < 0 || m.x < 0f || m.x > w || m.y < 0f || m.y > h) return
        val x = (age / 220f).coerceIn(0f, 1f) - 1f
        val s = (1f + 2.70158f * x * x * x + 1.70158f * x * x).coerceAtLeast(0.05f)
        val r = 9f * dp * s
        val c = m.colour
        fill.color = Color.argb(52, Color.red(c), Color.green(c), Color.blue(c))
        canvas.drawCircle(m.x, m.y, r, fill)
        stroke.color = Color.argb(245, Color.red(c), Color.green(c), Color.blue(c))
        stroke.strokeWidth = 2.6f * dp
        canvas.drawCircle(m.x, m.y, r, stroke)
        // Harmonic organic pulse ring
        val pulse = (age % 1800L) / 1800f
        buildDeformedLoop(
            wavePath, m.x, m.y, r + pulse * 14f * dp,
            age / 1000f, m.id * 0.7f, harmonicAmp = 0.08f, noiseAmp = 0.06f
        )
        glowStroke.color = Color.argb(((1f - pulse) * 140).toInt(), Color.red(c), Color.green(c), Color.blue(c))
        glowStroke.strokeWidth = 1.6f * dp
        canvas.drawPath(wavePath, glowStroke)
        if (s > 0.7f) {
            label.color = Color.argb(225, 255, 255, 255)
            label.textSize = 10.5f * dp
            canvas.drawText("Look to Open", m.x, m.y + r + 15f * dp, label)
            label.textSize = 10f * dp
            label.color = Color.argb(190, 255, 255, 255)
            canvas.drawText("%.1f m".format(m.metres), m.x, m.y + r + 28f * dp, label)
        }
        hits.add(m.id to RectF(m.x - 34 * dp, m.y - 24 * dp, m.x + 34 * dp, m.y + 38 * dp))
    }
}
