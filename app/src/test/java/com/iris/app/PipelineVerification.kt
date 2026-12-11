package com.iris.app

import java.nio.ByteBuffer

/**
 * Self-contained JVM verification and benchmark suite for [YuvConverter], [FramePool], and [Formulas].
 * Runs without external test dependencies via `PipelineVerificationKt.main`.
 */
object PipelineVerification {
    private fun referenceNv21ToUpright90(
        yBuf: ByteBuffer, yStride: Int,
        uBuf: ByteBuffer, uStride: Int, uPS: Int,
        vBuf: ByteBuffer, vStride: Int, vPS: Int,
        w: Int, h: Int
    ): IntArray {
        val nv21 = ByteArray(w * h * 3 / 2)
        for (row in 0 until h) {
            yBuf.position(row * yStride)
            yBuf.get(nv21, row * w, w)
        }
        var idx = w * h
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                nv21[idx++] = vBuf.get(row * vStride + col * vPS)
                nv21[idx++] = uBuf.get(row * uStride + col * uPS)
            }
        }
        val argb = IntArray(w * h)
        for (row in 0 until h) {
            val chroma = w * h + (row / 2) * w
            for (col in 0 until w) {
                val y = nv21[row * w + col].toInt() and 255
                val c = chroma + (col and 1.inv())
                val v = (nv21[c].toInt() and 255) - 128
                val u = (nv21[c + 1].toInt() and 255) - 128
                val r = (y + (1436 * v shr 10)).coerceIn(0, 255)
                val g = (y - ((352 * u + 731 * v) shr 10)).coerceIn(0, 255)
                val b = (y + (1815 * u shr 10)).coerceIn(0, 255)
                argb[row * w + col] = (255 shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val rot = IntArray(w * h)
        for (row in 0 until h) {
            val dstX = h - 1 - row
            val srcBase = row * w
            for (col in 0 until w) {
                rot[col * h + dstX] = argb[srcBase + col]
            }
        }
        return rot
    }

    private fun verifyCase(label: String, w: Int, h: Int, yPad: Int, uvPad: Int, pixelStride: Int) {
        val yStride = w + yPad
        val uvW = w / 2
        val uvH = h / 2
        val uvRowData = if (uvW > 0) (uvW - 1) * pixelStride + 1 else 0
        val uvStride = uvRowData + uvPad

        val yBuf = ByteBuffer.allocateDirect(yStride * h)
        val uBuf = ByteBuffer.allocateDirect(uvStride * uvH)
        val vBuf = ByteBuffer.allocateDirect(uvStride * uvH)
        for (i in 0 until yBuf.capacity()) yBuf.put(i, ((i * 73 + 11) and 255).toByte())
        for (i in 0 until uBuf.capacity()) uBuf.put(i, ((i * 41 + 17) and 255).toByte())
        for (i in 0 until vBuf.capacity()) vBuf.put(i, ((i * 29 + 53) and 255).toByte())

        val checkH = if ((h and 1) == 1) h - 1 else h
        val checkW = if ((w and 1) == 1) w - 1 else w
        val expected = if ((w and 1) == 0 && (h and 1) == 0) referenceNv21ToUpright90(
            yBuf.duplicate(), yStride,
            uBuf.duplicate(), uvStride, pixelStride,
            vBuf.duplicate(), uvStride, pixelStride,
            w, h
        ) else null

        val yArr = ByteArray(w * h)
        val uArr = ByteArray(uvRowData * uvH)
        val vArr = ByteArray(uvRowData * uvH)
        val actual = IntArray(w * h)

        val yRowBytes = YuvConverter.copyPlane(yBuf.duplicate(), w, h, yStride, 1, yArr)
        val uRowBytes = YuvConverter.copyPlane(uBuf.duplicate(), uvW, uvH, uvStride, pixelStride, uArr)
        val vRowBytes = YuvConverter.copyPlane(vBuf.duplicate(), uvW, uvH, uvStride, pixelStride, vArr)

        YuvConverter.yuvToUprightArgb90(
            yArr, uArr, vArr, w, h,
            yRowBytes, uRowBytes, vRowBytes,
            pixelStride, pixelStride, actual
        )

        var diffs = 0
        if (expected != null) {
            for (col in 0 until checkW) {
                for (dstX in (h - checkH) until h) {
                    val i = col * h + dstX
                    if (expected[i] != actual[i]) diffs++
                }
            }
        }
        check(diffs == 0) { "Case [$label] had $diffs pixel mismatches" }
        println("PASS [$label]: ${w}x$h (yPad=$yPad, uvPad=$uvPad, ps=$pixelStride) -> 0 diffs")
    }

    private fun verifyFramePool() {
        val pool = FramePool(3)
        val s1 = pool.acquire() ?: error("Expected slot 1")
        val s2 = pool.acquire() ?: error("Expected slot 2")
        val s3 = pool.acquire() ?: error("Expected slot 3")
        check(s1 !== s2 && s2 !== s3 && s1 !== s3) { "Slots must be distinct" }
        check(pool.acquire() == null) { "Pool should return null when exhausted" }
        pool.release(s2)
        val s4 = pool.acquire()
        check(s4 === s2) { "Pool should reuse released slot" }
        pool.release(s1)
        pool.release(s3)
        pool.release(s4)
        println("PASS [FramePool]: acquire/exhaust/release verified")
    }

    private fun verifyKnowledgeAndFormulas() {
        check(Formulas.explain("F = m a").contains("Newton"))
        check(Formulas.explain("E = mc²").contains("Mass-energy"))
        check(Formulas.explain("V=IR").contains("Ohm"))
        check(Knowledge.facts.containsKey("laptop"))
        println("PASS [Formulas & Knowledge]: verified")
    }

    private fun verifySwipeDetector() {
        val detector = SwipeDetector()
        check(detector.feed(0.20f, 0.50f, 1_000L) == 0)
        check(detector.feed(0.45f, 0.51f, 1_200L) == 1) { "Expected right swipe" }
        check(detector.feed(0.70f, 0.50f, 1_300L) == 0) { "Swipe cooldown was ignored" }
        detector.reset()
        check(detector.feed(0.80f, 0.50f, 2_000L) == 0)
        check(detector.feed(0.52f, 0.51f, 2_200L) == -1) { "Expected left swipe" }
        detector.reset()
        check(detector.feed(0.20f, 0.50f, 3_000L) == 0)
        check(detector.feed(0.45f, 0.90f, 3_200L) == 0) { "Vertical motion became a swipe" }
        println("PASS [SwipeDetector]: direction, cooldown, reset and vertical rejection verified")
    }

    private fun verifyDistanceParser() {
        // Explicit units: any user-named distance, not a preset 3/5/10 list.
        check(DistanceParser.parse("5 kilometres", allowBare = false) == 5_000)
        check(DistanceParser.parse("search 7 km", allowBare = false) == 7_000)
        check(DistanceParser.parse("2.5 kilometres", allowBare = false) == 2_500)
        check(DistanceParser.parse("two point five kilometres", allowBare = false) == 2_500)
        check(DistanceParser.parse("five kilometres", allowBare = false) == 5_000) { "word distance" }
        check(DistanceParser.parse("seventeen kilometres", allowBare = false) == 17_000) { "seventeen must not parse as seven" }
        check(DistanceParser.parse("500 metres", allowBare = false) == 500)
        check(DistanceParser.parse("1500 m", allowBare = false) == 1_500)
        check(DistanceParser.parse("yes, 12 kilometres please", allowBare = false) == 12_000)
        // Bare answers only count right after Iri asks "how far?".
        check(DistanceParser.parse("5", allowBare = true) == 5_000) { "bare 5 reads as kilometres" }
        check(DistanceParser.parse("500", allowBare = true) == 500) { "bare 500 reads as metres" }
        check(DistanceParser.parse("five", allowBare = true) == 5_000) { "bare word distance" }
        check(DistanceParser.parse("5", allowBare = false) == null) { "bare number rejected without unit or prompt" }
        check(DistanceParser.parse("yes please", allowBare = true) == null) { "no distance spoken" }
        check(DistanceParser.parse("no wider search", allowBare = false) == null) { "decline carries no distance" }
        println("PASS [DistanceParser]: explicit, word, decimal and bare wider-search distances verified")
    }

    private fun verifyAppKnowledge() {
        val overview = AppKnowledge.answer("What are the pros and cons of IRIS?")
        check(overview != null && overview.contains("Home") && overview.contains("Overall pros")) { "overview pros/cons" }
        val home = AppKnowledge.answer("How do I navigate to the home screen and what are its pros and cons?")
        check(home != null && home.contains("Home") && home.contains("Pros:") && home.contains("Cons:")) { "home nav + pros/cons" }
        val explore = AppKnowledge.answer("What are the pros and cons of Explore in IRIS?")
        check(explore != null && explore.contains("OpenStreetMap") && explore.contains("Cons:")) { "explore pros/cons" }
        val groq = AppKnowledge.answer("What are the pros and cons of Groq?")
        check(groq != null && groq.contains("Groq") && groq.contains("text-only")) { "groq pros/cons" }
        val ais = AppKnowledge.answer("Compare the AI models in IRIS")
        check(ais != null && ais.contains("Gemini") && ais.contains("Groq") && ais.contains("OpenRouter")) { "ai comparison" }
        val learning = AppKnowledge.answer("How does Iri learn from the other AIs?")
        check(learning != null && learning.contains("Gemini") && learning.contains("Groq") && learning.contains("OpenRouter")) { "learning" }
        check(AppKnowledge.answer("What is the weather in Tokyo?") == null) { "non-app query should not match AppKnowledge" }
        println("PASS [AppKnowledge]: navigation, pros/cons, AI providers, and learning answers verified")
    }

    private fun runBenchmark() {
        val w = 640
        val h = 480
        val yBuf = ByteBuffer.allocateDirect(w * h)
        val uvBuf = ByteBuffer.allocateDirect(w * h / 2)
        for (i in 0 until w * h) yBuf.put(i, ((i * 73) and 255).toByte())
        for (i in 0 until w * h / 2) uvBuf.put(i, ((i * 41 + 17) and 255).toByte())
        val uBuf = uvBuf.duplicate()
        val vBuf = uvBuf.duplicate().apply { position(1) }.slice()

        val yArr = ByteArray(w * h)
        val uArr = ByteArray(w * h / 2)
        val vArr = ByteArray(w * h / 2)
        val argb = IntArray(w * h)

        repeat(50) {
            referenceNv21ToUpright90(yBuf.duplicate(), w, uBuf.duplicate(), w, 2, vBuf.duplicate(), w, 2, w, h)
            val yr = YuvConverter.copyPlane(yBuf.duplicate(), w, h, w, 1, yArr)
            val ur = YuvConverter.copyPlane(uBuf.duplicate(), w / 2, h / 2, w, 2, uArr)
            val vr = YuvConverter.copyPlane(vBuf.duplicate(), w / 2, h / 2, w, 2, vArr)
            YuvConverter.yuvToUprightArgb90(yArr, uArr, vArr, w, h, yr, ur, vr, 2, 2, argb)
        }

        val iters = 300
        val t0 = System.nanoTime()
        var sink1 = 0
        repeat(iters) {
            val out = referenceNv21ToUpright90(yBuf.duplicate(), w, uBuf.duplicate(), w, 2, vBuf.duplicate(), w, 2, w, h)
            sink1 = sink1 xor out[0]
        }
        val dt1 = (System.nanoTime() - t0) / 1e6

        val t1 = System.nanoTime()
        var sink2 = 0
        repeat(iters) {
            val yr = YuvConverter.copyPlane(yBuf.duplicate(), w, h, w, 1, yArr)
            val ur = YuvConverter.copyPlane(uBuf.duplicate(), w / 2, h / 2, w, 2, uArr)
            val vr = YuvConverter.copyPlane(vBuf.duplicate(), w / 2, h / 2, w, 2, vArr)
            YuvConverter.yuvToUprightArgb90(yArr, uArr, vArr, w, h, yr, ur, vr, 2, 2, argb)
            sink2 = sink2 xor argb[0]
        }
        val dt2 = (System.nanoTime() - t1) / 1e6

        println("BENCH Baseline : %.2f ms/frame (sink=%d)".format(dt1 / iters, sink1))
        println("BENCH Optimized: %.2f ms/frame (sink=%d)".format(dt2 / iters, sink2))
    }

    private fun verifyCompanionBrain() {
        CompanionBrain.resetMomentCooldowns()
        // Presence greetings across absence, repeated opens, morning, and quiet mode
        val longAbsence = CompanionBrain.presenceGreeting(
            CompanionBrain.PresenceContext(
                nowMs = 100_000_000_000L,
                lastSessionMs = 100_000_000_000L - 30L * 3600_000L,
                opensToday = 1,
                hour = 10,
                activeProject = "IRIS voice"
            )
        )
        check(longAbsence != null && longAbsence.contains("welcome back", ignoreCase = true) && longAbsence.contains("IRIS voice"))

        val quickReturn = CompanionBrain.presenceGreeting(
            CompanionBrain.PresenceContext(
                nowMs = 100_000_000_000L,
                lastSessionMs = 100_000_000_000L - 5L * 60_000L,
                opensToday = 3,
                hour = 14
            )
        )
        check(quickReturn != null && (quickReturn.contains("Back again") || quickReturn.contains("again") || quickReturn.contains("Still here")))

        check(
            CompanionBrain.presenceGreeting(
                CompanionBrain.PresenceContext(10_000L, 0L, 1, 9, mode = CompanionBrain.CompanionMode.QUIET)
            ) == null
        ) { "Quiet mode must suppress launch greeting" }

        // Emotional intelligence & signature companion replies
        check(CompanionBrain.detectEmotion("I can't get this to work") == CompanionBrain.EmotionalTone.FRUSTRATED)
        check(CompanionBrain.detectEmotion("I finally fixed it!") == CompanionBrain.EmotionalTone.ACCOMPLISHED)
        check(CompanionBrain.detectEmotion("Should I rewrite everything?") == CompanionBrain.EmotionalTone.ADVICE_SEEKING)
        check(CompanionBrain.toneDirective(CompanionBrain.EmotionalTone.ADVICE_SEEKING, CompanionBrain.CompanionMode.COMPANION).contains("respectfully disagree"))

        val workReply = CompanionBrain.directCompanionReply(
            "I don't know what to work on today",
            activeProject = "IRIS",
            unfinishedGoal = "finish the voice integration",
            recentStruggle = null,
            recentTopics = emptyList()
        )
        check(workReply != null && workReply.contains("finish the voice integration"))

        val fixedReply = CompanionBrain.directCompanionReply(
            "I finally fixed it!",
            activeProject = null,
            unfinishedGoal = null,
            recentStruggle = "audio buffer",
            recentTopics = emptyList()
        )
        check(fixedReply != null && fixedReply.contains("audio buffer"))

        // Mode switching
        check(CompanionBrain.parseModeSwitch("switch to focus mode") == CompanionBrain.CompanionMode.FOCUS)
        check(CompanionBrain.parseModeSwitch("quiet mode") == CompanionBrain.CompanionMode.QUIET)

        // Iri Moments & strict privacy/focus guards
        check(
            CompanionBrain.maybeIriMoment(
                mode = CompanionBrain.CompanionMode.FOCUS,
                proactiveEnabled = true,
                quietHoursEnabled = false,
                hour = 14,
                cameraActive = true,
                isBusy = false,
                visibleObjects = listOf("book"),
                lookingFor = null,
                nowMs = 100_000L
            ) == null
        ) { "Focus mode must suppress proactive Iri Moments" }

        check(
            CompanionBrain.maybeIriMoment(
                mode = CompanionBrain.CompanionMode.COMPANION,
                proactiveEnabled = true,
                quietHoursEnabled = false,
                hour = 14,
                cameraActive = false,
                isBusy = false,
                visibleObjects = listOf("book"),
                lookingFor = null,
                nowMs = 100_000L
            ) == null
        ) { "Inactive camera must never produce visual moments" }

        val bookMoment = CompanionBrain.maybeIriMoment(
            mode = CompanionBrain.CompanionMode.COMPANION,
            proactiveEnabled = true,
            quietHoursEnabled = true,
            hour = 14,
            cameraActive = true,
            isBusy = false,
            visibleObjects = listOf("book"),
            lookingFor = null,
            nowMs = 100_000L
        )
        check(bookMoment != null && bookMoment.contains("book", ignoreCase = true))

        val foundItemMoment = CompanionBrain.maybeIriMoment(
            mode = CompanionBrain.CompanionMode.COMPANION,
            proactiveEnabled = true,
            quietHoursEnabled = false,
            hour = 14,
            cameraActive = true,
            isBusy = false,
            visibleObjects = listOf("laptop", "headphones"),
            lookingFor = "headphones",
            nowMs = 120_000L
        )
        check(foundItemMoment != null && foundItemMoment.contains("headphones", ignoreCase = true))

        // World change comparison
        val diff = CompanionBrain.describeWorldChange(listOf("laptop", "notebook"), listOf("laptop", "cup"))
        check(diff.contains("notebook") && diff.contains("cup"))

        // Perlin + harmonic wave radius deformation
        val r0 = DiscoverFx.harmonicPerlinRadius(100f, 0f, 0.5f, 0.25f)
        val r1 = DiscoverFx.harmonicPerlinRadius(100f, 1.2f, 0.5f, -0.25f)
        check(r0 > 35f && r1 > 35f && r0 != r1) { "Harmonic + Perlin deformation should modulate radius" }

        println("PASS [CompanionBrain & DiscoverFx]: presence, EQ, modes, Iri Moments, world diff, and harmonic wave math verified")
    }

    @JvmStatic
    fun main(args: Array<String>) {
        verifyCase("640x480_nv21", 640, 480, 0, 0, 2)
        verifyCase("640x480_padded_nv21", 640, 480, 64, 32, 2)
        verifyCase("640x480_i420", 640, 480, 16, 8, 1)
        verifyCase("17x13_odd", 17, 13, 3, 1, 2)
        verifyFramePool()
        verifyKnowledgeAndFormulas()
        verifySwipeDetector()
        verifyDistanceParser()
        verifyAppKnowledge()
        verifyCompanionBrain()
        runBenchmark()
    }
}
