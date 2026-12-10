package com.iris.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix as GlMatrix
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.google.ar.core.*
import com.google.ar.core.Camera
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imageclassifier.ImageClassifier
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.util.concurrent.Executors
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class MainActivity : ComponentActivity(), GLSurfaceView.Renderer {
    /** A detection in the upright camera image. */
    private class Found(
        val name: String, val score: Float, val rect: RectF, val imageW: Int,
        val picture: Bitmap,
        val inferred: Boolean = false
    )

    private class Shot(
        val found: List<Found>, val inverse: FloatArray?, val text: List<TextFound> = emptyList()
    )
    private class TextFound(val text: String, val rect: RectF, val imageW: Int)

    /** A card pinned to a point in the real world. */
    private class Pin(val id: Int, val name: String, var anchor: Anchor) {
        var picture: Bitmap? = null
        var obj = ""                      // what was tapped, e.g. "clock"
        @Volatile var topic = ""          // second keyword from the follow-up, e.g. "ticking"
        @Volatile var loading = true      // rainbow border until the explanation is ready
        var saved = false
        var widthM = 0.1f     // real size of the object, in metres
        var heightM = 0.1f
        var measured = false
        @Volatile var title = ""
        @Volatile var body = ""
        var lastCard: Card? = null
    }

    private companion object {
        const val MAX_PINNED_CARDS = 8
        const val MAX_WALL_CARDS = 60
        val IGNORED_CLASSES = setOf(
            "window shade", "window screen", "shower curtain", "web site", "menu",
            "toilet seat", "nipple", "brassiere", "diaper", "tile roof", "thatch"
        )
    }

    private lateinit var glView: GLSurfaceView
    private lateinit var hud: OverlayView
    private lateinit var face: IriView
    private lateinit var metrics: Metrics
    private val background = Background()
    @Volatile private var session: Session? = null
    private var installAsked = false
    private var running = false

    private lateinit var iri: Iri
    private val assistant = Assistant()
    private lateinit var store: CardStore
    private lateinit var memory: InteractionMemory
    @Volatile private var seen = listOf<String>()
    @Volatile private var cameraReadyAnnounced = false
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private lateinit var guide: Guide
    private var afterLocation: (() -> Unit)? = null
    private val askLocation =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
            if (granted.values.any { it }) afterLocation?.invoke()
            else iri.say("I need the location permission to find places.")
            afterLocation = null
        }
    private val askMic =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) {
                if (pendingLaunchIntro) startLaunchIntro() else iri.startVoiceControl()
            } else {
                if (pendingLaunchIntro) {
                    pendingLaunchIntro = false
                    face.visibility = View.VISIBLE
                    iri.say(launchIntroText)
                }
                hud.note("Iri needs microphone access for voice commands. Tap Iri to try again.")
            }
        }

    private val launchIntroText = "Hi, I'm Iri, your camera companion. You can ask me about things you see, " +
        "or choose a topic by voice. Say a topic like Space, or say skip topics to start exploring."

    private var gestures: Gestures? = null
    private val framePool = FramePool(1)
    private var classifier: ImageClassifier? = null
    private var detector: ObjectDetector? = null
    private lateinit var textRecognizer: TextRecognizer
    private var inferenceCrop: Bitmap? = null
    private val inferenceCanvas = Canvas()
    private val inferencePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val inferenceSource = Rect()
    private val inferenceTarget = Rect()
    private var shots = 0
    @Volatile private var handSeen = false
    @Volatile private var hasPins = false

    private val worker = Executors.newSingleThreadExecutor()
    private val net = Executors.newSingleThreadExecutor()
    private val storage = Executors.newSingleThreadExecutor()

    @Volatile private var busy = false
    @Volatile private var mode = Mode.VISION
    @Volatile private var results: Shot? = null

    // Used only on the GL thread
    private var width = 1
    private var height = 1
    private var boxes = listOf<Box>()
    private var boxTime = 0L
    private val pins = mutableListOf<Pin>()
    private val closed = mutableMapOf<String, Long>()
    private class Spot(val card: Saved, val picture: Bitmap?, val x: Float, val y: Float, val z: Float)
    private var wall: List<Spot>? = null        // GL thread only
    @Volatile private var wallQuery = ""
    private var nextId = 0
    private class PendingPick(val box: Box, val screenX: Float, val screenY: Float, val tappedAt: Long)
    private var pickAt: PendingPick? = null
    private var pendingLaunchIntro = false
    @Volatile private var destroyed = false

    private val askCamera =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (!ok) hud.note("Camera permission is needed. Enable it in Settings.")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        metrics = Metrics(this)
        glView = GLSurfaceView(this)
        glView.preserveEGLContextOnPause = true
        glView.setEGLContextClientVersion(2)
        glView.setRenderer(this)
        hud = OverlayView(this)
        val root = FrameLayout(this)
        root.addView(glView)
        root.addView(hud)
        face = IriView(this)
        face.visibility = View.VISIBLE
        val dp = resources.displayMetrics.density
        root.addView(
            face,
            FrameLayout.LayoutParams((92 * dp).toInt(), (92 * dp).toInt(), Gravity.BOTTOM or Gravity.END).apply {
                bottomMargin = (82 * dp).toInt()
            }
        )
        root.setBackgroundColor(Theme.ink)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        hud.onChrome = { face.visibility = View.VISIBLE }
        setContentView(root)
        store = CardStore(this)
        memory = InteractionMemory(this)
        iri = Iri(this, face, { hud.note(it); hideNoteLater(maxOf(9000L, it.length * 70L + 5000L)) }, { heard(it) }) {
            hud.note("Voice input isn't available right now. Tap Iri to try again.")
            hideNoteLater()
        }
        face.setOnClickListener {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                iri.startVoiceControl()
            } else {
                askMic.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        guide = Guide(this, { iri.say(it) }) { action ->
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            ) {
                action()
            } else {
                afterLocation = action
                askLocation.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                )
            }
        }
        hud.onSave = { id -> glView.queueEvent { save(id) } }
        hud.onSpeak = { c -> iri.say(spoken(c.body)) }
        hud.onLibrary = { Library.show(this, store) }
        hud.onRead = { iri.say(it) }
        hud.onReadText = { iri.say(readText(it)) }
        hud.onTileSave = { tile ->
            storage.execute {
                val saved = store.add(tile.name, tile.body, tile.picture)
                if (!destroyed) runOnUiThread {
                    iri.say(if (saved) assistant.onCardSaved() else "I couldn't save that card. Please try again.")
                }
            }
        }
        hud.onShare = { words ->
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, words),
                    "Share card"
                )
            )
        }
        hud.onMode = { m ->
            mode = m
            glView.queueEvent { clear() }
            if (m != Mode.CARDS) wallQuery = ""
            val count = store.search(wallQuery).size
            iri.noteQuietly(assistant.onModeChanged(m, count))
            hideNoteLater()
        }
        hud.onPick = { box, x, y -> glView.queueEvent {
            pickAt = PendingPick(box, x, y, SystemClock.uptimeMillis())
        } }
        hud.onTopics = { list ->
            interests = list
            cameraReadyAnnounced = true
            iri.say(if (list.isEmpty()) {
                "No topic needed. Point at an object and tap it to make a card."
            } else {
                "Great. I'll connect what you find to ${list.joinToString(", ")}. Tap an object to make a card."
            })
        }
        hud.onClose = { id -> glView.queueEvent { close(id) } }

        registerConnectivityMonitor()

        if (savedInstanceState == null) {
            val hello = Welcome.greeting(store.all().size)
            iri.say(hello)
            Welcome.show(this, root, hello) {
                face.visibility = View.VISIBLE
                pendingLaunchIntro = true
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    pendingLaunchIntro = false
                    startLaunchIntro()
                } else {
                    askMic.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        } else {
            cameraReadyAnnounced = true
        }

        worker.execute {
            setupDetector()
            setupClassifier()
            if (!destroyed && gestures == null) gestures = Gestures(this)
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            askCamera.launch(Manifest.permission.CAMERA)
        }
    }

    private fun registerConnectivityMonitor() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivityManager = cm
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (destroyed || !cameraReadyAnnounced) return
                assistant.connectivityUpdate(true)?.let { msg ->
                    runOnUiThread { if (!destroyed) { iri.noteQuietly(msg); hideNoteLater() } }
                }
            }

            override fun onLost(network: Network) {
                if (destroyed || !cameraReadyAnnounced) return
                val online = Info.isOnline(this@MainActivity)
                if (!online) {
                    assistant.connectivityUpdate(false)?.let { msg ->
                        runOnUiThread { if (!destroyed) { iri.say(msg); hideNoteLater() } }
                    }
                }
            }
        }
        networkCallback = cb
        try {
            cm.registerDefaultNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            if (session == null) {
                if (ArCoreApk.getInstance().requestInstall(this, !installAsked) ==
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED
                ) {
                    installAsked = true
                    return
                }
                val s = Session(this)
                val config = Config(s)
                config.updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                config.focusMode = Config.FocusMode.AUTO
                // Door and wall cards need ARCore to track vertical surfaces in the room.
                config.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                if (s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
                    config.depthMode = Config.DepthMode.AUTOMATIC
                }
                s.configure(config)
                session = s
            }
            session?.resume()
            glView.onResume()
            running = true
        } catch (e: Exception) {
            Log.e("IRIS", "AR start failed", e)
            hud.note("AR could not start: ${e.javaClass.simpleName}")
        }
    }

    private fun startLaunchIntro() {
        pendingLaunchIntro = false
        cameraReadyAnnounced = false
        face.visibility = View.VISIBLE
        iri.sayAndListen(launchIntroText)
    }

    override fun onPause() {
        super.onPause()
        iri.stopVoiceControl()
        if (running) {
            glView.onPause()
            session?.pause()
            running = false
        }
    }

    override fun onDestroy() {
        destroyed = true
        super.onDestroy()
        networkCallback?.let { cb ->
            try {
                connectivityManager?.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        iri.close()
        guide.close()
        metrics.close()
        session?.close()
        worker.execute {
            gestures?.close()
            textRecognizer.close()
            inferenceCrop?.recycle()
            detector?.close()
            classifier?.close()
        }
        worker.shutdown()
        net.shutdown()
        storage.shutdown()
    }

    private fun setupDetector() {
        try {
            val options = ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("efficientdet_lite0.tflite").build())
                .setRunningMode(RunningMode.IMAGE)
                .setScoreThreshold(0.35f)
                .setMaxResults(10)
                .build()
            detector = ObjectDetector.createFromOptions(this, options)
        } catch (e: Exception) {
            Log.e("IRIS", "Detector setup failed", e)
            runOnUiThread { hud.note("Model not loaded. Run get_models.sh.") }
        }
    }

    private fun setupClassifier() {
        try {
            classifier = ImageClassifier.createFromOptions(
                this,
                ImageClassifier.ImageClassifierOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("efficientnet_lite0.tflite").build())
                    .setRunningMode(RunningMode.IMAGE)
                    .setMaxResults(3)
                    .build()
            )
        } catch (e: Exception) {
            Log.e("IRIS", "Classifier not loaded", e)
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = background.create()

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h
        GLES20.glViewport(0, 0, w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (destroyed) return
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val s = session ?: return
        try {
            s.setCameraTextureName(background.textureId)
            @Suppress("DEPRECATION")
            s.setDisplayGeometry(windowManager.defaultDisplay.rotation, width, height)
            val frame = s.update()
            background.draw(frame)
            val camera = frame.camera
            val tracking = camera.trackingState == TrackingState.TRACKING
            results?.let { results = null; place(frame, it, tracking) }
            val tiles = if (mode == Mode.CARDS && tracking) projectWall(camera) else emptyList()
            pickAt?.let {
                if (tracking) {
                    closed.remove(it.box.name)
                    pin(frame, it.box, it.screenX, it.screenY)
                    pickAt = null
                } else if (SystemClock.uptimeMillis() - it.tappedAt > 900L) {
                    runOnUiThread { if (!destroyed) hud.note("Move the phone slowly until AR tracking is ready, then tap again.") }
                    pickAt = null
                }
            }
            hasPins = pins.isNotEmpty()
            sendToAi(frame)
            metrics.frame(mode.name)

            if (SystemClock.uptimeMillis() - boxTime > 1000) boxes = emptyList()
            val cards = if (tracking) project(camera) else emptyList()
            val info = if (tracking) metrics.summary else "Move the phone slowly to start AR"
            val shown = boxes
            seen = shown.map { it.name }.distinct()
            if (!destroyed) runOnUiThread { if (!destroyed) hud.update(shown, cards, info, tiles) }
        } catch (e: Exception) {
            Log.e("IRIS", "Frame failed", e)
        }
    }

    private fun sendToAi(frame: Frame) {
        if (destroyed) return
        val current = mode
        if (busy || current == Mode.CARDS) return
        val slot = framePool.acquire() ?: return
        val image = try {
            frame.acquireCameraImage()
        } catch (e: Exception) {
            framePool.release(slot)
            return
        }
        try {
            slot.copyFrom(image)
        } catch (e: Exception) {
            framePool.release(slot)
            return
        } finally {
            image.close()
        }
        val camera = frame.camera
        val inverse = if (camera.trackingState == TrackingState.TRACKING) {
            val out = FloatArray(16)
            if (GlMatrix.invertM(out, 0, viewProjection(camera), 0)) out else null
        } else null
        busy = true
        worker.execute {
            try {
                val begin = SystemClock.uptimeMillis()
                val upright = slot.buildUprightBitmap()
                val afterPreprocess = SystemClock.uptimeMillis()

                if (current == Mode.TEXT) {
                    val textStart = SystemClock.uptimeMillis()
                    // Keep the frame slot owned until ML Kit is finished reading its bitmap.
                    val recognized = Tasks.await(textRecognizer.process(InputImage.fromBitmap(upright, 0)))
                    val lines = recognized.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                        val bounds = line.boundingBox ?: return@mapNotNull null
                        if (line.text.isBlank()) null else TextFound(line.text, RectF(bounds), upright.width)
                    }
                    val end = SystemClock.uptimeMillis()
                    results = Shot(emptyList(), inverse, lines)
                    metrics.detection(end - begin, afterPreprocess - begin, end - textStart)
                    return@execute
                }

                shots++
                val hand = if (hasPins && (handSeen || shots % 2 == 0)) {
                    gestures?.read(upright, afterPreprocess)
                } else {
                    if (!hasPins) gestures?.reset()
                    null
                }
                handSeen = hand?.handDetected == true

                if (hand != null && hand.swipeDir != 0) {
                    val dir = hand.swipeDir
                    val hx = hand.handX
                    val hy = hand.handY
                    glView.queueEvent { dismissBySwipe(dir, hx, hy) }
                }

                val inferStart = SystemClock.uptimeMillis()
                val detected = detector?.detect(BitmapImageBuilder(upright).build())?.detections()?.map {
                    val c = it.categories().first()
                    val r = it.boundingBox()
                    Found(c.categoryName(), c.score(), RectF(r), upright.width, ImageCrops.cropThumbnail(upright, r))
                }?.toMutableList() ?: mutableListOf()

                // Expand identification using the 1,000-class ImageNet model for center objects missed by COCO
                val cx = upright.width / 2f
                val cy = upright.height / 2f
                val centerCovered = detected.any { it.name != "person" && it.rect.contains(cx, cy) }
                if (!centerCovered && !handSeen) {
                    classifyCenter(upright)?.let { detected.add(it) }
                }

                val end = SystemClock.uptimeMillis()
                results = Shot(detected, inverse)
                metrics.detection(end - begin, afterPreprocess - begin, end - inferStart)
            } catch (e: Exception) {
                Log.e("IRIS", "AI failed", e)
            } finally {
                framePool.release(slot)
                busy = false
            }
        }
    }

    private fun classifyCenter(upright: Bitmap): Found? {
        val cls = classifier ?: return null
        val side = min(upright.width, upright.height) * 0.62f
        val left = (upright.width - side) / 2f
        val top = (upright.height - side) / 2f
        val cropRect = RectF(left, top, left + side, top + side)
        val cropWidth = side.toInt().coerceAtLeast(1)
        var crop = inferenceCrop
        if (crop == null || crop.isRecycled || crop.width != cropWidth || crop.height != cropWidth) {
            crop?.recycle()
            crop = Bitmap.createBitmap(cropWidth, cropWidth, Bitmap.Config.ARGB_8888)
            inferenceCrop = crop
        }
        inferenceSource.set(left.toInt(), top.toInt(), (left + side).toInt(), (top + side).toInt())
        inferenceTarget.set(0, 0, cropWidth, cropWidth)
        inferenceCanvas.setBitmap(crop)
        inferenceCanvas.drawBitmap(upright, inferenceSource, inferenceTarget, inferencePaint)
        inferenceCanvas.setBitmap(null)
        val categories = cls.classify(BitmapImageBuilder(crop).build())
            .classificationResult().classifications().firstOrNull()?.categories() ?: return null
        val best = categories.firstOrNull {
            it.score() >= 0.40f && it.categoryName() !in IGNORED_CLASSES
        } ?: return null
        return Found(
            best.categoryName(), best.score(), cropRect, upright.width,
            ImageCrops.cropThumbnail(upright, cropRect), true
        )
    }

    /** Image pixels (upright picture) to screen pixels. */
    private fun toScreen(frame: Frame, r: RectF, imageW: Int): RectF {
        // Undo the 90 degree turn, then let ARCore map image pixels to the screen
        val input = floatArrayOf(r.top, imageW - r.left, r.bottom, imageW - r.right)
        val p = FloatArray(4)
        frame.transformCoordinates2d(Coordinates2d.IMAGE_PIXELS, input, Coordinates2d.VIEW, p)
        return RectF(min(p[0], p[2]), min(p[1], p[3]), max(p[0], p[2]), max(p[1], p[3]))
    }

    /** Converts detections to screen coordinates, measures distance, and handles Explore auto-pinning. */
    private fun place(frame: Frame, shot: Shot, tracking: Boolean) {
        if (mode == Mode.CARDS) return
        if (mode == Mode.TEXT) {
            boxes = shot.text.map { item ->
                val bounds = toScreen(frame, item.rect, item.imageW)
                Box(item.text.take(24), 1f, bounds, null, transcript = item.text)
            }
            boxTime = SystemClock.uptimeMillis()
            return
        }
        boxes = shot.found.map { f ->
            val rect = toScreen(frame, f.rect, f.imageW)
            if (tracking) shot.inverse?.let { follow(rect, it, frame.camera) }
            val hit = if (tracking) frame.hitTest(rect.centerX(), rect.centerY()).firstOrNull() else null
            Box(f.name, f.score, rect, hit?.distance, f.picture, f.inferred)
        }
        boxTime = SystemClock.uptimeMillis()

        if (mode == Mode.EXPLORE && tracking) {
            boxes.forEach { box ->
                val existing = pins.firstOrNull { it.name == box.name }
                if (existing != null) refit(frame, existing, box)
                // Cards are only made when the user touches an object (see pickAt).
            }
        }

        // Keep the assistant's current visual context without talking over the launch intro.
        if (cameraReadyAnnounced && !handSeen) {
            val primary = boxes.filter { !it.inferred && it.name != "person" && it.score >= 0.42f }
                .maxByOrNull { it.score }
            if (primary != null) {
                assistant.onObjectDetected(primary.name, SystemClock.uptimeMillis(), mode == Mode.EXPLORE)
            }
        }
    }

    private fun pin(frame: Frame, box: Box, screenX: Float, screenY: Float) {
        if (destroyed) return
        // Use the closest ARCore surface hit. If tracking has no surface estimate at this pixel
        // yet, pin a world-space point along the same camera ray so the tap still creates a card.
        val hit = try { frame.hitTest(screenX, screenY).firstOrNull() } catch (_: Exception) { null }
        val anchor = try { hit?.createAnchor() } catch (_: Exception) { null }
            ?: anchorAlongScreenRay(frame.camera, screenX, screenY)
        if (anchor == null) {
            runOnUiThread { if (!destroyed) hud.note("AR is still finding the scene. Move the phone slowly and tap again.") }
            return
        }
        if (pins.size >= MAX_PINNED_CARDS) pins.removeAt(0).anchor.detach()
        val p = Pin(nextId++, box.name, anchor)
        val body = Info.offline(box.name).second
        p.obj = box.name
        p.topic = Interests.topicFor(interests, box.name)   // e.g. clock -> Space, if you picked Space
        p.title = box.name.uppercase()
        p.body = "$body\n$title"
        measure(frame.camera, p, box.rect, hit?.distance ?: 1.5f)
        p.picture = box.picture
        pins.add(p)
        val started = SystemClock.uptimeMillis()
        net.execute {
            if (destroyed) return@execute
            val online = if (Info.isOnline(this)) Info.online(box.name) else null
            if (destroyed) return@execute
            if (online != null) {
                p.body = "${online.second}\n${online.first}"
            } else if (!Info.isOnline(this)) {
                assistant.connectivityUpdate(false)?.let { msg ->
                    if (!destroyed) runOnUiThread { if (!destroyed) { iri.noteQuietly(msg); hideNoteLater() } }
                }
            }
            // keep the rainbow border visible for a moment, then show the finished card
            val wait = 1200L - (SystemClock.uptimeMillis() - started)
            if (wait > 0) Thread.sleep(wait)
            p.loading = false
            followUp = p
            if (!destroyed) runOnUiThread {
                if (!destroyed) {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        askMic.launch(Manifest.permission.RECORD_AUDIO)
                    } else iri.ask("What else would you like to know about the ${box.name}?")
                }
            }
        }
    }

    /** Topics chosen on the launch panel (plus any the user said out loud). */
    @Volatile private var interests = listOf<String>()
    @Volatile private var addingTopic = false
    @Volatile private var changingTopic = false

    /** Asks out loud and listens; asks for the microphone first if needed. */
    private fun askAloud(text: String) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            iri.say(text); askMic.launch(Manifest.permission.RECORD_AUDIO)
        } else iri.ask(text)
    }

    /** Iri suggests things around you that connect to the chosen topics. */
    private fun suggest() {
        addingTopic = true            // the next thing said may be one more topic
        askAloud(Interests.suggestion(interests))
    }

    /** The card Iri is currently asking a follow-up question about. */
    @Volatile private var followUp: Pin? = null

    /**
     * "how the clock is ticking" about a clock card becomes a new card "Clock X Ticking":
     * the two keywords are the object and the first meaningful word that is left over.
     */
    private fun followUpCard(from: Pin, said: String) {
        val stop = setOf("how", "what", "why", "when", "where", "who", "which", "does", "do", "did", "is", "are", "was",
            "were", "be", "the", "a", "an", "it", "its", "this", "that", "these", "those", "of", "to", "in", "on", "at",
            "about", "tell", "me", "more", "can", "you", "i", "want", "know", "like", "please", "and", "or", "work", "works")
        val objWords = from.obj.lowercase().split(" ").toSet()
        val words = said.lowercase().replace(Regex("[^a-z' ]"), " ").split(" ").filter { it.isNotBlank() }
        val topic = words.firstOrNull { it !in stop && it !in objWords && it.removeSuffix("s") !in objWords }
            ?: words.firstOrNull { it !in stop } ?: return
        // No new card: the same card gets the new second keyword, and Iri explains it.
        from.topic = topic
        followUp = null
        net.execute {
            val online = Info.isOnline(this)
            val found = if (online) Info.search("${from.obj} $topic") else null
            val fact = Knowledge.facts[from.obj]?.text
            val explanation = when {
                found != null -> found.second
                fact != null -> "$fact I can't look up $topic without a connection."
                else -> "I couldn't find more about ${from.obj} and $topic yet."
            }
            followUp = from
            if (!destroyed) runOnUiThread {
                if (!destroyed) iri.ask(explanation + " Anything else you'd like to know?")
            }
        }
    }

    private fun dismissBySwipe(dir: Int, handX: Float, handY: Float) {
        if (pins.isEmpty()) return
        val focused = hud.focusedId
        val hx = handX * width
        val hy = handY * height
        val target = pins.firstOrNull { it.id == focused }
            ?: pins.minByOrNull { p ->
                val c = p.lastCard
                if (c != null) hypot(c.x - width / 2f, c.y - height / 2f) * 0.7f + hypot(c.x - hx, c.y - hy) * 0.3f
                else Float.MAX_VALUE
            } ?: return
        val snapshot = target.lastCard
        close(target.id)
        runOnUiThread {
            if (snapshot != null) hud.animateDismiss(snapshot, dir)
            iri.noteQuietly(assistant.onCardDismissed(target.name))
            hideNoteLater()
        }
    }

    private fun viewProjection(camera: Camera): FloatArray {
        val view = FloatArray(16)
        val proj = FloatArray(16)
        val both = FloatArray(16)
        camera.getViewMatrix(view, 0)
        camera.getProjectionMatrix(proj, 0, 0.1f, 100f)
        GlMatrix.multiplyMM(both, 0, proj, 0, view, 0)
        return both
    }

    /** Creates a stable ARCore anchor 1.5 m along the tapped pixel's current world-space ray. */
    private fun anchorAlongScreenRay(camera: Camera, screenX: Float, screenY: Float): Anchor? {
        val inverse = FloatArray(16)
        if (!GlMatrix.invertM(inverse, 0, viewProjection(camera), 0)) return null
        val ndcX = screenX / width * 2f - 1f
        val ndcY = 1f - screenY / height * 2f
        fun unproject(z: Float): FloatArray? {
            val point = FloatArray(4)
            GlMatrix.multiplyMV(point, 0, inverse, 0, floatArrayOf(ndcX, ndcY, z, 1f), 0)
            val w = point[3]
            if (!w.isFinite() || kotlin.math.abs(w) < 1e-6f) return null
            return floatArrayOf(point[0] / w, point[1] / w, point[2] / w)
        }
        val near = unproject(-1f) ?: return null
        val far = unproject(1f) ?: return null
        val direction = FloatArray(3) { far[it] - near[it] }
        val length = sqrt(direction.sumOf { (it * it).toDouble() }).toFloat()
        if (!length.isFinite() || length < 1e-6f) return null
        val pose = Pose.makeTranslation(
            near[0] + direction[0] / length * 1.5f,
            near[1] + direction[1] / length * 1.5f,
            near[2] + direction[2] / length * 1.5f
        )
        return try { session?.createAnchor(pose) } catch (_: Exception) { null }
    }

    /** Moves a rectangle from the old camera view to where it is in the current one. */
    private fun follow(rect: RectF, oldInverse: FloatArray, camera: Camera) {
        val x = rect.centerX() / width * 2 - 1
        val y = 1 - rect.centerY() / height * 2
        fun unproject(z: Float): FloatArray {
            val p = FloatArray(4)
            GlMatrix.multiplyMV(p, 0, oldInverse, 0, floatArrayOf(x, y, z, 1f), 0)
            return floatArrayOf(p[0] / p[3], p[1] / p[3], p[2] / p[3])
        }
        val near = unproject(-1f)
        val far = unproject(1f)
        val d = FloatArray(3) { far[it] - near[it] }
        val length = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
        // A point about 1.5 m along the old line of sight
        val world = floatArrayOf(
            near[0] + d[0] / length * 1.5f,
            near[1] + d[1] / length * 1.5f,
            near[2] + d[2] / length * 1.5f,
            1f
        )
        val clip = FloatArray(4)
        GlMatrix.multiplyMV(clip, 0, viewProjection(camera), 0, world, 0)
        if (clip[3] <= 0f) return
        rect.offset(
            (clip[0] / clip[3] + 1) / 2 * width - rect.centerX(),
            (1 - clip[1] / clip[3]) / 2 * height - rect.centerY()
        )
    }

    private fun measure(camera: Camera, p: Pin, rect: RectF, metres: Float) {
        val proj = FloatArray(16)
        camera.getProjectionMatrix(proj, 0, 0.1f, 100f)
        val measuredWidth = rect.width() * metres / (proj[0] * width / 2)
        val measuredHeight = rect.height() * metres / (proj[5] * height / 2)
        if (!measuredWidth.isFinite() || !measuredHeight.isFinite() || measuredWidth <= 0f || measuredHeight <= 0f) return
        if (p.measured) {
            p.widthM = p.widthM * 0.75f + measuredWidth * 0.25f
            p.heightM = p.heightM * 0.75f + measuredHeight * 0.25f
        } else {
            p.widthM = measuredWidth
            p.heightM = measuredHeight
            p.measured = true
        }
    }

    /** Refreshes the original size estimate without ever moving the world anchor. */
    private fun refit(frame: Frame, p: Pin, box: Box) {
        val hit = frame.hitTest(box.rect.centerX(), box.rect.centerY()).firstOrNull() ?: return
        measure(frame.camera, p, box.rect, hit.distance)
    }

    private fun readText(text: String): String {
        val clean = text.trim()
        if (clean.isEmpty()) return "I couldn't read any text there. Try holding the camera steady and closer."
        val explanation = Formulas.explain(clean)
        return if (explanation.isNotEmpty()) "The text says: $clean. $explanation"
        else "The text says: $clean"
    }

    private val hideNote = Runnable { hud.note(null) }

    private fun hideNoteLater(ms: Long = 9000) {
        hud.removeCallbacks(hideNote)
        hud.postDelayed(hideNote, ms)
    }

    /** Removes the source tag before reading aloud. */
    private fun spoken(body: String) = body.substringBeforeLast('\n')

    private fun save(id: Int) {
        val p = pins.firstOrNull { it.id == id } ?: return
        storage.execute {
            val saved = store.add(p.name, p.body, p.picture)
            if (destroyed) return@execute
            if (saved) glView.queueEvent { p.saved = true }
            runOnUiThread {
                iri.say(if (saved) assistant.onCardSaved() else "I couldn't save that card. Please try again.")
                hideNoteLater()
            }
        }
    }

    /** Iri's commands. Runs on the main thread. */
    private fun heard(said: String) {
        val q = said.lowercase().trim()
            .replaceFirst(Regex("^(?:hey\\s+)?iri(?:\\s+buddy)?\\b[\\s,:;.!?-]*"), "")
            .trim()
        if (Regex("\\b(stop listening|stop voice control|pause listening)\\b").containsMatchIn(q)) {
            iri.stopVoiceControl()
            iri.say("Okay, I'll stop listening. Tap me when you need me.")
            return
        }
        memory.handle(q)?.let { iri.say(it); return }
        memory.recordQuestion(q)
        if (handleTopicCommand(q)) return
        val appCommand = Regex("\\b(remove|delete|save|remember|clear|dismiss|close|share|open|add (?:a )?(?:topic|interest)|switch to|go back|return to|explore|vision|camera|text|cards?|read text|my cards|saved cards|library)\\b")
            .containsMatchIn(q)
        // General questions should be answered even while the intro, topic entry,
        // or a card follow-up is active. Otherwise those modes consume the utterance.
        if (guide.handle(q)) return
        if (changingTopic && !appCommand) {
            changingTopic = false
            val topic = q.trim().trimEnd('.', '!', '?')
            if (topic.isNotBlank()) replaceTopics(topic)
            return
        }
        if (addingTopic && !appCommand) {
            addingTopic = false
            val negative = Regex("\\b(no|nothing|nope|stop|that's all|done|enough|cancel)\\b").containsMatchIn(q)
            val question = Regex("^(what|how|why|who|when|where|show|find|tell)\\b").containsMatchIn(q)
            if (negative) { iri.say("Okay. Touch anything around you to explore it."); return }
            if (!question && q.isNotBlank()) {
                val topic = q.replace(Regex("^(i like|i love|i'm interested in|i am interested in|add|about|also|and)\\s+"), "").trim()
                if (topic.isNotEmpty()) {
                    interests = interests + topic.replaceFirstChar { it.uppercase() }
                    runOnUiThread { hud.addTopic(topic) }
                    iri.say("Added $topic. Touch anything around you and I'll connect it to your topics.")
                    return
                }
            }
        }
        if (hud.intro.active) {
            val skipTopics = Regex("\\b(skip topics|no topics|skip topic selection)\\b").containsMatchIn(q)
            val startExploring = Regex("\\b(start exploring|begin exploring|let's explore|lets explore)\\b").containsMatchIn(q)
            if (skipTopics || startExploring) {
                hud.intro.startFromVoice(skipTopics)
                hud.invalidate()
                return
            }
            hud.intro.selectFromVoice(q)?.let { topic ->
                hud.invalidate()
                iri.say("$topic selected. Say another topic, or say start exploring. You can also say skip topics.")
                return
            }
        }
        val waitingOn = followUp
        if (waitingOn != null && !appCommand) {
            val done = Regex("\\b(no|nothing|nope|stop|that's all|that is all|done|enough|cancel)\\b")
            followUp = null
            if (done.containsMatchIn(q)) { iri.say("Okay. Touch anything else you'd like to explore."); return }
            if (pins.contains(waitingOn) && !Regex("\\b(save|remember|remove|delete|close|clear|dismiss|share|explore|vision|text|my cards?)\\b").containsMatchIn(q)) {
                followUpCard(waitingOn, q); return
            }
        }
        // Whole words only, so "bread" does not trigger "read"
        fun has(vararg w: String) = w.any { Regex("\\b${it}s?\\b").containsMatchIn(q) }
        when {
            has("add topic", "add a topic", "add interest", "add an interest") -> {
                val topic = q.replaceFirst(
                    Regex("^.*?\\b(?:add|include)\\s+(?:a[n]?\\s+)?(?:topic|interest)\\b\\s*"), ""
                ).trim().trimEnd('.', '!', '?')
                if (topic.isBlank()) {
                    addingTopic = true
                    askAloud("What topic should I add?")
                } else {
                    interests = interests + topic.replaceFirstChar { it.uppercase() }
                    hud.addTopic(topic)
                    iri.say("Added $topic to your interests.")
                }
            }
            has("clear all", "remove all cards", "dismiss all cards", "clear everything") -> {
                glView.queueEvent { clear() }
                iri.say("All open cards cleared.")
            }
            has("remove", "delete", "close", "dismiss") && has("card", "this", "that", "selected", "current") -> {
                glView.queueEvent {
                    val target = targetPin(q)
                    if (target == null) runOnUiThread { iri.say("There isn't an open card to remove.") }
                    else {
                        val name = target.name
                        close(target.id)
                        runOnUiThread { iri.say("Removed the $name card.") }
                    }
                }
            }
            has("share") && has("card", "this", "that", "selected", "current") -> glView.queueEvent {
                val p = targetPin(q)
                if (p == null) runOnUiThread { iri.say("There isn't an open card to share.") }
                else runOnUiThread { hud.onShare("${p.title}: ${spoken(p.body)}") }
            }
            has("read", "say") && has("card", "selected", "current") -> glView.queueEvent {
                val p = targetPin(q)
                if (p == null) runOnUiThread { iri.say("There isn't an open card to read.") }
                else runOnUiThread { iri.say(spoken(p.body)) }
            }
            has("yes", "sure", "okay", "tell me more", "how does it work", "explain it", "explore it") &&
                assistant.lastSpotted != null -> {
                val topic = assistant.lastSpotted!!
                answer(topic, "")
            }
            has("save", "remember") -> glView.queueEvent {
                val p = targetPin(q)
                if (p != null) {
                    save(p.id)
                } else {
                    runOnUiThread { iri.say("Open a card first, then ask me to save it.") }
                }
            }
            has("my card", "saved", "find", "search") -> {
                val topic = q.replace(Regex("\\b(show|find|search|open|me|my|saved|cards?|about|for|of|the)\\b"), " ")
                    .trim().replace(Regex(" +"), " ")
                val n = store.search(topic).size
                wallQuery = topic
                hud.switchTo(Mode.CARDS)
                iri.say(if (n == 1) "I found one card." else "I found $n cards.")
            }
            has("cards", "library") -> {
                hud.switchTo(Mode.CARDS)
                iri.say("Here are your saved cards.")
            }
            has("explore") -> hud.switchTo(Mode.EXPLORE).also {
                iri.say(assistant.onModeChanged(Mode.EXPLORE, store.all().size))
            }
            has("text", "read text", "read this") -> hud.switchTo(Mode.TEXT).also {
                iri.say(assistant.onModeChanged(Mode.TEXT, store.all().size))
            }
            has("vision", "camera", "back to camera") -> hud.switchTo(Mode.VISION).also {
                iri.say(assistant.onModeChanged(Mode.VISION, store.all().size))
            }
            has("close", "clear", "dismiss") -> {
                glView.queueEvent { clear() }
                iri.say("Cleared.")
            }
            has("what do you see", "what is this", "what's this", "look") -> {
                val names = seen
                if (names.isEmpty()) iri.say("I don't recognise anything yet. Show me something closer.")
                else {
                    answer(names.first(), "I see ${Assistant.withArticle(names.first())}. ")
                }
            }
            else -> {
                val topic = q.replace(Regex("^(what is|what's|what are|who is|who was|tell me about|explain|define)\\s+"), "")
                    .removePrefix("a ").removePrefix("an ").removePrefix("the ").trim()
                if (topic.isEmpty()) iri.say("Yes? Ask me about something.") else answer(topic, "")
            }
        }
    }

    /** Handles explicit topic changes at any point in the voice conversation. */
    private fun handleTopicCommand(q: String): Boolean {
        val change = Regex("^(?:please )?(?:change|switch|replace)(?: my)? (?:topic|topics|interest|interests)(?: to| with)?(?:\\s+(.+))?$")
            .find(q)
        if (change != null) {
            val topic = change.groupValues.getOrNull(1)?.trim().orEmpty().trimEnd('.', '!', '?')
            if (topic.isEmpty()) {
                changingTopic = true
                addingTopic = false
                askAloud("Which topic should I switch to?")
            } else replaceTopics(topic)
            return true
        }

        val add = Regex("^(?:please )?(?:add|include)(?: a| another)? (?:topic|interest)(?: called)?(?:\\s+(.+))?$")
            .find(q)
        val addTail = Regex("^(?:please )?(?:add|include)\\s+(.+?)\\s+to (?:my )?(?:topics?|interests?)$")
            .find(q)
        if (add != null || addTail != null) {
            val topic = (add?.groupValues?.getOrNull(1) ?: addTail?.groupValues?.getOrNull(1))
                ?.trim()?.trimEnd('.', '!', '?').orEmpty()
            if (topic.isEmpty()) {
                addingTopic = true
                changingTopic = false
                askAloud("What topic would you like me to add?")
            } else addTopic(topic)
            return true
        }

        if (Regex("^(?:remove|delete) all (?:my )?(?:topics?|interests?)$").containsMatchIn(q)) {
            interests = emptyList()
            hud.setTopics(emptyList())
            iri.say("Cleared your topics. You can add one whenever you like.")
            return true
        }
        val remove = Regex("^(?:remove|delete) (?:the )?(?:topic|interest)\\s+(.+)$").find(q)
        if (remove != null) {
            val topic = remove.groupValues[1].trim().trimEnd('.', '!', '?')
            if (hud.intro.active) {
                hud.removeTopic(topic)
                interests = hud.selectedTopics()
            } else {
                interests = interests.filterNot { it.equals(topic, true) }
                hud.setTopics(interests)
            }
            iri.say("Removed $topic from your topics.")
            return true
        }
        return false
    }

    private fun addTopic(topic: String) {
        val name = topic.trim().replaceFirstChar { it.uppercase() }
        if (name.isBlank()) return
        if (hud.intro.active) {
            hud.addTopic(name)
        } else if (interests.none { it.equals(name, true) }) {
            interests = interests + name
        }
        iri.say("Added $name to your topics.")
    }

    private fun replaceTopics(topic: String) {
        val name = topic.trim().replaceFirstChar { it.uppercase() }
        if (name.isBlank()) return
        interests = listOf(name)
        hud.setTopics(interests)
        iri.say("Changed your topic to $name.")
    }

    private fun answer(topic: String, lead: String) {
        net.execute {
            if (destroyed) return@execute
            val online = Info.isOnline(this)
            val remote = if (online) Info.online(topic)?.second else null
            val reply = remote
                ?: Knowledge.facts[topic]?.text
                ?: store.search(topic).firstOrNull()?.let { spoken(it.body) }
                ?: if (!online) "I'm offline, but my vision is still working." else "I couldn't find that yet."
            if (!destroyed) runOnUiThread { if (!destroyed) iri.say(lead + reply) }
        }
    }

    /** Places saved cards on a curved wall about 1.5 m in front of the user. */
    private fun buildWall(camera: Camera): List<Spot> {
        val pose = camera.pose
        val back = pose.zAxis
        val heading = atan2(-back[0], back[2])
        val cards = store.search(wallQuery).take(MAX_WALL_CARDS)
        val columns = max((cards.size + 2) / 3, 1)
        return cards.mapIndexed { i, card ->
            val column = i / 3
            val row = i % 3
            val angle = heading + (column - (columns - 1) / 2f) * 0.22f + (row - 1) * 0.04f
            val radius = 1.5f + (i % 2) * 0.12f
            Spot(
                card,
                if (card.image.isEmpty()) null else BitmapFactory.decodeFile(card.image),
                pose.tx() + sin(angle) * radius,
                pose.ty() + (1 - row) * 0.34f + (column % 2) * 0.05f,
                pose.tz() - cos(angle) * radius
            )
        }
    }

    private fun projectWall(camera: Camera): List<Tile> {
        val spots = wall ?: buildWall(camera).also { wall = it }
        val both = viewProjection(camera)
        val proj = FloatArray(16)
        camera.getProjectionMatrix(proj, 0, 0.1f, 100f)
        return spots.mapNotNull { s ->
            val clip = FloatArray(4)
            GlMatrix.multiplyMV(clip, 0, both, 0, floatArrayOf(s.x, s.y, s.z, 1f), 0)
            if (clip[3] <= 0.1f) return@mapNotNull null
            Tile(
                s.card.id,
                (clip[0] / clip[3] + 1) / 2 * width,
                (1 - clip[1] / clip[3]) / 2 * height,
                0.26f * proj[0] * width / 2 / clip[3],
                s.card.name, s.card.body, s.picture
            )
        }
    }

    private fun close(id: Int) {
        val p = pins.firstOrNull { it.id == id } ?: return
        closed[p.name] = SystemClock.uptimeMillis()
        p.anchor.detach()
        pins.remove(p)
        hasPins = pins.isNotEmpty()
    }

    /** Picks the named card, then the UI-focused card, then the one nearest the viewport center. */
    private fun targetPin(command: String): Pin? {
        pins.firstOrNull { p ->
            Regex("\\b${Regex.escape(p.name.lowercase())}\\b").containsMatchIn(command)
        }?.let { return it }
        pins.firstOrNull { it.id == hud.focusedId }?.let { return it }
        return pins.minByOrNull { p ->
            p.lastCard?.let { hypot(it.x - width / 2f, it.y - height / 2f) } ?: Float.MAX_VALUE
        }
    }

    private fun clear() {
        pins.forEach { it.anchor.detach() }
        pins.clear(); closed.clear(); boxes = emptyList(); results = null; wall = null
        hasPins = false
        if (!worker.isShutdown) {
            worker.execute { gestures?.reset() }
        }
    }

    /** Where each pinned point appears on screen right now. */
    private fun project(camera: Camera): List<Card> {
        val both = viewProjection(camera)
        val proj = FloatArray(16)
        camera.getProjectionMatrix(proj, 0, 0.1f, 100f)
        val eye = camera.pose
        return pins.mapNotNull { p ->
            if (p.anchor.trackingState != TrackingState.TRACKING) return@mapNotNull null
            val a = p.anchor.pose
            val clip = FloatArray(4)
            GlMatrix.multiplyMV(clip, 0, both, 0, floatArrayOf(a.tx(), a.ty(), a.tz(), 1f), 0)
            if (clip[3] <= 0f) return@mapNotNull null   // behind the camera
            val dx = a.tx() - eye.tx()
            val dy = a.ty() - eye.ty()
            val dz = a.tz() - eye.tz()
            val metres = max(sqrt(dx * dx + dy * dy + dz * dz), 0.1f)
            val card = Card(
                p.id,
                (clip[0] / clip[3] + 1) / 2 * width,
                (1 - clip[1] / clip[3]) / 2 * height,
                metres, p.title, p.body,
                p.widthM * proj[0] * width / 2 / metres,
                p.heightM * proj[5] * height / 2 / metres,
                p.saved, p.picture, p.loading, p.obj, p.topic
            )
            p.lastCard = card
            card
        }
    }
}
