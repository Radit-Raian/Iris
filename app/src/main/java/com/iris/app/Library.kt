package com.iris.app

import android.app.Activity
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import java.io.File
import java.util.concurrent.Executors

/** Inline camera-overlay controller for AR-anchored Memories photos and the swipeable card deck. */
object Library {
    private var activeView: MemoriesView? = null
    private var activeContainer: ViewGroup? = null
    private var activeStore: CardStore? = null
    private var activeQuery: String = ""
    private var activeOnClose: (() -> Unit)? = null
    private val loader = Executors.newSingleThreadExecutor { r ->
        Thread(r, "memories-store").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    private var requestToken = 0

    val isOpen: Boolean get() = activeView != null
    val isCarouselOpen: Boolean get() = activeView?.showCarousel == true

    fun updateSpatialPositions(positions: Map<Long, MemoryProjection>) {
        activeView?.setSpatialPositions(positions)
    }

    fun closeCarousel(): Boolean = activeView?.closeCarousel() == true

    fun onBackPressed(): Boolean {
        val view = activeView ?: return false
        if (view.closeCarousel()) return true
        dismiss()
        return true
    }

    fun dismiss() {
        requestToken++
        val view = activeView ?: return
        val container = activeContainer
        val onClose = activeOnClose
        activeView = null
        activeContainer = null
        activeStore = null
        activeQuery = ""
        activeOnClose = null
        view.dispose()
        container?.removeView(view)
        onClose?.invoke()
    }

    fun show(
        activity: Activity,
        container: ViewGroup,
        insertBeforeView: View?,
        store: CardStore,
        query: String = "",
        showCarousel: Boolean = query.isNotBlank(),
        onClose: () -> Unit = {},
        onSpeak: (Saved) -> Unit = {},
        onShare: (Saved) -> Unit = {},
        onCardsChanged: (all: List<Saved>, carousel: List<Saved>, query: String, openedCarousel: Boolean, announce: Boolean) -> Unit = { _, _, _, _, _ -> }
    ) {
        val token = ++requestToken
        activeQuery = query.trim()
        activeStore = store
        activeOnClose = onClose

        // Load saved & bundled cards off the UI thread so opening Memories never hangs.
        loader.execute {
            val allCards = allMemories(store, activity)
            val matched = if (activeQuery.isBlank()) allCards else filteredMemories(store, activeQuery, activity)
            val openCarousel = showCarousel && matched.isNotEmpty()
            val carouselCards = if (openCarousel) matched else allCards

            main.post {
                if (token != requestToken || activity.isFinishing || activity.isDestroyed) return@post
                val existing = activeView
                if (existing != null && activeContainer === container) {
                    existing.refresh(allCards, carouselCards, activeQuery, resetPosition = true, showCarousel = openCarousel)
                    onCardsChanged(allCards, carouselCards, activeQuery, openCarousel, true)
                    return@post
                }

                val bold = Typeface.createFromAsset(activity.assets, "fonts/jost_bold.ttf")
                val medium = Typeface.createFromAsset(activity.assets, "fonts/jost_medium.ttf")
                val view = MemoriesView(
                    context = activity,
                    allCards = allCards,
                    carouselCards = carouselCards,
                    queryLabel = activeQuery,
                    bold = bold,
                    medium = medium,
                    onUnsave = { card ->
                        if (card.id > 0L) {
                            loader.execute {
                                if (store.delete(card)) {
                                    val updatedAll = allMemories(store, activity)
                                    val updatedCarousel = if (activeQuery.isBlank()) updatedAll else filteredMemories(store, activeQuery, activity)
                                    main.post {
                                        activeView?.refresh(updatedAll, updatedCarousel, activeQuery)
                                        onCardsChanged(updatedAll, updatedCarousel, activeQuery, activeView?.showCarousel == true, false)
                                    }
                                }
                            }
                        }
                    },
                    onSpeak = onSpeak,
                    onShare = onShare,
                    onCardsPruned = { updatedAll, updatedCarousel, removed ->
                        if (removed.id > 0L) {
                            loader.execute { store.delete(removed) }
                        }
                        if (activeView != null) {
                            onCardsChanged(updatedAll, updatedCarousel, activeQuery, activeView?.showCarousel == true, false)
                        }
                    },
                    initialShowCarousel = openCarousel
                )
                activeView = view
                activeContainer = container
                val idx = if (insertBeforeView != null) container.indexOfChild(insertBeforeView).coerceAtLeast(0) else container.childCount
                container.addView(view, idx, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                onCardsChanged(allCards, carouselCards, activeQuery, openCarousel, true)
            }
        }
    }

    private fun hasValidImage(context: Context, card: Saved): Boolean {
        val img = card.image.trim()
        if (img.isEmpty()) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        return try {
            if (img.startsWith("asset:")) {
                val assetPath = img.removePrefix("asset:")
                context.assets.open(assetPath).use { BitmapFactory.decodeStream(it, null, bounds) }
            } else {
                val file = File(img)
                if (!file.isFile || file.length() <= 0L) return false
                BitmapFactory.decodeFile(img, bounds)
            }
            bounds.outWidth > 0 && bounds.outHeight > 0
        } catch (_: Exception) {
            false
        }
    }

    fun allMemories(store: CardStore, context: Context): List<Saved> =
        (store.all() + MemorySamples.bundled(context))
            .distinctBy { it.id }
            .filter { hasValidImage(context, it) }

    fun filteredMemories(store: CardStore, query: String, context: Context): List<Saved> {
        if (query.isBlank()) return allMemories(store, context)
        val terms = MemorySamples.extractQueryTerms(query)
        val savedMatches = if (terms.isEmpty()) store.all() else {
            val allSaved = store.all()
            val exact = allSaved.filter { c ->
                val text = "${c.name} ${c.body}".lowercase()
                terms.all { it in text }
            }
            exact.ifEmpty {
                allSaved.filter { c ->
                    val text = "${c.name} ${c.body}".lowercase()
                    terms.any { it in text }
                }
            }
        }
        return (savedMatches + MemorySamples.search(context, query))
            .distinctBy { it.id }
            .filter { hasValidImage(context, it) }
    }
}
