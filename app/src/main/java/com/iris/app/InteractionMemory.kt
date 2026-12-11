package com.iris.app

import android.content.Context
import org.json.JSONArray

/** Small, on-device memory for things the user explicitly shares and recent voice questions. */
class InteractionMemory(context: Context) {
    private val prefs = context.getSharedPreferences("iri_interaction_memory", Context.MODE_PRIVATE)

    @Synchronized
    fun handle(command: String): String? {
        val q = command.trim().trimEnd('.', '!', '?')
        val lower = q.lowercase()
        if (Regex("\\b(forget everything you remember|forget what you know about me|clear your memory)\\b").containsMatchIn(lower)) {
            prefs.edit().clear().apply()
            return "Done. I cleared the things I had remembered about you."
        }
        if (Regex("\\b(what do you remember about me|what have you remembered about me|what do you know about me)\\b").containsMatchIn(lower)) {
            val likes = read("likes")
            val notes = read("notes")
            val remembered = likes.map { "you like $it" } + notes
            return if (remembered.isEmpty()) "I haven't saved any personal details yet. You can say, ‘I like astronomy,’ or ‘remember that I prefer short explanations.’"
            else "I remember ${remembered.take(6).joinToString("; ")} ."
        }
        if (Regex("\\b(what did i ask about|what have we talked about|what were we discussing)\\b").containsMatchIn(lower)) {
            val recent = read("recent").takeLast(5).asReversed()
            return if (recent.isEmpty()) "We haven't had any voice questions to remember yet."
            else "Recently, you asked about ${recent.distinct().joinToString(", ")}."
        }

        val like = Regex("^(?:i like|i love|i enjoy|i prefer)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(q)?.groupValues?.get(1)?.trim()
        if (!like.isNullOrBlank()) {
            val likes = (read("likes").filterNot { it.equals(like, true) } + like).takeLast(12)
            write("likes", likes)
            return "Got it. I'll remember that you like $like."
        }
        val fact = Regex("^remember that\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(q)?.groupValues?.get(1)?.trim()
        if (!fact.isNullOrBlank()) {
            val notes = (read("notes").filterNot { it.equals(fact, true) } + fact).takeLast(20)
            write("notes", notes)
            return "I'll remember that."
        }
        return null
    }

    @Synchronized
    fun recordQuestion(question: String) {
        val q = question.trim().take(100)
        if (q.isBlank()) return
        val recent = (read("recent") + q).takeLast(20)
        write("recent", recent)
    }

    /** Only explicitly shared likes and facts are sent as optional assistant context. */
    @Synchronized
    fun contextForAssistant(): String {
        val remembered = read("likes").map { "The user likes $it." } + read("notes")
        return remembered.takeLast(8).joinToString(" ").take(900)
    }

    @Synchronized
    fun clear() { prefs.edit().clear().apply() }

    private fun read(key: String): List<String> = try {
        val array = JSONArray(prefs.getString(key, "[]"))
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    } catch (_: Exception) { emptyList() }

    private fun write(key: String, values: List<String>) {
        val array = JSONArray()
        values.forEach(array::put)
        prefs.edit().putString(key, array.toString()).apply()
    }
}
