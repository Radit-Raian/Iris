package com.iris.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * On-device memory for explicitly shared user preferences, recent questions,
 * and distilled insights learned across Gemini, Groq, and OpenRouter.
 */
class InteractionMemory(context: Context) {
    private val prefs = context.getSharedPreferences("iri_interaction_memory", Context.MODE_PRIVATE)

    @Synchronized
    fun handle(command: String): String? {
        val q = command.trim().trimEnd('.', '!', '?')
        val lower = q.lowercase()
        if (Regex("\\b(forget everything you remember|forget what you know about me|clear your memory)\\b").containsMatchIn(lower)) {
            prefs.edit().clear().apply()
            return "Done. I cleared the things I had remembered and learned on this device."
        }
        if (Regex("\\b(what do you remember about me|what have you remembered about me|what do you know about me)\\b").containsMatchIn(lower)) {
            val likes = read("likes")
            val notes = read("notes")
            val remembered = likes.map { "you like $it" } + notes
            return if (remembered.isEmpty()) "I haven't saved any personal details yet. You can say, ‘I like astronomy,’ or ‘remember that I prefer short explanations.’"
            else "I remember ${remembered.take(6).joinToString("; ")} ."
        }
        if (Regex("\\b(what have you learned|what did you learn|how much have you learned|what do you know from (?:gemini|groq|openrouter|the ais|other ais))\\b").containsMatchIn(lower)) {
            return learningSummary()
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

    /** Distills and persists a non-trivial answer learned from Gemini, Groq, or OpenRouter. */
    @Synchronized
    fun learnFromAi(topicOrQuestion: String, answer: String, provider: String, model: String = "") {
        val key = normalizeKey(topicOrQuestion)
        val cleanAnswer = distillAnswer(answer)
        val cleanProvider = provider.trim().lowercase().ifBlank { "ai" }
        if (key.length < 2 || cleanAnswer.length < 18) return
        if (cleanAnswer.startsWith("I don't have a reliable answer", true) ||
            cleanAnswer.startsWith("I couldn't reach", true)) return

        val entries = readLearned()
        val existingIdx = entries.indexOfFirst {
            it.optString("key") == key && it.optString("provider") == cleanProvider
        }
        val item = JSONObject()
            .put("key", key)
            .put("topic", topicOrQuestion.trim().take(90))
            .put("fact", cleanAnswer)
            .put("provider", cleanProvider)
            .put("model", model.take(60))
            .put("ts", System.currentTimeMillis())
            .put("hits", if (existingIdx >= 0) entries[existingIdx].optInt("hits", 1) + 1 else 1)

        if (existingIdx >= 0) entries[existingIdx] = item else entries += item
        val trimmed = if (entries.size > MAX_LEARNED_ENTRIES) {
            entries.sortedByDescending { it.optInt("hits", 1) * 1_000_000L + (it.optLong("ts") / 1000L) }
                .take(MAX_LEARNED_ENTRIES)
        } else entries
        writeLearned(trimmed)
        incrementProviderCount(cleanProvider)
    }

    /** Recalls a previously AI-learned answer when offline or when cloud providers fail. */
    @Synchronized
    fun recallLearned(query: String, topic: String = ""): String? {
        val entries = readLearned()
        if (entries.isEmpty()) return null
        val qKey = normalizeKey(query)
        val tKey = normalizeKey(topic)
        val qTokens = contentTokens("$query $topic")
        var bestIdx = -1
        var bestScore = 0.0
        entries.forEachIndexed { idx, entry ->
            val eKey = entry.optString("key")
            val score = when {
                eKey == qKey || (tKey.isNotBlank() && eKey == tKey) -> 10.0
                qTokens.isEmpty() -> 0.0
                else -> {
                    val eTokens = contentTokens("${entry.optString("topic")} ${entry.optString("fact")}")
                    val shared = qTokens.count { it in eTokens }
                    if (shared == 0) 0.0
                    else {
                        val coverage = shared.toDouble() / qTokens.size
                        if (shared >= 2 || (qTokens.size == 1 && coverage == 1.0)) coverage + shared * 0.15 else 0.0
                    }
                }
            }
            if (score > bestScore) {
                bestScore = score
                bestIdx = idx
            }
        }
        if (bestIdx < 0 || bestScore < 0.6) return null
        val match = entries[bestIdx]
        match.put("hits", match.optInt("hits", 1) + 1)
        writeLearned(entries)
        return match.optString("fact").takeIf { it.isNotBlank() }
    }

    /** Formats relevant insights learned across Gemini, Groq, and OpenRouter as shared context. */
    @Synchronized
    fun learnedContextFor(query: String = "", visibleObjects: List<String> = emptyList(), maxChars: Int = 460): String {
        val entries = readLearned()
        if (entries.isEmpty()) return ""
        val targetTokens = contentTokens("$query ${visibleObjects.joinToString(" ")}")
        val ranked = entries.sortedByDescending { entry ->
            val eTokens = contentTokens("${entry.optString("topic")} ${entry.optString("fact")}")
            val overlap = if (targetTokens.isEmpty()) 0 else targetTokens.count { it in eTokens }
            overlap * 10_000L + entry.optInt("hits", 1) * 100L + (entry.optLong("ts") / 100_000L)
        }
        val sb = StringBuilder()
        for (entry in ranked.take(4)) {
            val snippet = "[${entry.optString("provider")} insight on ${entry.optString("topic")}: ${entry.optString("fact").take(140)}]"
            if (sb.length + snippet.length + 1 > maxChars) break
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(snippet)
        }
        return sb.toString()
    }

    @Synchronized
    fun learningSummary(): String {
        val entries = readLearned()
        if (entries.isEmpty()) {
            return "I haven't stored any learned AI insights yet. Ask questions or tap objects while online and I'll learn from Gemini, Groq, and OpenRouter."
        }
        val counts = readProviderCounts()
        val g = counts.optInt("gemini", 0)
        val q = counts.optInt("groq", 0)
        val o = counts.optInt("openrouter", 0)
        val recentTopics = entries.takeLast(3).asReversed().map { it.optString("topic") }.filter { it.isNotBlank() }.distinct()
        val topicText = if (recentTopics.isEmpty()) "" else " Recent topics include ${recentTopics.joinToString(", ")}."
        return "I have ${entries.size} saved insights on-device, learned across Gemini ($g), Groq ($q), and OpenRouter ($o).$topicText"
    }

    /** Only explicitly shared likes and facts are sent as optional assistant context. */
    @Synchronized
    fun contextForAssistant(): String {
        val remembered = read("likes").map { "The user likes $it." } + read("notes")
        return remembered.takeLast(8).joinToString(" ").take(500)
    }

    @Synchronized
    fun clear() { prefs.edit().clear().apply() }

    private fun normalizeKey(text: String): String =
        text.trim().lowercase().replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim().take(100)

    private fun distillAnswer(answer: String): String {
        val clean = answer.trim().replace(Regex("\\s+"), " ")
        if (clean.length <= 280) return clean
        val sentences = clean.split(Regex("(?<=[.!?])\\s+"))
        val picked = StringBuilder()
        for (s in sentences) {
            if (picked.length + s.length + 1 > 280) break
            if (picked.isNotEmpty()) picked.append(' ')
            picked.append(s)
        }
        return if (picked.isNotEmpty()) picked.toString() else clean.take(280)
    }

    private fun contentTokens(text: String): Set<String> =
        normalizeKey(text).split(' ')
            .filter { it.length > 2 && it !in STOPWORDS }
            .toSet()

    private fun readLearned(): MutableList<JSONObject> = try {
        val array = JSONArray(prefs.getString("learned", "[]") ?: "[]")
        (0 until array.length()).mapNotNull { array.optJSONObject(it) }.toMutableList()
    } catch (_: Exception) { mutableListOf() }

    private fun writeLearned(entries: List<JSONObject>) {
        val array = JSONArray()
        entries.forEach(array::put)
        prefs.edit().putString("learned", array.toString()).apply()
    }

    private fun readProviderCounts(): JSONObject = try {
        JSONObject(prefs.getString("provider_counts", "{}") ?: "{}")
    } catch (_: Exception) { JSONObject() }

    private fun incrementProviderCount(provider: String) {
        val counts = readProviderCounts()
        counts.put(provider, counts.optInt(provider, 0) + 1)
        prefs.edit().putString("provider_counts", counts.toString()).apply()
    }

    private fun read(key: String): List<String> = try {
        val array = JSONArray(prefs.getString(key, "[]"))
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    } catch (_: Exception) { emptyList() }

    private fun write(key: String, values: List<String>) {
        val array = JSONArray()
        values.forEach(array::put)
        prefs.edit().putString(key, array.toString()).apply()
    }

    companion object {
        private const val MAX_LEARNED_ENTRIES = 60
        private val STOPWORDS = setOf(
            "the", "and", "for", "with", "that", "this", "from", "what", "whats", "how", "why",
            "who", "where", "when", "which", "can", "could", "does", "are", "you", "your",
            "about", "tell", "explain", "describe", "please", "into", "some", "have", "has"
        )
    }
}
