package com.iris.app

import android.Manifest
import android.app.AlertDialog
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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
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
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.concurrent.Executors
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.atan2
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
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
    private lateinit var root: FrameLayout
    private lateinit var metrics: Metrics
    private val background = Background()
    @Volatile private var session: Session? = null
    private var installAsked = false
    private var running = false

    private lateinit var iri: Iri
    private lateinit var aiClient: AiClient
    private val conversation = IriConversation()
    private val assistant = Assistant()
    private lateinit var store: CardStore
    private lateinit var memory: InteractionMemory
    @Volatile private var seen = listOf<String>()
    @Volatile private var lastSceneObserveMs = 0L
    @Volatile private var cameraReadyAnnounced = false
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private lateinit var guide: Guide
    @Volatile private var explorePromptActive = false
    @Volatile private var nearbyExploreActive = false
    @Volatile private var tabBeforeOverlay: NavTab? = NavTab.HOME
    @Volatile private var pendingPlaceSuggestion: String? = null
    private class ExploreMapPlacement(
        val centerX: Float, val centerY: Float, val centerZ: Float,
        val rightX: Float, val rightZ: Float, val forwardX: Float, val forwardZ: Float
    )
    private var explorePromptAnchor: Anchor? = null
    private val exploreMapAnchors = mutableListOf<Anchor>()
    private var exploreMapPlacement: ExploreMapPlacement? = null
    @Volatile private var exploreMapBitmap: Bitmap? = null
    @Volatile private var exploreMapRadiusMeters: Int = 1000
    @Volatile private var exploreMapRequestId: Int = 0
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
    private val placePhotoLoader = Executors.newFixedThreadPool(3)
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
    @Volatile private var memoriesActive = false
    @Volatile private var memoryCards: List<Saved> = emptyList()
    @Volatile private var memoryAnchorCards: List<Saved> = emptyList()
    private var memoryOriginPose: Pose? = null // GL thread only
    private var memorySlots: List<MemorySlot> = emptyList() // GL thread only
    private val memoryWorldPositions = mutableMapOf<Long, FloatArray>() // GL thread only
    private val memoryWorldWidths = mutableMapOf<Long, Float>() // GL thread only
    private class PlaceAnchor(val id: Int, val place: NearbyPlace, val anchor: Anchor) {
        @Volatile var picture: Bitmap? = null
        @Volatile var loading = false
        @Volatile var saved = false
    }
    private val placeAnchors = mutableListOf<PlaceAnchor>() // GL thread only
    @Volatile private var pendingNearbySearch: NearbySearchResult? = null
    @Volatile private var wallQuery = ""
    private var nextId = 0
    private var nextPlaceCardId = -100_000
    private var nearbySearchId = 0 // GL thread only
    private var nearbySearchLabel = "" // GL thread only
    @Volatile private var selectedPlaceCardId: Int? = null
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
        root = FrameLayout(this)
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
        conversation.seed(memory.recentConversationTurns())
        val sessionSnapshot = memory.touchSession()
        AppCheckRuntime.initialize(this)
        aiClient = AiClient(this)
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
        guide = Guide(
            activity = this,
            say = { iri.say(it) },
            withLocation = { action ->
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
            },
            onPlacesFound = { result -> installNearbyPlaces(result) },
            // Keep the anchored globe visible until the anchored map arrives, so they cross-fade in place.
            onPlacesSearchStarted = { startNearbyExplore() },
            onExplorePrompt = { startNearbyExplore(showPrompt = true) },
            onExplorePromptDismissed = {
                nearbyExploreActive = false
                exploreMapRequestId++
                exploreMapBitmap = null
                if (::glView.isInitialized && !destroyed) glView.queueEvent {
                    exploreMapPlacement = null
                    placeAnchors.forEach { it.anchor.detach() }
                    placeAnchors.clear()
                    nearbySearchId++
                    nearbySearchLabel = ""
                }
                if (::hud.isInitialized) {
                    hud.setExploreMode(false)
                    hud.clearNearby()
                    if (hud.navTab == NavTab.EXPLORE) hud.setNavTab(NavTab.HOME)
                }
                dismissExploreGlobe()
            }
        )
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (Library.onBackPressed()) return
                if (::hud.isInitialized && hud.closeNearbyCarousel()) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })

        hud.onSave = { id -> glView.queueEvent { toggleSaved(id) } }
        hud.onSpeak = { c -> iri.say(spoken(c.body)) }
        hud.onLibrary = { openMemories() }
        hud.onNavigate = { tab -> navigate(tab) }
        hud.onMarkerTap = { id -> glView.queueEvent { openMarker(markers.firstOrNull { it.id == id }) } }
        hud.onLocationSelect = { marker ->
            marker.id.substringBefore(':').toIntOrNull()?.let { id ->
                glView.queueEvent { selectedPlaceCardId = id }
                hud.focusNearbyCard(id, openCarousel = true)
            }
            iri.say("${marker.name} is about ${marker.distance} away.")
        }
        hud.onRead = { iri.say(it) }
        hud.onReadText = { iri.say(readText(it)) }
        hud.onTileUnsave = { tile ->
            storage.execute {
                val savedCard = store.all().firstOrNull { it.id == tile.id }
                val removed = savedCard != null && store.delete(savedCard)
                if (!destroyed) runOnUiThread {
                    if (removed) hud.removeTile(tile.id)
                    iri.say(if (removed) "Removed ${tile.name} from Memories." else "I couldn't remove that card. Please try again.")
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
            if (m != Mode.VISION) {
                stopDiscover()
                nearbyExploreActive = false
                if (::hud.isInitialized) {
                    hud.setExploreMode(false)
                    hud.clearNearby()
                    if (hud.navTab == NavTab.DISCOVER || hud.navTab == NavTab.EXPLORE) hud.setNavTab(NavTab.HOME)
                }
            }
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
            val cal = Calendar.getInstance()
            val presence = CompanionBrain.PresenceContext(
                nowMs = System.currentTimeMillis(),
                lastSessionMs = sessionSnapshot.lastSessionMs,
                opensToday = sessionSnapshot.opensToday,
                hour = cal.get(Calendar.HOUR_OF_DAY),
                activeProject = memory.activeProject(),
                unfinishedGoal = memory.unfinishedGoal(),
                savedCount = store.all().size,
                mode = memory.companionMode
            )
            val presenceLine = CompanionBrain.presenceGreeting(presence)
            val displayHello = presenceLine ?: Welcome.greeting(store.all().size)
            if (presenceLine != null) iri.say(presenceLine)
            Welcome.show(this, root, displayHello) {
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

    private fun clearExploreState() {
        if (::guide.isInitialized) guide.clearPendingPrompt()
        nearbyExploreActive = false
        explorePromptActive = false
        exploreMapRequestId++
        exploreMapBitmap = null
        if (::glView.isInitialized && !destroyed) glView.queueEvent {
            exploreMapPlacement = null
            explorePromptAnchor?.detach()
            explorePromptAnchor = null
            placeAnchors.forEach { it.anchor.detach() }
            placeAnchors.clear()
            exploreMapAnchors.forEach { it.detach() }
            exploreMapAnchors.clear()
            nearbySearchId++
            nearbySearchLabel = ""
        }
        hud.setExploreMode(false)
        hud.clearNearby()
        hud.setExploreMap(null, null)
        hud.setExploreGlobe(false)
    }

    private fun navigate(tab: NavTab) {
        if (tab != NavTab.SETTINGS && tab != NavTab.MEMORIES) {
            tabBeforeOverlay = tab
        } else if (hud.navTab != NavTab.SETTINGS && hud.navTab != NavTab.MEMORIES) {
            tabBeforeOverlay = hud.navTab
        }
        if (tab != NavTab.SETTINGS && hud.intro.active) {
            hud.intro.dismissImmediate()
            interests = hud.selectedTopics()
            cameraReadyAnnounced = true
        }
        hud.setNavTab(tab)
        if (tab != NavTab.DISCOVER) stopDiscover()
        if (tab != NavTab.MEMORIES && Library.isOpen) Library.dismiss()
        when (tab) {
            NavTab.HOME -> {
                clearExploreState()
                hud.switchTo(Mode.VISION)
            }
            NavTab.EXPLORE -> {
                hud.setExploreMode(true)
                guide.beginExplorePrompt()
            }
            NavTab.MEMORIES -> openMemories()
            NavTab.DISCOVER -> {
                clearExploreState()
                hud.switchTo(Mode.VISION)
                startDiscover()
            }
            NavTab.SETTINGS -> {
                val restoreTab = if (nearbyExploreActive) NavTab.EXPLORE else (tabBeforeOverlay ?: NavTab.HOME)
                SettingsPanel.show(
                    this, aiClient, memory,
                    onVoice = {
                        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            iri.startVoiceControl()
                        } else askMic.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onModeSelected = { selectedMode ->
                        if (selectedMode == CompanionBrain.CompanionMode.QUIET) {
                            iri.stopVoiceControl()
                            iri.noteQuietly(CompanionBrain.modeDescription(selectedMode))
                        } else {
                            iri.noteQuietly(CompanionBrain.modeDescription(selectedMode))
                        }
                        hideNoteLater()
                    },
                    onClearMemory = {
                        memory.clear()
                        iri.say("I cleared your saved personal details and recent question list.")
                    },
                    onDismiss = {
                        if (::hud.isInitialized && hud.navTab == NavTab.SETTINGS) {
                            hud.setNavTab(restoreTab)
                        }
                    }
                )
            }
        }
    }

    private fun dismissExploreGlobe() {
        explorePromptActive = false
        if (::glView.isInitialized && !destroyed) {
            glView.queueEvent {
                explorePromptAnchor?.detach()
                explorePromptAnchor = null
            }
        }
        if (::hud.isInitialized) runOnUiThread { hud.setExploreGlobe(false) }
    }

    private fun openMemories(query: String = "", revealCarousel: Boolean = query.isNotBlank()) {
        stopDiscover()
        if (::hud.isInitialized && hud.navTab != NavTab.MEMORIES && hud.navTab != NavTab.SETTINGS) {
            tabBeforeOverlay = hud.navTab
        }
        hud.setNavTab(NavTab.MEMORIES)
        hud.memoriesMode = true
        if (::face.isInitialized) face.visibility = View.VISIBLE
        memoriesActive = true
        if (query.isBlank() && Library.isOpen && Library.isCarouselOpen) {
            Library.closeCarousel()
        }
        if (::glView.isInitialized && !destroyed && !Library.isOpen) glView.queueEvent {
            memoryOriginPose = null
            memorySlots = emptyList()
            memoryWorldPositions.clear()
            memoryWorldWidths.clear()
        }
        Library.show(
            activity = this,
            container = root,
            insertBeforeView = hud,
            store = store,
            query = query,
            showCarousel = revealCarousel,
            onClose = {
                memoriesActive = false
                memoryAnchorCards = emptyList()
                memoryCards = emptyList()
                if (::hud.isInitialized) {
                    hud.memoriesMode = false
                    if (hud.navTab == NavTab.MEMORIES) {
                        hud.setNavTab(if (nearbyExploreActive) NavTab.EXPLORE else (tabBeforeOverlay ?: NavTab.HOME))
                    }
                }
                if (::glView.isInitialized && !destroyed) glView.queueEvent {
                    memoryOriginPose = null
                    memorySlots = emptyList()
                    memoryWorldPositions.clear()
                    memoryWorldWidths.clear()
                }
            },
            onSpeak = { card ->
                iri.say("${card.name}. ${MemorySamples.captionFor(card)}")
            },
            onShare = { card ->
                hud.onShare("${card.name}: ${MemorySamples.captionFor(card)}")
            },
            onCardsChanged = { all, carousel, effectiveQuery, openedCarousel, announce ->
                memoryCards = carousel
                memoryAnchorCards = all
                if (::glView.isInitialized && !destroyed) glView.queueEvent {
                    val validIds = all.mapTo(HashSet()) { it.id }
                    memoryWorldPositions.keys.retainAll(validIds)
                    memoryWorldWidths.keys.retainAll(validIds)
                }
                if (announce && effectiveQuery.isNotBlank()) {
                    val msg = when {
                        openedCarousel && carousel.size == 1 ->
                            "Here is your ${carousel.first().name} memory."
                        openedCarousel ->
                            "Showing ${carousel.size} memories for $effectiveQuery. Swipe left or right to browse."
                        else ->
                            "I couldn't find memories matching $effectiveQuery, so I opened all your Memories in 3D space."
                    }
                    iri.say(msg)
                }
            }
        )
    }

    private fun updateMemoryAnchors(frame: Frame) {
        if (!memoriesActive) {
            memoryOriginPose = null
            memorySlots = emptyList()
            memoryWorldPositions.clear()
            memoryWorldWidths.clear()
            return
        }
        val current = memoryAnchorCards
        if (current.isEmpty()) return
        if (memoryOriginPose == null) {
            val camPose = frame.camera.pose
            val zAxis = camPose.zAxis
            var fx = -zAxis[0]
            var fz = -zAxis[2]
            val len = hypot(fx, fz)
            if (len < 0.1f) {
                val yAxis = camPose.yAxis
                fx = -yAxis[0]; fz = -yAxis[2]
            }
            val yaw = if (hypot(fx, fz) >= 0.05f) atan2(-fx, -fz) else 0f
            val half = yaw * 0.5f
            memoryOriginPose = Pose(
                floatArrayOf(camPose.tx(), camPose.ty(), camPose.tz()),
                floatArrayOf(0f, sin(half), 0f, cos(half))
            )
        }
        val origin = memoryOriginPose ?: return
        val needsRebuild = memorySlots.size != current.size ||
            current.any { it.id !in memoryWorldPositions }
        if (needsRebuild) {
            memorySlots = MemoryLayout.build(current)
            memoryWorldPositions.clear()
            memoryWorldWidths.clear()
            for (slot in memorySlots) {
                memoryWorldPositions[slot.card.id] = origin.transformPoint(floatArrayOf(slot.lx, slot.ly, slot.lz))
                memoryWorldWidths[slot.card.id] = slot.widthM
            }
        }
    }

    private fun installNearbyPlaces(result: NearbySearchResult) {
        exploreMapBitmap = null
        exploreMapRadiusMeters = result.radiusMeters.coerceAtLeast(100)
        glView.queueEvent { pendingNearbySearch = result }
    }

    private fun startNearbyExplore(showPrompt: Boolean = false) {
        stopDiscover()
        if (Library.isOpen) Library.dismiss()
        if (::hud.isInitialized) {
            if (hud.intro.active) {
                hud.intro.dismissImmediate()
                interests = hud.selectedTopics()
                cameraReadyAnnounced = true
            }
            hud.setNavTab(NavTab.EXPLORE)
            hud.setExploreMode(true)
        }
        nearbyExploreActive = true
        exploreMapRequestId++
        if (mode != Mode.VISION) hud.switchTo(Mode.VISION)
        if (::glView.isInitialized && !destroyed) glView.queueEvent {
            if (showPrompt) {
                exploreMapPlacement = null
            } else if (exploreMapAnchors.size == 4 && exploreMapAnchors.all { it.trackingState == TrackingState.TRACKING }) {
                val c = exploreMapAnchors.map { it.pose }
                val rx = c[1].tx() - c[0].tx()
                val rz = c[1].tz() - c[0].tz()
                val fx = c[0].tx() - c[3].tx()
                val fz = c[0].tz() - c[3].tz()
                val rl = hypot(rx, rz)
                val fl = hypot(fx, fz)
                if (rl > 0.01f && fl > 0.01f) {
                    exploreMapPlacement = ExploreMapPlacement(
                        c.sumOf { it.tx().toDouble() }.toFloat() / 4f,
                        c.sumOf { it.ty().toDouble() }.toFloat() / 4f,
                        c.sumOf { it.tz().toDouble() }.toFloat() / 4f,
                        rx / rl, rz / rl, fx / fl, fz / fl
                    )
                }
            }
            placeAnchors.forEach { it.anchor.detach() }
            placeAnchors.clear()
            nearbySearchId++
            nearbySearchLabel = ""
            exploreMapAnchors.forEach { it.detach() }
            exploreMapAnchors.clear()
            exploreMapBitmap = null
            selectedPlaceCardId = null
            if (showPrompt) explorePromptActive = true
        }
    }

    /** Put the Explore prompt in the live AR view at a fixed world point in front of the user. */
    private fun createExplorePromptAnchor(frame: Frame) {
        val camera = frame.camera
        if (!explorePromptActive || camera.trackingState != TrackingState.TRACKING) return
        val planeHit = frame.hitTest(width * 0.5f, height * 0.5f).firstOrNull { hit ->
            val plane = hit.trackable as? Plane
            plane?.trackingState == TrackingState.TRACKING &&
                plane.type == Plane.Type.HORIZONTAL_UPWARD_FACING && plane.isPoseInPolygon(hit.hitPose)
        }
        explorePromptAnchor = try {
            planeHit?.createAnchor() ?: run {
                val p = camera.pose.transformPoint(floatArrayOf(0f, 0f, -1.5f))
                session?.createAnchor(Pose.makeTranslation(p[0], p[1], p[2]))
            }
        } catch (e: Exception) {
            Log.w("IRIS", "Couldn't anchor Explore prompt", e)
            null
        }
    }

    private fun projectAnchor(camera: Camera, anchor: Anchor): Pair<Float, Float>? {
        if (anchor.trackingState != TrackingState.TRACKING) return null
        val clip = FloatArray(4)
        val pose = anchor.pose
        GlMatrix.multiplyMV(clip, 0, viewProjection(camera), 0,
            floatArrayOf(pose.tx(), pose.ty(), pose.tz(), 1f), 0)
        if (clip[3] <= 0.05f) return null
        val x = (clip[0] / clip[3] + 1f) * 0.5f * width
        val y = (1f - clip[1] / clip[3]) * 0.5f * height
        return if (x.isFinite() && y.isFinite()) x to y else null
    }

    /** Project every spatially static 3D memory card that lies in the extended camera frustum. */
    private fun projectMemoryAnchors(camera: Camera): Map<Long, MemoryProjection> {
        if (memoryWorldPositions.isEmpty()) return emptyMap()
        val viewProjection = viewProjection(camera)
        val projection = FloatArray(16)
        camera.getProjectionMatrix(projection, 0, 0.1f, 100f)
        val eye = camera.pose
        val eyeInv = eye.inverse()
        val visible = LinkedHashMap<Long, MemoryProjection>(memoryWorldPositions.size)
        val clip = FloatArray(4)
        val pt = FloatArray(4)
        for ((id, world) in memoryWorldPositions) {
            pt[0] = world[0]; pt[1] = world[1]; pt[2] = world[2]; pt[3] = 1f
            GlMatrix.multiplyMV(clip, 0, viewProjection, 0, pt, 0)
            val cw = clip[3]
            if (cw <= 0.1f || abs(clip[0]) > cw * 1.45f || abs(clip[1]) > cw * 1.45f ||
                clip[2] < -cw || clip[2] > cw) continue
            val cameraLocal = eyeInv.transformPoint(world)
            val depth = (-cameraLocal[2]).coerceAtLeast(0.35f)
            val x = (clip[0] / cw + 1f) * 0.5f * width
            val y = (1f - clip[1] / cw) * 0.5f * height
            val physicalWidth = memoryWorldWidths[id] ?: 0.78f
            val tileWidth = physicalWidth * projection[0] * width / 2f / depth
            if (!x.isFinite() || !y.isFinite() || !tileWidth.isFinite() || tileWidth <= 0f) continue
            visible[id] = MemoryProjection(x, y, tileWidth, depth)
        }
        return visible
    }

    /** Corners of the map surface, in TL, TR, BR, BL order, projected from four world anchors. */
    private fun projectExploreMap(camera: Camera): FloatArray? {
        if (exploreMapAnchors.size != 4 || exploreMapAnchors.any { it.trackingState != TrackingState.TRACKING }) return null
        val points = exploreMapAnchors.map { projectAnchor(camera, it) ?: return null }
        return FloatArray(8).also { out -> points.forEachIndexed { i, p -> out[i * 2] = p.first; out[i * 2 + 1] = p.second } }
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
        if (memory.companionMode == CompanionBrain.CompanionMode.QUIET) {
            iri.noteQuietly("Quiet mode is active. Tap me anytime you want to talk.")
            hideNoteLater()
        } else {
            iri.sayAndListen(launchIntroText)
        }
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
        Library.dismiss()
        guide.close()
        explorePromptActive = false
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
        placePhotoLoader.shutdown()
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
            if (tracking) updateMemoryAnchors(frame)
            if (tracking && explorePromptActive &&
                (explorePromptAnchor == null || explorePromptAnchor?.trackingState != TrackingState.TRACKING)) {
                explorePromptAnchor?.detach()
                explorePromptAnchor = null
                createExplorePromptAnchor(frame)
            }
            if (tracking) pendingNearbySearch?.let { result ->
                pendingNearbySearch = null
                placeNearbyAnchors(frame, result)
            }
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
            val cards = if (tracking && !nearbyExploreActive) project(camera) else emptyList()
            val nearbyCards = if (nearbyExploreActive) buildNearbyCards() else emptyList()
            val searchId = nearbySearchId
            val searchLabel = nearbySearchLabel
            val info = if (tracking) metrics.summary else "Move the phone slowly to start AR"
            val shown = boxes
            seen = shown.map { it.name }.distinct()
            val mapPins = if (tracking && nearbyExploreActive) projectNearbyPlaces(camera) else emptyList()
            val markerViews = if (tracking && discovering && !nearbyExploreActive) projectMarkers(camera) else emptyList()
            val mapCorners = if (tracking && nearbyExploreActive) projectExploreMap(camera) else null
            val globe = if (tracking && explorePromptActive && nearbyExploreActive) explorePromptAnchor?.let { projectAnchor(camera, it) } else null
            val memoryPositions = if (tracking && memoriesActive) projectMemoryAnchors(camera) else emptyMap()
            if (!destroyed) runOnUiThread {
                if (!destroyed) {
                    Library.updateSpatialPositions(memoryPositions)
                    hud.setExploreMap(exploreMapBitmap, mapCorners, exploreMapRadiusMeters)
                    hud.setExploreGlobe(globe != null, globe?.first ?: 0f, globe?.second ?: 0f)
                    hud.setMarkers(markerViews)
                    hud.update(shown, cards, info, tiles, mapPins, nearbyCards, searchId, searchLabel)
                }
            }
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
        if (discovering && tracking && boxTime < scanUntil) collectMarkers(frame)

        if (mode == Mode.EXPLORE && tracking) {
            boxes.forEach { box ->
                val existing = pins.firstOrNull { it.name == box.name }
                if (existing != null) refit(frame, existing, box)
                // Cards are only made when the user touches an object (see pickAt).
            }
        }

        // Keep the assistant's current visual context and gently trigger non-intrusive Iri Moments.
        if (cameraReadyAnnounced && !handSeen && !discovering && !memoriesActive) {
            val confident = boxes.filter { !it.inferred && it.name != "person" && it.score >= 0.42f }
            val primary = confident.maxByOrNull { it.score }
            if (primary != null) {
                assistant.onObjectDetected(primary.name, SystemClock.uptimeMillis(), mode == Mode.EXPLORE)
            }
            val nowMs = System.currentTimeMillis()
            val visibleNames = confident.map { it.name }.distinct()
            if (visibleNames.isNotEmpty() && nowMs - lastSceneObserveMs >= 3000L) {
                lastSceneObserveMs = nowMs
                storage.execute {
                    if (!destroyed) memory.observeScene(visibleNames, nowMs)
                }
            }
            if (visibleNames.isNotEmpty() && !iri.isBusy && pins.isEmpty() && !nearbyExploreActive) {
                val lookingFor = memory.getLookingFor()
                val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                val moment = CompanionBrain.maybeIriMoment(
                    mode = memory.companionMode,
                    proactiveEnabled = memory.proactiveEnabled,
                    quietHoursEnabled = memory.quietHoursEnabled,
                    hour = hour,
                    cameraActive = running && tracking,
                    isBusy = iri.isBusy,
                    visibleObjects = visibleNames,
                    lookingFor = lookingFor,
                    nowMs = SystemClock.uptimeMillis()
                )
                if (moment != null) {
                    if (lookingFor != null && visibleNames.any { it.contains(lookingFor, true) || lookingFor.contains(it, true) }) {
                        memory.setLookingFor(null)
                    }
                    runOnUiThread {
                        if (!destroyed && !iri.isBusy) {
                            iri.say(moment)
                            hideNoteLater()
                        }
                    }
                }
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
        p.saved = store.all().any { it.name.equals(box.name, true) }
        val body = Info.offline(box.name).second
        p.obj = box.name
        p.topic = Interests.topicFor(interests, box.name)   // e.g. clock -> Space, if you picked Space
        p.title = box.name.uppercase()
        p.body = "$body\n$title"
        measure(frame.camera, p, box.rect, hit?.distance ?: 1.5f)
        p.picture = box.picture
        pins.add(p)
        launchCard(p, box.name, body) {
            followUp = p
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                askMic.launch(Manifest.permission.RECORD_AUDIO)
            } else iri.ask("What else would you like to know about the ${box.name}?")
        }
    }

    /** Fetches the explanation for a pinned card; [onReady] runs on the UI thread once it is shown. */
    private fun launchCard(p: Pin, name: String, body: String, onReady: () -> Unit) {
        val started = SystemClock.uptimeMillis()
        net.execute {
            if (destroyed) return@execute
            val hasNetwork = Info.isOnline(this)
            val prompt = "Explain ${name} briefly and clearly${p.topic.takeIf { it.isNotBlank() }?.let { " with a connection to $it" } ?: ""}."
            val messages = conversation.begin(prompt)
            val generated = if (hasNetwork) aiClient.reply(
                "object_explanation", messages, assistantContext()
            ) else null
            val online = if (hasNetwork && generated == null) Info.search(name) ?: Info.online(name) else null
            if (destroyed) return@execute
            if (generated != null) {
                p.body = generated.text
                learnReply(name, generated)
                conversation.finish(generated.text)
                memory.saveConversationTurn("user", prompt)
                memory.saveConversationTurn("assistant", generated.text)
            } else if (online != null) {
                p.body = "${online.second}\n${online.first}"
                conversation.finish(online.second)
                memory.saveConversationTurn("user", prompt)
                memory.saveConversationTurn("assistant", online.second)
            } else {
                val learned = memory.recallLearned(name)
                if (learned != null) p.body = learned
                if (!hasNetwork) {
                    assistant.connectivityUpdate(false)?.let { msg ->
                        if (!destroyed) runOnUiThread { if (!destroyed) { iri.noteQuietly(msg); hideNoteLater() } }
                    }
                }
                conversation.finish(learned ?: body)
                memory.saveConversationTurn("user", prompt)
                memory.saveConversationTurn("assistant", learned ?: body)
            }
            val wait = 1200L - (SystemClock.uptimeMillis() - started)
            if (wait > 0) Thread.sleep(wait)
            p.loading = false
            if (!destroyed) runOnUiThread { if (!destroyed) onReady() }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Discover: Iri announces, the ping spreads, nearby things get markers one after another, the most
    // important one opens first, and sliding a card away brings up the next while Iri tells its story.
    // ---------------------------------------------------------------------------------------------

    private class Marker(val id: Int, val pin: Pin, val importance: Float, val bornMs: Long, val halfH: Float)

    private val markers = java.util.concurrent.CopyOnWriteArrayList<Marker>()
    private val discoverHandler = Handler(Looper.getMainLooper())
    @Volatile private var discovering = false
    @Volatile private var scanUntil = 0L
    @Volatile private var discoverOpened = 0
    private var nextMarkerId = 1

    private fun startDiscover() {
        stopDiscover()
        nearbyExploreActive = false
        explorePromptActive = false
        exploreMapRequestId++
        exploreMapBitmap = null
        if (::hud.isInitialized) {
            hud.setExploreMode(false)
            hud.clearNearby()
            hud.setExploreMap(null, null)
            hud.setExploreGlobe(false)
            hud.setNavTab(NavTab.DISCOVER)
        }
        discovering = true
        discoverOpened = 0
        iri.say("There are a few things around you worth a look. Hold steady while I send out a ping.")
        waitForIri(1200) {
            hud.startPing()
            scanUntil = SystemClock.uptimeMillis() + 2600
            discoverHandler.postDelayed({
                if (!discovering) return@postDelayed
                if (markers.isEmpty()) {
                    discovering = false
                    iri.say("I can't spot anything worth opening here yet. Move the camera slowly and tap Discover again.")
                } else openNextMarker()
            }, 3300)
        }
    }

    private fun stopDiscover() {
        discovering = false
        scanUntil = 0L
        discoverHandler.removeCallbacksAndMessages(null)
        if (::hud.isInitialized) hud.stopPing()
        if (::glView.isInitialized) glView.queueEvent {
            markers.forEach { it.pin.anchor.detach() }
            markers.clear()
        }
    }

    /** Waits until Iri has finished speaking (at least [minMs], at most nine seconds), then runs [then]. */
    private fun waitForIri(minMs: Long, then: () -> Unit) {
        val t0 = SystemClock.uptimeMillis()
        val check = object : Runnable {
            override fun run() {
                if (!discovering || destroyed) return
                val waited = SystemClock.uptimeMillis() - t0
                if ((!iri.isBusy && waited >= minMs) || waited > 9000) then()
                else discoverHandler.postDelayed(this, 250)
            }
        }
        discoverHandler.postDelayed(check, 400)
    }

    /** Called on the GL thread while the ping is running: every new thing in view gets a marker. */
    private fun collectMarkers(frame: Frame) {
        for (b in boxes) {
            if (markers.size >= 6) return
            if (b.inferred || b.name == "person" || b.score < 0.35f) continue
            if (markers.any { it.pin.name == b.name } || pins.any { it.name == b.name }) continue
            val cx = b.rect.centerX()
            val cy = b.rect.centerY()
            val hit = try { frame.hitTest(cx, cy).firstOrNull() } catch (_: Exception) { null }
            val anchor = try { hit?.createAnchor() } catch (_: Exception) { null }
                ?: anchorAlongScreenRay(frame.camera, cx, cy) ?: continue
            val p = Pin(nextId++, b.name, anchor)
            p.saved = store.all().any { it.name.equals(b.name, true) }
            p.obj = b.name
            p.topic = Interests.topicFor(interests, b.name)
            p.title = b.name.uppercase()
            p.body = "${Info.offline(b.name).second}\n$title"
            measure(frame.camera, p, b.rect, hit?.distance ?: 1.5f)
            p.picture = b.picture
            // importance: how sure, how big, how central, and whether it matches a chosen topic
            val area = b.rect.width() * b.rect.height() / (width.toFloat() * height)
            val centre = 1f - hypot((cx - width / 2f) / width, (cy - height / 2f) / height)
            val interest = if (p.topic.isNotEmpty()) 0.25f else 0f
            val importance = b.score * 0.5f + sqrt(area) * 0.8f + centre * 0.2f + interest
            // Pop-in timing is driven by DiscoverFx right when the expanding wave touches the object.
            markers.add(Marker(nextMarkerId++, p, importance, SystemClock.uptimeMillis(), b.rect.height() * 0.45f))
        }
    }

    private fun openNextMarker() {
        glView.queueEvent { openMarker(markers.maxByOrNull { it.importance }) }
    }

    /** GL thread: turns a marker into a card and has Iri tell its story. */
    private fun openMarker(m: Marker?) {
        if (m == null) { runOnUiThread { finishDiscover() }; return }
        markers.remove(m)
        if (pins.size >= MAX_PINNED_CARDS) pins.removeAt(0).anchor.detach()
        val p = m.pin
        pins.add(p)
        val first = discoverOpened++ == 0
        val name = p.name
        launchCard(p, name, spoken(p.body)) {
            val story = spoken(p.body).split(Regex("(?<=[.!?])\\s+")).take(2).joinToString(" ")
            val lead = if (first) "Starting with the most interesting one, the $name." else "Next, the $name."
            iri.say("$lead $story" + if (first) " Slide the card away when you're ready for the next one." else "")
        }
    }

    private fun finishDiscover() {
        discovering = false
        iri.say("That's everything I found nearby. Tap Discover to look again.")
    }

    /** Called from close(): in a Discover session, a dismissed card makes the next one appear. */
    private fun onDiscoverCardClosed() {
        if (!discovering) return
        discoverHandler.postDelayed({
            if (!discovering) return@postDelayed
            if (markers.isNotEmpty()) openNextMarker() else finishDiscover()
        }, 700)
    }

    private fun projectMarkers(camera: Camera): List<MarkerView> {
        val both = viewProjection(camera)
        val eye = camera.pose
        return markers.mapNotNull { m ->
            val anchor = m.pin.anchor
            if (anchor.trackingState != TrackingState.TRACKING) return@mapNotNull null
            val a = anchor.pose
            val clip = FloatArray(4)
            GlMatrix.multiplyMV(clip, 0, both, 0, floatArrayOf(a.tx(), a.ty(), a.tz(), 1f), 0)
            if (clip[3] <= 0f) return@mapNotNull null
            val dx = a.tx() - eye.tx(); val dy = a.ty() - eye.ty(); val dz = a.tz() - eye.tz()
            val screenX = (clip[0] / clip[3] + 1) / 2 * width
            val screenY = (1 - clip[1] / clip[3]) / 2 * height
            MarkerView(
                m.id, screenX, screenY,
                max(sqrt(dx * dx + dy * dy + dz * dz), 0.1f), m.pin.name, m.bornMs, Palette.of(m.pin.name),
                touchY = screenY + m.halfH
            )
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
            val prompt = "About ${from.obj}: $said"
            val messages = conversation.begin(prompt)
            val generated = if (online) aiClient.reply(
                "object_explanation", messages, assistantContext("${from.obj} $said")
            ) else null
            if (generated != null) learnReply("${from.obj} $said", generated)
            val found = if (online && generated == null) Info.search("${from.obj} $topic") else null
            val learned = if (generated == null && found == null) memory.recallLearned("${from.obj} $said", from.obj) else null
            val fact = Knowledge.facts[from.obj]?.text
            val explanation = when {
                generated != null -> generated.text
                found != null -> found.second
                learned != null -> learned
                fact != null -> "$fact I can't look up $topic without a connection."
                else -> "I couldn't find more about ${from.obj} and $topic yet."
            }
            conversation.finish(explanation)
            memory.saveConversationTurn("user", prompt)
            memory.saveConversationTurn("assistant", explanation)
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

    private fun toggleSaved(id: Int) {
        val nearby = placeAnchors.firstOrNull { it.id == id }
        if (nearby != null) {
            toggleNearbySaved(nearby)
            return
        }
        val p = pins.firstOrNull { it.id == id } ?: return
        if (!p.saved) return save(id)
        storage.execute {
            val saved = store.all().firstOrNull { it.name.equals(p.name, true) }
            val removed = saved != null && store.delete(saved)
            if (destroyed) return@execute
            if (removed) glView.queueEvent { p.saved = false }
            runOnUiThread {
                iri.say(if (removed) "Removed ${p.name} from Memories." else "I couldn't remove that saved card. Please try again.")
                hideNoteLater()
            }
        }
    }

    private fun toggleNearbySaved(entry: PlaceAnchor) {
        if (!entry.saved) {
            val picture = entry.picture
            if (picture == null || picture.isRecycled) {
                iri.say("That place doesn't have an image to save to Memories.")
                hideNoteLater()
                return
            }
            storage.execute {
                val saved = store.add(entry.place.name, nearbyCardBody(entry.place), picture)
                if (destroyed) return@execute
                if (saved) glView.queueEvent { entry.saved = true }
                runOnUiThread {
                    iri.say(if (saved) assistant.onCardSaved() else "I couldn't save that place card. Please try again.")
                    hideNoteLater()
                }
            }
        } else {
            storage.execute {
                val saved = store.all().firstOrNull { it.name.equals(entry.place.name, true) }
                val removed = saved != null && store.delete(saved)
                if (destroyed) return@execute
                if (removed) glView.queueEvent { entry.saved = false }
                runOnUiThread {
                    iri.say(if (removed) "Removed ${entry.place.name} from Memories." else "I couldn't remove that place card.")
                    hideNoteLater()
                }
            }
        }
    }

    private fun nearbyCardBody(place: NearbyPlace): String {
        val distance = if (place.metres < 1000f) "${place.metres.toInt()} metres" else "%.1f kilometres".format(place.metres / 1000f)
        return "${place.name} is $distance away, within your Explore area."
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
        memory.autoCaptureFromUtterance(said)
        CompanionBrain.parseModeSwitch(q)?.let { newMode ->
            memory.companionMode = newMode
            val desc = CompanionBrain.modeDescription(newMode)
            if (newMode == CompanionBrain.CompanionMode.QUIET) {
                iri.stopVoiceControl()
                iri.noteQuietly(desc)
            } else {
                iri.say(desc)
            }
            hideNoteLater()
            return
        }
        Regex("^(?:where did i leave|where is|where's|have you seen|find my)\\s+(?:my\\s+|the\\s+)?(.+)$")
            .find(q.trimEnd('.', '!', '?'))?.groupValues?.get(1)?.trim()?.let { item ->
                if (!Regex("\\b(nearby|nearest|closest|restaurant|cafe|coffee|park|pharmacy|hotel|museum|card|cards|memory|memories|photo|photos|picture|pictures)\\b").containsMatchIn(item)) {
                    iri.say(memory.whereIs(item, seen))
                    return
                }
            }
        if (Regex("\\b(what changed|what's different|whats different|anything changed)\\b").containsMatchIn(q)) {
            iri.say(memory.whatChanged(seen))
            return
        }
        memory.handle(q)?.let { iri.say(it); return }
        memory.recordQuestion(q)
        CompanionBrain.directCompanionReply(
            utterance = q,
            activeProject = memory.activeProject(),
            unfinishedGoal = memory.unfinishedGoal(),
            recentStruggle = memory.recentStruggle(),
            recentTopics = memory.recentTopics()
        )?.let { direct ->
            conversation.begin(said)
            conversation.finish(direct)
            memory.saveConversationTurn("user", said)
            memory.saveConversationTurn("assistant", direct)
            iri.say(direct)
            return
        }
        if (Regex("\\b(look (?:closely )?at (?:this|that)(?: object| thing| item)?|analyze this (?:image|photo|picture)|what is in this (?:image|photo|picture)|describe this (?:image|photo|picture)|identify (?:this|that|the) (?:object|thing|item)|what (?:is|'s) (?:this|that)(?: object| thing| item)?|what am i looking at(?: with ai)?|use gemini to identify)\\b")
                .containsMatchIn(q)) {
            requestImageAnalysis(q)
            return
        }
        if (memoriesActive && Library.isCarouselOpen &&
            Regex("\\b(all cards|back to all cards|close carousel|exit carousel|3d view)\\b").containsMatchIn(q)) {
            Library.closeCarousel()
            iri.say("Back to your 3D Memories space.")
            return
        }
        val asksForKnownMemoryRegion = MemorySamples.regions.any { region ->
            region.aliases.any { alias ->
                Regex("\\b${Regex.escape(alias)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(q)
            }
        }
        val asksForMemoryExperience = Regex("\\b(food(?:\\s+experience)?|experience)\\b").containsMatchIn(q) &&
            Regex("\\b(show|see|view|watch|look|find|search|open|display|get|pull|bring|wanna|want|photos?|photoes?|pictures?|images?|cards?|memories)\\b").containsMatchIn(q)
        val asksForMemories = asksForKnownMemoryRegion || asksForMemoryExperience ||
            Regex("\\b(?:my|saved|previous|all)\\s+(?:photoes?|photos?|pictures?|images?|cards?|memories)\\b|" +
                "\\b(?:show|see|view|find|search|open|display|pull|bring)\\b.*\\b(?:photoes?|photos?|pictures?|images?|memories)\\b|" +
                "^\\s*(?:memories|my cards?|saved cards?|library)\\s*$|" +
                "\\b(how many|count|number of)\\b.*\\bcards?\\b|" +
                "\\b(?:what|where|which)\\b.*\\b(?:saved|save|remembered)\\b.*\\bcards?\\b|" +
                "\\b(?:what|where|which)\\b.*\\b(?:save|saved|remember)\\b.*\\babout\\b|\\bcards? about\\b")
                .containsMatchIn(q)
        if (asksForMemories) {
            val countQuestion = Regex("\\b(how many|count|number of)\\b.*\\bcards?\\b").containsMatchIn(q)
            val query = MemorySamples.extractQueryTerms(q).joinToString(" ")
            openMemories(if (countQuestion) "" else query, revealCarousel = !countQuestion && query.isNotBlank())
            if (countQuestion) {
                val count = store.all().size
                iri.say("You have $count saved ${if (count == 1) "card" else "cards"}. I opened Memories for you.")
            }
            return
        }
        if (handleTopicCommand(q)) return
        val appCommand = Regex("\\b(remove|delete|save|remember|clear|dismiss|close|share|open|add (?:a )?(?:topic|interest)|switch to|go back|return to|(?:go|back to|open|show) home(?:\\s*screen)?|vision|camera|text mode|read text|my cards|saved cards|library)\\b")
            .containsMatchIn(q)
        pendingPlaceSuggestion?.let { suggestedCategory ->
            val wantsNearby = Regex("\\b(nearest|nearby|closest|find|search|go|go there|coffee shop|cafe|restaurant|shop|park|pharmacy|hospital|second|explore|show me|yes|yeah|yep|sure|okay|ok|please|let's go|lets go)\\b").containsMatchIn(q)
            val wantsMakeOrDecline = Regex("\\b(make|brew|recipe|at home|cook|diy|first|no|nope|neither|never mind)\\b").containsMatchIn(q)
            if (wantsNearby && !wantsMakeOrDecline) {
                pendingPlaceSuggestion = null
                guide.searchNearby(suggestedCategory)
                return
            }
            if (wantsMakeOrDecline) {
                pendingPlaceSuggestion = null
                if (Regex("^\\s*(no|nope|neither|never mind)\\s*$").matches(q)) {
                    iri.say("Okay, just let me know if you change your mind.")
                    return
                }
            }
        }
        // General questions should be answered even while the intro, topic entry,
        // or a card follow-up is active. Otherwise those modes consume the utterance.
        if (guide.handle(q)) {
            pendingPlaceSuggestion = null
            return
        }
        if (!aiClient.isConfigured || !Info.isOnline(this)) {
            AppKnowledge.answer(q)?.let { iri.say(it); return }
        }
        if (changingTopic && !appCommand) {
            changingTopic = false
            val topic = q.trim().trimEnd('.', '!', '?')
            if (topic.isNotBlank()) replaceTopics(topic)
            return
        }
        if (addingTopic && !appCommand) {
            addingTopic = false
            val negative = topicDone(q)
            val question = Regex("^(what|how|why|who|when|where|show|find|tell)\\b").containsMatchIn(q)
            if (negative) { iri.say("Sounds good. We'll keep your current topics. Touch anything you'd like to explore."); return }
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
            val startExploring = topicDone(q) || Regex("\\b(start exploring|begin exploring|let's explore|lets explore|let's move(?: on)?|lets move(?: on)?|move on|go ahead|continue)\\b").containsMatchIn(q)
            if (skipTopics || startExploring) {
                hud.intro.startFromVoice(skipTopics)
                hud.invalidate()
                return
            }
            hud.intro.selectFromVoice(q)?.let { topic ->
                hud.invalidate()
                iri.say("$topic selected. Say another topic, or say ‘let's move on’ or ‘start exploring’ when you're ready.")
                return
            }
        }
        val waitingOn = followUp
        if (waitingOn != null && !appCommand) {
            val done = Regex("\\b(no|nothing|nope|stop|that's all|that is all|done|enough|cancel|i'm okay with it|i am okay with it|i'm good|i am good|let's move|lets move|move on|go ahead|continue)\\b")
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
                answer(topic, "", q)
            }
            has("save", "remember") -> glView.queueEvent {
                val p = targetPin(q)
                if (p != null) {
                    save(p.id)
                } else {
                    runOnUiThread { iri.say("Open a card first, then ask me to save it.") }
                }
            }
            has("my card", "saved card") ||
                (has("find", "search") && has("card", "memory", "memories", "photo", "saved")) -> {
                val topic = MemorySamples.extractQueryTerms(q).joinToString(" ")
                openMemories(topic)
            }
            Regex("^\\s*(?:open|show|view|my|navigate to|take me to|go to)?\\s*(?:cards|library|memories)\\s*$").matches(q) -> openMemories()
            Regex("^\\s*(?:open|show|go to|back to|navigate(?: to)?|take me(?: to)?|switch to)?\\s*home(?:\\s*screen)?\\s*$").matches(q) -> navigate(NavTab.HOME)
            Regex("^\\s*(?:open|show|go to|navigate to|take me to|switch to)?\\s*settings\\s*$").matches(q) -> navigate(NavTab.SETTINGS)
            Regex("^\\s*(?:open|start|switch to|go to|navigate to|take me to)?\\s*discover(?:\\s+mode)?\\s*$").matches(q) -> navigate(NavTab.DISCOVER)
            Regex("^\\s*(?:open|start|switch to|go to|navigate to|take me to)?\\s*explore(?:\\s+mode)?\\s*$").matches(q) -> navigate(NavTab.EXPLORE)
            Regex("\\b(text mode|switch to text|read text|read this)\\b").containsMatchIn(q) -> hud.switchTo(Mode.TEXT).also {
                iri.say(assistant.onModeChanged(Mode.TEXT, store.all().size))
            }
            has("vision", "camera", "back to camera") && !has("what", "how", "why") -> {
                navigate(NavTab.HOME)
                iri.say(assistant.onModeChanged(Mode.VISION, store.all().size))
            }
            has("close", "clear", "dismiss") && (q.split(Regex("\\s+")).size <= 4 || has("card", "map", "everything", "all")) -> {
                glView.queueEvent { clear() }
                iri.say("Cleared.")
            }
            Regex("\\b(what do you see|what is this|what's this|look around|what are you looking at)\\b").containsMatchIn(q) -> {
                val names = seen
                if (names.isEmpty()) iri.say("I don't recognise anything yet. Show me something closer.")
                else {
                    answer(names.first(), "I see ${Assistant.withArticle(names.first())}. ", q)
                }
            }
            else -> {
                val topic = q.replace(Regex("^(what is|what's|what are|who is|who was|tell me about|explain|define)\\s+"), "")
                    .removePrefix("a ").removePrefix("an ").removePrefix("the ").trim()
                if (topic.isEmpty()) iri.say("Yes? Ask me about something.") else answer(topic, "", q)
            }
        }
    }

    private fun topicDone(q: String): Boolean = Regex(
        "^(?:no|nope|nothing|stop|cancel)$|^(?:i am |i'm )?(?:okay|ok|good|fine)(?: with it| with that| now)?$|" +
            "\\b(that's all|that is all|that's good|that is good|sounds good|no more topics|done|enough|let's move(?: on)?|lets move(?: on)?|let us move(?: on)?|move on|go ahead|continue|start exploring|begin exploring|let's explore|lets explore)\\b"
    ).containsMatchIn(q.trim().trimEnd('.', '!', '?', ','))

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

    private fun learnReply(topicOrQuestion: String, reply: AiReply) {
        if (reply.contributions.isNotEmpty()) {
            reply.contributions.forEach { c ->
                memory.learnFromAi(topicOrQuestion, c.text, c.provider, c.model)
            }
        } else {
            memory.learnFromAi(topicOrQuestion, reply.text, reply.provider, reply.model)
        }
    }

    private fun assistantContext(query: String = ""): String {
        val parts = mutableListOf<String>()
        val activeDest = when {
            memoriesActive -> "Memories"
            nearbyExploreActive -> "Explore (nearby places)"
            discovering -> "Discover"
            mode == Mode.TEXT -> "Text"
            else -> "Home (camera)"
        }
        parts += "Current screen: $activeDest."
        parts += "Companion mode: ${memory.companionMode.label}."
        val toneHint = CompanionBrain.toneDirective(CompanionBrain.detectEmotion(query), memory.companionMode)
        if (toneHint.isNotBlank()) parts += "Tone: $toneHint"
        if (interests.isNotEmpty()) parts += "Selected topics: ${interests.joinToString(", ")}."
        val visibleObjects = seen.filter { it != "person" }.distinct()
        if (visibleObjects.isNotEmpty()) parts += "Objects in camera view: ${visibleObjects.take(5).joinToString(", ")}."
        val worldMem = memory.worldMemorySummary()
        if (worldMem.isNotBlank()) parts += worldMem
        if (query.isNotBlank()) {
            AppKnowledge.answer(query)?.let { parts += "IRIS reference: ${it.take(360)}" }
        }
        val userMem = memory.contextForAssistant()
        if (userMem.isNotBlank()) parts += userMem
        val learnedMem = memory.learnedContextFor(query, visibleObjects)
        if (learnedMem.isNotBlank()) parts += "Learned from AIs: $learnedMem"
        return parts.joinToString(" ").take(980)
    }

    private fun inferPlaceCategoryFromReply(question: String, reply: String): String? {
        val combined = "$question $reply".lowercase()
        val offersNearby = Regex("\\b(nearest|nearby|closest|explore|find|search for|go to)\\b").containsMatchIn(reply.lowercase())
        if (!offersNearby) return null
        return when {
            Regex("\\b(coffee\\s*shops?|cafes?|coffee|tea)\\b").containsMatchIn(combined) -> "cafes"
            Regex("\\b(restaurants?|diners?|eateries|food)\\b").containsMatchIn(combined) -> "restaurants"
            Regex("\\b(pharmac(?:y|ies)|chemists?|drugstores?)\\b").containsMatchIn(combined) -> "pharmacies"
            Regex("\\b(hospitals?|clinics?)\\b").containsMatchIn(combined) -> "hospitals"
            Regex("\\b(parks?|gardens?)\\b").containsMatchIn(combined) -> "parks"
            Regex("\\b(hotels?|hostels?)\\b").containsMatchIn(combined) -> "hotels"
            Regex("\\b(museums?|galleries)\\b").containsMatchIn(combined) -> "museums"
            Regex("\\b(supermarkets?|grocery|shops?|malls?)\\b").containsMatchIn(combined) -> "shops"
            else -> null
        }
    }

    private fun smartLocalSuggestion(question: String): String? {
        val q = question.lowercase()
        val wantsSomething = Regex("\\b(want|would like|feel like|craving|need|having|have|get|drink|eat|grab)\\b").containsMatchIn(q)
        if (!wantsSomething) return null
        return when {
            Regex("\\b(coffee|espresso|latte|cappuccino|americano)\\b").containsMatchIn(q) -> {
                pendingPlaceSuggestion = "cafes"
                "Sounds lovely. Would you like quick tips to make a cup of coffee yourself, or should I find the nearest coffee shops for you?"
            }
            Regex("\\b(tea|chai|matcha)\\b").containsMatchIn(q) -> {
                pendingPlaceSuggestion = "cafes"
                "That sounds relaxing. Would you like tips to brew tea at home, or should I search for the nearest tea and coffee spots?"
            }
            Regex("\\b(hungry|lunch|dinner|breakfast|meal|food|snack|eat)\\b").containsMatchIn(q) -> {
                pendingPlaceSuggestion = "restaurants"
                "Would you like a quick recipe idea to make something yourself, or should I find the nearest restaurants for you?"
            }
            Regex("\\b(medicine|pharmacy|headache|cold|painkiller|bandage)\\b").containsMatchIn(q) -> {
                pendingPlaceSuggestion = "pharmacies"
                "Should I find the nearest pharmacies for you right now?"
            }
            Regex("\\b(walk|fresh air|relax outside|park)\\b").containsMatchIn(q) -> {
                pendingPlaceSuggestion = "parks"
                "Would you like me to find the nearest parks for a walk?"
            }
            else -> null
        }
    }

    private fun answer(topic: String, lead: String, question: String = topic) {
        net.execute {
            if (destroyed) return@execute
            val online = Info.isOnline(this)
            val messages = conversation.begin(question)
            val qLower = question.lowercase()
            val task = when {
                Regex("\\b(ask all ais?|all (?:three )?ais?|second opinion|compare ais?|collaborate|multi ai|everyone)\\b")
                    .containsMatchIn(qLower) -> "multi_ai"
                question.length <= 105 && (
                    Regex("\\b(quick|brief|short answer|in one sentence|simply|just tell me)\\b").containsMatchIn(qLower) ||
                        !Regex("\\b(pros?|cons?|compare|comparison|difference|in detail|step by step|explain.*why)\\b").containsMatchIn(qLower)
                    ) -> "fast_chat"
                else -> "conversation"
            }
            val generated = if (online) aiClient.reply(
                task, messages, assistantContext(question)
            ) else null
            if (generated != null) learnReply(question, generated)
            val appHelp = if (generated == null) AppKnowledge.answer(question) else null
            val localSuggestion = if (generated == null && appHelp == null) smartLocalSuggestion(question) else null
            val learned = if (generated == null && appHelp == null && localSuggestion == null) {
                memory.recallLearned(question, topic)
            } else null
            val remote = if (online && generated == null && appHelp == null && localSuggestion == null && learned == null) {
                Info.search(question)?.second ?: Info.search(topic)?.second ?: Info.online(topic)?.second
            } else null
            val reply = generated?.text ?: appHelp ?: localSuggestion ?: learned ?: remote
                ?: Knowledge.facts[topic]?.text
                ?: store.search(topic).firstOrNull()?.let { spoken(it.body) }
                ?: if (!online) "I don't have a reliable answer stored for that while we're offline. I can still recognize objects, explain built-in facts, and open your saved cards."
                else "I don't have a reliable answer for that yet. Try asking in a different way, or ask me about an object or a place."
            if (generated != null) {
                pendingPlaceSuggestion = inferPlaceCategoryFromReply(question, generated.text)
            }
            conversation.finish(reply)
            memory.saveConversationTurn("user", question)
            memory.saveConversationTurn("assistant", reply)
            if (!destroyed) runOnUiThread { if (!destroyed) iri.say(lead + reply) }
        }
    }

    /** Sends only a user-approved, tapped-object crop; live camera frames are never uploaded. */
    private fun requestImageAnalysis(question: String) {
        if (!aiClient.isConfigured) {
            iri.say("Gemini image analysis isn't connected yet. Open Settings to add the secure AI gateway; my on-device object recognition still works.")
            return
        }
        val selected = pins.firstOrNull { it.id == hud.focusedId && it.picture != null }
            ?: pins.lastOrNull { it.picture != null }
        if (selected == null) {
            iri.say("Tap an object first so I know which crop you want me to inspect.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Send this crop to Iri?")
            .setMessage("Only the selected image crop of the ${selected.name} will be sent to the configured AI service. The live camera view will not be sent.")
            .setNegativeButton("Cancel") { _, _ -> iri.say("Okay. The image stays on your phone.") }
            .setPositiveButton("Send crop") { _, _ ->
                val image = selected.picture ?: return@setPositiveButton
                net.execute {
                    val userText = "${question.trim()}. The selected object was detected as ${selected.name}."
                    val messages = conversation.begin(userText)
                    val result = aiClient.reply(
                        "image_understanding", messages, assistantContext(question), image
                    )
                    if (result != null) learnReply("${selected.name} $question", result)
                    val reply = result?.text ?: Knowledge.facts[selected.name]?.text
                        ?: "I couldn't reach image analysis just now. I haven't changed your card."
                    conversation.finish(reply)
                    memory.saveConversationTurn("user", userText)
                    memory.saveConversationTurn("assistant", reply)
                    if (!destroyed) runOnUiThread { if (!destroyed) iri.say(reply) }
                }
            }
            .show()
    }

    /** Anchors nearby GPS results into a compact AR view aligned to the phone at placement time. */
    private fun placeNearbyAnchors(frame: Frame, result: NearbySearchResult) {
        placeAnchors.forEach { it.anchor.detach() }
        placeAnchors.clear()
        exploreMapAnchors.forEach { it.detach() }
        exploreMapAnchors.clear()
        selectedPlaceCardId = null
        nextPlaceCardId = -100_000
        val camera = frame.camera
        if (camera.trackingState != TrackingState.TRACKING || result.places.isEmpty()) return
        val cameraPose = camera.pose
        val existingPlacement = exploreMapPlacement?.takeIf {
            hypot(it.centerX - cameraPose.tx(), it.centerZ - cameraPose.tz()) <= 4.0f
        }
        val planeHit = if (existingPlacement != null) null else frame.hitTest(width * 0.5f, height * 0.78f).firstOrNull { hit ->
            val plane = hit.trackable as? Plane
            val dist = hypot(hit.hitPose.tx() - cameraPose.tx(), hit.hitPose.tz() - cameraPose.tz())
            plane?.trackingState == TrackingState.TRACKING &&
                plane.type == Plane.Type.HORIZONTAL_UPWARD_FACING &&
                plane.isPoseInPolygon(hit.hitPose) &&
                dist in 0.55f..2.6f
        }
        val anchoredExplorePose = explorePromptAnchor?.takeIf { it.trackingState == TrackingState.TRACKING }?.pose

        val rightX: Float
        val rightZ: Float
        val forwardX: Float
        val forwardZ: Float
        val centerX: Float
        val centerY: Float
        val centerZ: Float
        if (existingPlacement != null) {
            rightX = existingPlacement.rightX; rightZ = existingPlacement.rightZ
            forwardX = existingPlacement.forwardX; forwardZ = existingPlacement.forwardZ
            centerX = existingPlacement.centerX; centerY = existingPlacement.centerY; centerZ = existingPlacement.centerZ
        } else {
            val pose = planeHit?.hitPose ?: anchoredExplorePose ?: cameraPose
            var rx = pose.xAxis[0]; var rz = pose.xAxis[2]
            var fx = -pose.zAxis[0]; var fz = -pose.zAxis[2]
            val rl = hypot(rx, rz).coerceAtLeast(0.001f)
            val fl = hypot(fx, fz).coerceAtLeast(0.001f)
            rightX = rx / rl; rightZ = rz / rl
            forwardX = fx / fl; forwardZ = fz / fl
            if (planeHit != null || anchoredExplorePose != null) {
                centerX = pose.tx()
                centerY = pose.ty() + 0.012f
                centerZ = pose.tz()
            } else {
                // Keep the map and cards 1.35 m ahead of the camera so corners never fall behind the near plane.
                centerX = cameraPose.tx() + forwardX * 1.35f
                centerY = cameraPose.ty() - 0.38f
                centerZ = cameraPose.tz() + forwardZ * 1.35f
            }
        }
        exploreMapPlacement = ExploreMapPlacement(centerX, centerY, centerZ, rightX, rightZ, forwardX, forwardZ)

        val deltas = result.places.map { place ->
            val north = ((place.latitude - result.latitude) * 111_132.0).toFloat()
            val east = ((place.longitude - result.longitude) * 111_320.0 *
                kotlin.math.cos(Math.toRadians(result.latitude))).toFloat()
            place to (east to north)
        }
        // The map square covers the requested search radius in every direction.
        val mapHalf = 0.48f
        val radiusMeters = result.radiusMeters.coerceAtLeast(100)
        val scale = mapHalf / radiusMeters.toFloat()
        val mapCorners = listOf(
            -mapHalf to mapHalf, mapHalf to mapHalf,
            mapHalf to -mapHalf, -mapHalf to -mapHalf
        )
        mapCorners.forEach { (east, north) ->
            val x = centerX + rightX * east + forwardX * north
            val z = centerZ + rightZ * east + forwardZ * north
            try {
                session?.createAnchor(Pose.makeTranslation(x, centerY, z))?.let { exploreMapAnchors += it }
            } catch (e: Exception) {
                Log.w("IRIS", "Couldn't anchor Explore map surface", e)
            }
        }
        val mapRequestId = ++exploreMapRequestId
        NearbyMapTexture.load(this, result.latitude, result.longitude, radiusMeters) { bitmap ->
            if (!destroyed && nearbyExploreActive && mapRequestId == exploreMapRequestId) {
                exploreMapBitmap = bitmap
                hud.invalidate()
            } else if (!bitmap.isRecycled) bitmap.recycle()
        }
        deltas.forEachIndexed { index, (place, delta) ->
            val east = (delta.first * scale).coerceIn(-mapHalf, mapHalf)
            val north = (delta.second * scale).coerceIn(-mapHalf, mapHalf)
            val x = centerX + rightX * east + forwardX * north
            val z = centerZ + rightZ * east + forwardZ * north
            try {
                val anchor = session?.createAnchor(Pose.makeTranslation(x, centerY, z)) ?: return@forEachIndexed
                val entry = PlaceAnchor(nextPlaceCardId--, place, anchor)
                entry.saved = store.all().any { it.name.equals(place.name, true) }
                placeAnchors += entry
            } catch (e: Exception) {
                Log.w("IRIS", "Couldn't anchor nearby place ${place.name}", e)
            }
        }

        val orderedPlaces = placeAnchors.sortedBy { it.place.metres }
        orderedPlaces.firstOrNull()?.let { selectedPlaceCardId = it.id }
        nearbySearchId++
        nearbySearchLabel = result.label
        orderedPlaces.forEach { loadNearbyCardPhoto(it) }
        explorePromptActive = false
        explorePromptAnchor?.detach()
        explorePromptAnchor = null
    }

    /** Build swipeable carousel cards for all discovered nearby places, ordered nearest first. */
    private fun buildNearbyCards(): List<Card> {
        return placeAnchors.sortedBy { it.place.metres }.map { entry ->
            val place = entry.place
            Card(
                entry.id,
                0f,
                0f,
                place.metres.coerceAtLeast(1f),
                place.name,
                nearbyCardBody(place),
                0f,
                0f,
                entry.saved,
                entry.picture,
                entry.loading,
                place.name,
                "Explore"
            )
        }
    }

    private fun loadNearbyCardPhoto(entry: PlaceAnchor) {
        entry.loading = true
        placePhotoLoader.execute {
            try {
                val bitmap = PlacePhotoResolver.load(this, entry.place)
                if (bitmap != null && !destroyed) {
                    entry.picture = bitmap
                }
            } catch (e: Exception) {
                Log.w("IRIS", "Couldn't load mapped image for ${entry.place.name}", e)
            } finally {
                entry.loading = false
            }
        }
    }

    private fun projectNearbyPlaces(camera: Camera): List<NearbyMarker> {
        val matrix = viewProjection(camera)
        return placeAnchors.mapNotNull { entry ->
            if (entry.anchor.trackingState != TrackingState.TRACKING) return@mapNotNull null
            val pose = entry.anchor.pose
            val clip = FloatArray(4)
            GlMatrix.multiplyMV(clip, 0, matrix, 0, floatArrayOf(pose.tx(), pose.ty(), pose.tz(), 1f), 0)
            if (clip[3] <= 0.05f) return@mapNotNull null
            val place = entry.place
            val distance = if (place.metres < 1000f) "${place.metres.toInt()} m" else "%.1f km".format(place.metres / 1000f)
            NearbyMarker(
                "${entry.id}:${place.name}", place.name, distance,
                (clip[0] / clip[3] + 1f) / 2f * width,
                (1f - clip[1] / clip[3]) / 2f * height
            )
        }
    }

    /** Places saved cards on a curved wall about 1.5 m in front of the user. */
    private fun buildWall(camera: Camera): List<Spot> {
        val pose = camera.pose
        val back = pose.zAxis
        val heading = atan2(-back[0], back[2])
        val cardsWithBitmaps = store.search(wallQuery)
            .asSequence()
            .filter { it.image.isNotBlank() && File(it.image).isFile }
            .mapNotNull { card ->
                val bmp = BitmapFactory.decodeFile(card.image)
                if (bmp == null || bmp.isRecycled) null else card to bmp
            }
            .take(MAX_WALL_CARDS)
            .toList()
        val columns = max((cardsWithBitmaps.size + 2) / 3, 1)
        return cardsWithBitmaps.mapIndexed { i, (card, bmp) ->
            val column = i / 3
            val row = i % 3
            val angle = heading + (column - (columns - 1) / 2f) * 0.22f + (row - 1) * 0.04f
            val radius = 1.5f + (i % 2) * 0.12f
            Spot(
                card,
                bmp,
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
        val place = placeAnchors.firstOrNull { it.id == id }
        if (place != null) {
            place.anchor.detach()
            placeAnchors.remove(place)
            if (selectedPlaceCardId == id) selectedPlaceCardId =
                placeAnchors.sortedBy { it.place.metres }.firstOrNull()?.id
            return
        }
        val p = pins.firstOrNull { it.id == id } ?: return
        closed[p.name] = SystemClock.uptimeMillis()
        p.anchor.detach()
        pins.remove(p)
        hasPins = pins.isNotEmpty()
        onDiscoverCardClosed()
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
        placeAnchors.forEach { it.anchor.detach() }
        placeAnchors.clear()
        nearbySearchId++
        nearbySearchLabel = ""
        exploreMapAnchors.forEach { it.detach() }
        exploreMapAnchors.clear()
        exploreMapPlacement = null
        exploreMapRequestId++
        exploreMapBitmap = null
        explorePromptActive = false
        explorePromptAnchor?.detach()
        explorePromptAnchor = null
        selectedPlaceCardId = null
        pendingNearbySearch = null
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
