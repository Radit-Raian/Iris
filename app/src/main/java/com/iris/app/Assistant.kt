package com.iris.app

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Context-aware personality and conversational state for Iri.
 * Pure Kotlin/JVM logic so greetings, articles, and cooldowns can be tested directly.
 */
class Assistant {
    var lastSpotted: String? = null
        private set
    private var lastAnnounceMs = -60_000L
    private var lastSpokenDetectMs = -60_000L
    private val objectAnnouncedAt = mutableMapOf<String, Long>()
    private var lastOnline: Boolean? = null

    fun cameraOpened(online: Boolean): String {
        lastOnline = online
        return if (online) {
            "I'm looking. Show me something interesting."
        } else {
            "I'm offline, but my vision is still working."
        }
    }

    /** Returns an offline/online transition message when connectivity changes, or null if unchanged. */
    fun connectivityUpdate(online: Boolean): String? {
        val prev = lastOnline
        if (prev == online) return null
        lastOnline = online
        return if (!online) {
            "I'm offline, but my vision is still working."
        } else if (prev == false) {
            "I'm back online. Full knowledge lookups are ready."
        } else {
            null
        }
    }

    /**
     * Produces a context-aware prompt when an object is newly detected, respecting cooldowns.
     * Pair(message, shouldSpeak) or null if suppressed by cooldown.
     */
    fun onObjectDetected(name: String, nowMs: Long, inExplore: Boolean): Pair<String, Boolean>? {
        if (name == "person") return null
        lastSpotted = name
        val prevObj = objectAnnouncedAt[name]
        if (prevObj != null && nowMs - prevObj < 35_000L) return null
        if (nowMs - lastAnnounceMs < 7_000L) return null

        objectAnnouncedAt[name] = nowMs
        lastAnnounceMs = nowMs
        val speak = nowMs - lastSpokenDetectMs >= 14_000L
        if (speak) lastSpokenDetectMs = nowMs

        val phrase = withArticle(name)
        val msg = if (inExplore) {
            "I found $phrase. Swipe your hand in the air to dismiss it."
        } else {
            "I found $phrase. Would you like to explore how it works?"
        }
        return msg to speak
    }

    fun onCardSaved(): String = "Saved. I'll keep this one for you."

    fun onCardDismissed(name: String): String = "Dismissed the $name card."

    fun onModeChanged(mode: Mode, savedCount: Int): String = when (mode) {
        Mode.VISION -> "I'm looking. Show me something interesting."
        Mode.EXPLORE -> "Explore mode. Point at objects to learn more, and swipe your hand to dismiss a card."
        Mode.TEXT -> "Text mode. Point the camera at printed words or an equation, then tap a highlighted line to read it."
        Mode.CARDS -> when (savedCount) {
            0 -> "No saved cards yet. Tap the heart on any card and I'll keep it for you."
            1 -> "I am keeping one card for you."
            else -> "I am keeping $savedCount cards for you."
        }
    }

    companion object {
        fun greeting(
            saved: Int,
            hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
            dayName: String = SimpleDateFormat("EEEE", Locale.US).format(Date())
        ): String {
            val time = when (hour) {
                in 5..11 -> "Good morning"
                in 12..16 -> "Good afternoon"
                else -> "Good evening"
            }
            val memory = when (saved) {
                0 -> "Ready to explore something interesting?"
                1 -> "I am keeping one card for you. Shall we find another?"
                else -> "I am keeping $saved cards for you. Shall we find more?"
            }
            return "$time, and happy $dayName. I'm Iri. $memory"
        }

        fun timeAwareHello(hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): String = when (hour) {
            in 5..11 -> "Good morning. Ready to explore something interesting?"
            in 12..16 -> "Good afternoon. What are you curious about?"
            else -> "Good evening. Ready to explore something interesting?"
        }

        fun withArticle(name: String): String {
            val trimmed = name.trim()
            if (trimmed.isEmpty()) return "something"
            val first = trimmed.first().lowercaseChar()
            val article = if (first in charArrayOf('a', 'e', 'i', 'o', 'u')) "an" else "a"
            return "$article $trimmed"
        }
    }
}
