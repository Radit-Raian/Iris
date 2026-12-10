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
import android.speech.RecognizerIntent
import android.util.Log
import android.view.Gravity
<<<<<<< HEAD
import android.view.View
=======
>>>>>>> origin/main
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
<<<<<<< HEAD
        var obj = ""                      // what was tapped, e.g. "clock"
        @Volatile var topic = ""          // second keyword from the follow-up, e.g. "ticking"
        @Volatile var loading = true      // rainbow border until the explanation is ready
=======
>>>>>>> origin/main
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
    private lateinit var metrics: Metrics
    private val background = Background()
    @Volatile private var session: Session? = null
    private var installAsked = false
    private var running = false

    private lateinit var iri: Iri
    private val assistant = Assistant()
    private lateinit var store: CardStore
    @Volatile private var seen = listOf<String>()
    @Volatile private var cameraReadyAnnounced = false
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val voicePopup =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val said = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (said != null) heard(said)
        }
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
            if (ok) iri.listen() else hud.note("Iri needs the microphone permission.")
        }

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
<<<<<<< HEAD
    private class PendingPick(val box: Box, val screenX: Float, val screenY: Float)
    private var pickAt: PendingPick? = null
=======
    private var pickAt: Box? = null
>>>>>>> origin/main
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
<<<<<<< HEAD
        val face = IriView(this)
        face.visibility = View.INVISIBLE   // frame 1: nothing but the camera
=======
        root.fitsSystemWindows = true
        val face = IriView(this)
>>>>>>> origin/main
        val dp = resources.displayMetrics.density
        root.addView(
            face,
            FrameLayout.LayoutParams((92 * dp).toInt(), (92 * dp).toInt(), Gravity.BOTTOM or Gravity.END).apply {
                bottomMargin = (82 * dp).toInt()
            }
        )
        root.setBackgroundColor(Theme.ink)
<<<<<<< HEAD
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        hud.onChrome = { on -> face.visibility = if (on) View.VISIBLE else View.INVISIBLE }
        setContentView(root)
        store = CardStore(this)
        iri = Iri(this, face, { hud.note(it); hideNoteLater(maxOf(9000L, it.length * 70L + 5000L)) }, { heard(it) }) {
=======
        window.statusBarColor = Theme.ink
        window.navigationBarColor = Theme.ink
        setContentView(root)
        store = CardStore(this)
        iri = Iri(this, face, { hud.note(it); hideNoteLater() }, { heard(it) }) {
>>>>>>> origin/main
            try {
                voicePopup.launch(
                    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                )
            } catch (e: Exception) {
                hud.note("No voice input found. Install or update the Google app.")
            }
        }
        face.setOnClickListener {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                iri.listen()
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
<<<<<<< HEAD
        hud.onPick = { box, x, y -> glView.queueEvent { pickAt = PendingPick(box, x, y) } }
        hud.onTopics = { list -> interests = list; suggest() }
        hud.onAddTopic = { addingTopic = true; askAloud("What else are you curious about?") }
=======
        hud.onPick = { box -> glView.queueEvent { pickAt = box } }
>>>>>>> origin/main
        hud.onClose = { id -> glView.queueEvent { close(id) } }

        registerConnectivityMonitor()

        if (savedInstanceState == null) {
            val hello = Welcome.greeting(store.all().size)
            iri.say(hello)
            Welcome.show(this, root, hello) {
                cameraReadyAnnounced = true
                iri.say(assistant.cameraOpened(Info.isOnline(this)))
                hideNoteLater()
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
<<<<<<< HEAD
                // Door and wall cards need ARCore to track vertical surfaces in the room.
                config.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
=======
>>>>>>> origin/main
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

    override fun onPause() {
        super.onPause()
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
<<<<<<< HEAD
                    closed.remove(it.box.name)
                    pin(frame, it.box, it.screenX, it.screenY)
=======
                    closed.remove(it.name)
                    pin(frame, it)
>>>>>>> origin/main
                }
                pickAt = null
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
<<<<<<< HEAD
                if (existing != null) refit(frame, existing, box)
                // Cards are only made when the user touches an object (see pickAt).
=======
                if (existing != null) {
                    refit(frame, existing, box)
                } else if (!box.inferred && !handSeen && box.name != "person" && box.score >= 0.42f) {
                    pin(frame, box)
                }
>>>>>>> origin/main
            }
        }

        // Personalized context-aware detection prompt for the primary new object
        if (cameraReadyAnnounced && !handSeen) {
            val primary = boxes.filter { !it.inferred && it.name != "person" && it.score >= 0.42f }
                .maxByOrNull { it.score }
            if (primary != null) {
                val now = SystemClock.uptimeMillis()
                val inExplore = mode == Mode.EXPLORE
                assistant.onObjectDetected(primary.name, now, inExplore)?.let { (msg, speak) ->
                    runOnUiThread {
                        if (!iri.isBusy) {
                            if (speak) iri.say(msg) else iri.noteQuietly(msg)
                            hideNoteLater()
                        }
                    }
                }
            }
        }
    }

<<<<<<< HEAD
    private fun pin(frame: Frame, box: Box, screenX: Float, screenY: Float) {
=======
    private fun pin(frame: Frame, box: Box) {
>>>>>>> origin/main
        if (destroyed || box.inferred) return
        val now = SystemClock.uptimeMillis()
        if (pins.any { it.name == box.name }) return
        // After dismissing a card, wait before showing the same object again automatically
        if (mode == Mode.EXPLORE && now - (closed[box.name] ?: -20000L) < 15000) return
<<<<<<< HEAD
        // Resolve the user's actual tap in this frame, then keep the resulting ARCore anchor
        // in world space for the lifetime of the card.
        val hit = frame.hitTest(screenX, screenY).firstOrNull() ?: return
        if (pins.size >= MAX_PINNED_CARDS) pins.removeAt(0).anchor.detach()
        val p = Pin(nextId++, box.name, hit.createAnchor())
        val body = Info.offline(box.name).second
        p.obj = box.name
        p.topic = Interests.topicFor(interests, box.name)   // e.g. clock -> Space, if you picked Space
=======
        val hit = frame.hitTest(box.rect.centerX(), box.rect.centerY()).firstOrNull() ?: return
        if (pins.size >= MAX_PINNED_CARDS) pins.removeAt(0).anchor.detach()
        val p = Pin(nextId++, box.name, hit.createAnchor())
        val body = Info.offline(box.name).second
>>>>>>> origin/main
        p.title = box.name.uppercase()
        p.body = "$body\n$title"
        measure(frame.camera, p, box.rect, hit.distance)
        p.picture = box.picture
        pins.add(p)
<<<<<<< HEAD
        val started = SystemClock.uptimeMillis()
=======
>>>>>>> origin/main
        net.execute {
            if (destroyed) return@execute
            val online = if (Info.isOnline(this)) Info.online(box.name) else null
            if (destroyed) return@execute
<<<<<<< HEAD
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
=======
            if (online != null && !destroyed) {
                p.body = "${online.second}\n${online.first}"
            } else if (!Info.isOnline(this)) {
                assistant.connectivityUpdate(false)?.let { msg ->
                    if (!destroyed) runOnUiThread { if (!destroyed) { iri.say(msg); hideNoteLater() } }
                }
            }
>>>>>>> origin/main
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

<<<<<<< HEAD
    /** Refreshes the original size estimate without ever moving the world anchor. */
    private fun refit(frame: Frame, p: Pin, box: Box) {
        val hit = frame.hitTest(box.rect.centerX(), box.rect.centerY()).firstOrNull() ?: return
=======
    /** Corrects a card using the newest detection of the same object. */
    private fun refit(frame: Frame, p: Pin, box: Box) {
        val hit = frame.hitTest(box.rect.centerX(), box.rect.centerY()).firstOrNull() ?: return
        val old = p.anchor.pose
        val next = hit.hitPose
        val dx = old.tx() - next.tx()
        val dy = old.ty() - next.ty()
        val dz = old.tz() - next.tz()
        val movement = sqrt(dx * dx + dy * dy + dz * dz)
        if (p.anchor.trackingState != TrackingState.TRACKING || movement > 0.22f) {
            p.anchor.detach()
            p.anchor = hit.createAnchor()
        }
>>>>>>> origin/main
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

<<<<<<< HEAD
    private fun hideNoteLater(ms: Long = 9000) {
        hud.removeCallbacks(hideNote)
        hud.postDelayed(hideNote, ms)
=======
    private fun hideNoteLater() {
        hud.removeCallbacks(hideNote)
        hud.postDelayed(hideNote, 9000)
>>>>>>> origin/main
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
        val q = said.lowercase().trim().removePrefix("hey ").removePrefix("iri").trim()
<<<<<<< HEAD
        if (addingTopic) {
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
        val waitingOn = followUp
        if (waitingOn != null) {
            val done = Regex("\\b(no|nothing|nope|stop|that's all|that is all|done|enough|cancel)\\b")
            followUp = null
            if (done.containsMatchIn(q)) { iri.say("Okay. Touch anything else you'd like to explore."); return }
            if (pins.contains(waitingOn) && !Regex("\\b(save|remember|close|clear|dismiss|explore|vision|text|my cards?)\\b").containsMatchIn(q)) {
                followUpCard(waitingOn, q); return
            }
        }
=======
>>>>>>> origin/main
        if (guide.handle(q)) return
        // Whole words only, so "bread" does not trigger "read"
        fun has(vararg w: String) = w.any { Regex("\\b${it}s?\\b").containsMatchIn(q) }
        when {
            has("yes", "sure", "okay", "tell me more", "how does it work", "explain it", "explore it") &&
                assistant.lastSpotted != null -> {
                val topic = assistant.lastSpotted!!
                answer(topic, "")
            }
            has("save", "remember") -> glView.queueEvent {
                val p = pins.lastOrNull()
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
            has("explore") -> hud.switchTo(Mode.EXPLORE).also {
                iri.say(assistant.onModeChanged(Mode.EXPLORE, store.all().size))
            }
            has("text", "read text", "read this") -> hud.switchTo(Mode.TEXT).also {
                iri.say(assistant.onModeChanged(Mode.TEXT, store.all().size))
            }
            has("vision") -> hud.switchTo(Mode.VISION).also {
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
<<<<<<< HEAD
                p.saved, p.picture, p.loading, p.obj, p.topic
=======
                p.saved
>>>>>>> origin/main
            )
            p.lastCard = card
            card
        }
    }
}
