package com.iris.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

/**
 * On-device persistent memory for:
 * - Conversational continuity across sessions
 * - Projects, goals, commitments, struggles, and preferences (searchable & editable)
 * - Observed object locations & scene snapshots (never fabricated)
 * - Cross-AI distilled insights across Gemini, Groq, and OpenRouter
 */
class InteractionMemory(context: Context) {
    data class MemoryEntry(
        val id: String,
        val category: String,
        val text: String,
        val ts: Long,
        val done: Boolean = false
    )

    data class SessionSnapshot(
        val lastSessionMs: Long,
        val opensToday: Int
    )

    private val prefs = context.getSharedPreferences("iri_interaction_memory", Context.MODE_PRIVATE)

    var companionMode: CompanionBrain.CompanionMode
        get() = try {
            CompanionBrain.CompanionMode.valueOf(
                prefs.getString("companion_mode", CompanionBrain.CompanionMode.COMPANION.name)
                    ?: CompanionBrain.CompanionMode.COMPANION.name
            )
        } catch (_: Exception) {
            CompanionBrain.CompanionMode.COMPANION
        }
        set(value) {
            prefs.edit().putString("companion_mode", value.name).apply()
        }

    var proactiveEnabled: Boolean
        get() = prefs.getBoolean("proactive_enabled", true)
        set(value) { prefs.edit().putBoolean("proactive_enabled", value).apply() }

    var quietHoursEnabled: Boolean
        get() = prefs.getBoolean("quiet_hours_enabled", true)
        set(value) { prefs.edit().putBoolean("quiet_hours_enabled", value).apply() }

    @Synchronized
    fun touchSession(nowMs: Long = System.currentTimeMillis()): SessionSnapshot {
        val prevTs = prefs.getLong("last_session_ts", 0L)
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val todayKey = "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.DAY_OF_YEAR)}"
        val lastDay = prefs.getString("last_session_day", "")
        val opensToday = if (lastDay == todayKey) prefs.getInt("opens_today", 0) + 1 else 1
        prefs.edit()
            .putLong("last_session_ts", nowMs)
            .putString("last_session_day", todayKey)
            .putInt("opens_today", opensToday)
            .apply()
        return SessionSnapshot(prevTs, opensToday)
    }

    @Synchronized
    fun saveConversationTurn(role: String, content: String) {
        val clean = content.trim().take(800)
        if (clean.isBlank()) return
        val turns = readJsonArray("conv_turns")
        turns.add(JSONObject().put("role", role).put("content", clean).put("ts", System.currentTimeMillis()))
        val kept = if (turns.size > MAX_PERSISTED_TURNS) turns.takeLast(MAX_PERSISTED_TURNS) else turns
        writeJsonArray("conv_turns", kept)
    }

    @Synchronized
    fun recentConversationTurns(limit: Int = 8): List<AiMessage> {
        val turns = readJsonArray("conv_turns").takeLast(limit)
        val result = turns.mapNotNull { obj ->
            val role = obj.optString("role")
            val content = obj.optString("content")
            if (role in setOf("user", "assistant") && content.isNotBlank()) AiMessage(role, content) else null
        }.toMutableList()
        while (result.firstOrNull()?.role == "assistant") result.removeAt(0)
        return result
    }

    @Synchronized
    fun handle(command: String): String? {
        val q = command.trim().trimEnd('.', '!', '?')
        val lower = q.lowercase()
        if (Regex("\\b(forget everything you remember|forget what you know about me|clear your memory)\\b").containsMatchIn(lower)) {
            clear()
            return "Done. I cleared the personal details, projects, and learned insights on this device."
        }

        // Forget / delete a specific item
        val forgetItem = Regex("^(?:forget|remove|delete)\\s+(?:that\\s+|about\\s+|my\\s+memory\\s+(?:of|about)\\s+)?(.+)$", RegexOption.IGNORE_CASE)
            .find(q)?.groupValues?.get(1)?.trim()
        if (!forgetItem.isNullOrBlank() && !Regex("\\b(card|this|that|topic|interest)\\b").containsMatchIn(forgetItem.lowercase())) {
            val removed = removeByQuery(forgetItem)
            if (removed > 0) return "Done. I removed $removed saved ${if (removed == 1) "memory" else "memories"} matching $forgetItem."
        }

        // Search memories
        val searchQuery = Regex("^(?:search(?: your)? memory(?: for)?|do you remember anything about|what do you remember about)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(q)?.groupValues?.get(1)?.trim()
        if (!searchQuery.isNullOrBlank() && searchQuery.lowercase() != "me") {
            val hits = searchMemories(searchQuery)
            return if (hits.isEmpty()) "I couldn't find anything in memory matching $searchQuery."
            else "Here's what I remember about $searchQuery: ${hits.take(4).joinToString("; ") { it.text }}."
        }

        if (Regex("\\b(what do you remember about me|what have you remembered about me|what do you know about me)\\b").containsMatchIn(lower)) {
            val entries = allMemoryEntries()
            return if (entries.isEmpty()) {
                "I haven't saved any personal details yet. Tell me what you're working on, what you like, or say 'remember that…'."
            } else {
                val summary = entries.takeLast(6).asReversed().joinToString("; ") {
                    if (it.category == "like") "you like ${it.text}" else it.text
                }
                "I remember $summary."
            }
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
            addEntry("like", like)
            return "Got it. I'll remember that you like $like."
        }
        val fact = Regex("^remember that\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(q)?.groupValues?.get(1)?.trim()
        if (!fact.isNullOrBlank()) {
            val notes = (read("notes").filterNot { it.equals(fact, true) } + fact).takeLast(20)
            write("notes", notes)
            addEntry("note", fact)
            return "I'll remember that."
        }

        // Explicit project / goal / commitment statements
        val goal = Regex("^(?:my goal is to|i want to finish|i need to finish|i promised myself i'd|i promised myself to|remind me to)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(q)?.groupValues?.get(1)?.trim()
        if (!goal.isNullOrBlank()) {
            addEntry("goal", goal)
            return "Noted. I'll keep '$goal' on your radar."
        }
        val project = Regex("^(?:i'm working on|i am working on|my current project is)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(q)?.groupValues?.get(1)?.trim()
        if (!project.isNullOrBlank()) {
            addEntry("project", project)
            return "Got it—keeping track of $project."
        }

        return null
    }

    /** Passively captures meaningful long-term context from natural conversation without interrupting. */
    @Synchronized
    fun autoCaptureFromUtterance(utterance: String) {
        val q = utterance.trim().trimEnd('.', '!', '?')
        if (q.length < 8) return
        val lower = q.lowercase()
        Regex("\\b(?:working on|building)\\s+([a-z0-9 ,'-]{4,60})").find(lower)?.groupValues?.get(1)?.trim()?.let {
            if (!it.contains("what") && !it.contains("?")) addEntry("project", it)
        }
        Regex("\\b(?:struggling with|stuck on|debugging)\\s+([a-z0-9 ,'-]{4,60})").find(lower)?.groupValues?.get(1)?.trim()?.let {
            addEntry("struggle", it)
        }
        Regex("\\b(?:decided to|going to stick with)\\s+([a-z0-9 ,'-]{4,60})").find(lower)?.groupValues?.get(1)?.trim()?.let {
            addEntry("decision", it)
        }
        if (Regex("\\b(finally fixed|fixed it|got it working|finished it)\\b").containsMatchIn(lower)) {
            markLatestDone("struggle")
        }
    }

    @Synchronized
    fun addEntry(category: String, text: String): MemoryEntry {
        val clean = text.trim().take(180)
        val entries = readStructuredEntries().toMutableList()
        entries.removeAll { it.category == category && it.text.equals(clean, true) }
        val entry = MemoryEntry(UUID.randomUUID().toString().take(8), category, clean, System.currentTimeMillis(), false)
        entries += entry
        val trimmed = if (entries.size > MAX_STRUCTURED_ENTRIES) entries.takeLast(MAX_STRUCTURED_ENTRIES) else entries
        writeStructuredEntries(trimmed)
        return entry
    }

    @Synchronized
    fun allMemoryEntries(): List<MemoryEntry> {
        val structured = readStructuredEntries().toMutableList()
        // Include legacy likes/notes if not already mirrored
        read("likes").forEach { like ->
            if (structured.none { it.category == "like" && it.text.equals(like, true) }) {
                structured += MemoryEntry("like_${like.hashCode()}", "like", like, 0L, false)
            }
        }
        read("notes").forEach { note ->
            if (structured.none { it.category == "note" && it.text.equals(note, true) }) {
                structured += MemoryEntry("note_${note.hashCode()}", "note", note, 0L, false)
            }
        }
        return structured
    }

    @Synchronized
    fun searchMemories(query: String): List<MemoryEntry> {
        val tokens = contentTokens(query)
        val rawLower = query.trim().lowercase()
        return allMemoryEntries().filter { entry ->
            val hay = "${entry.category} ${entry.text}".lowercase()
            hay.contains(rawLower) || (tokens.isNotEmpty() && tokens.any { it in hay })
        }
    }

    @Synchronized
    fun deleteMemoryEntry(id: String): Boolean {
        val entries = readStructuredEntries().toMutableList()
        val target = entries.firstOrNull { it.id == id }
        val removedStructured = entries.removeAll { it.id == id }
        if (removedStructured) writeStructuredEntries(entries)
        var removedLegacy = false
        if (target?.category == "like" || id.startsWith("like_")) {
            val likes = read("likes").filterNot {
                (target != null && it.equals(target.text, true)) || "like_${it.hashCode()}" == id
            }
            if (likes.size != read("likes").size) { write("likes", likes); removedLegacy = true }
        }
        if (target?.category == "note" || id.startsWith("note_")) {
            val notes = read("notes").filterNot {
                (target != null && it.equals(target.text, true)) || "note_${it.hashCode()}" == id
            }
            if (notes.size != read("notes").size) { write("notes", notes); removedLegacy = true }
        }
        return removedStructured || removedLegacy
    }

    @Synchronized
    private fun removeByQuery(query: String): Int {
        val matches = searchMemories(query)
        var count = 0
        matches.forEach { if (deleteMemoryEntry(it.id)) count++ }
        return count
    }

    @Synchronized
    private fun markLatestDone(category: String) {
        val entries = readStructuredEntries().toMutableList()
        val idx = entries.indexOfLast { it.category == category && !it.done }
        if (idx >= 0) {
            entries[idx] = entries[idx].copy(done = true)
            writeStructuredEntries(entries)
        }
    }

    @Synchronized
    fun activeProject(): String? = readStructuredEntries().lastOrNull { it.category == "project" && !it.done }?.text

    @Synchronized
    fun unfinishedGoal(): String? = readStructuredEntries().lastOrNull { it.category == "goal" && !it.done }?.text

    @Synchronized
    fun recentStruggle(): String? = readStructuredEntries().lastOrNull { it.category == "struggle" }?.text

    @Synchronized
    fun recentTopics(limit: Int = 4): List<String> = read("recent").takeLast(limit).asReversed().distinct()

    /** Records observed objects and co-occurring context (strictly from real camera detections). */
    @Synchronized
    fun observeScene(visibleObjects: List<String>, nowMs: Long = System.currentTimeMillis()) {
        val clean = visibleObjects.map { it.trim().lowercase() }.filter { it.isNotBlank() && it != "person" }.distinct()
        if (clean.isEmpty()) return

        val places = readObjectPlaces()
        for (obj in clean) {
            val nearby = clean.filter { it != obj }.take(3)
            places.put(
                obj,
                JSONObject()
                    .put("ts", nowMs)
                    .put("near", JSONArray(nearby))
            )
        }
        prefs.edit().putString("object_places", places.toString()).apply()

        val prev = read("current_scene")
        if (prev.toSet() != clean.toSet()) {
            if (prev.isNotEmpty()) write("previous_scene", prev)
            write("current_scene", clean.take(10))
        }
    }

    @Synchronized
    fun setLookingFor(item: String?) {
        prefs.edit().putString("looking_for", item?.trim()?.lowercase().orEmpty()).apply()
    }

    @Synchronized
    fun getLookingFor(): String? = prefs.getString("looking_for", "")?.takeIf { it.isNotBlank() }

    @Synchronized
    fun whereIs(objectQuery: String, currentlyVisible: List<String>, nowMs: Long = System.currentTimeMillis()): String {
        val needle = objectQuery.trim().lowercase()
            .removePrefix("my ").removePrefix("the ").removePrefix("a ").removePrefix("an ").trim()
        if (needle.isBlank()) return "What are you looking for?"

        val visibleMatch = currentlyVisible.firstOrNull {
            val c = it.lowercase()
            c == needle || c.contains(needle) || needle.contains(c)
        }
        if (visibleMatch != null) {
            setLookingFor(null)
            return "Your $visibleMatch is right in front of the camera now."
        }

        val places = readObjectPlaces()
        val key = places.keys().asSequence().firstOrNull {
            it == needle || it.contains(needle) || needle.contains(it)
        }
        if (key != null) {
            val info = places.optJSONObject(key)
            val ts = info?.optLong("ts") ?: 0L
            val nearArr = info?.optJSONArray("near")
            val nearList = if (nearArr != null) (0 until nearArr.length()).mapNotNull { nearArr.optString(it).takeIf(String::isNotBlank) } else emptyList()
            val nearText = if (nearList.isNotEmpty()) " next to your ${nearList.joinToString(" and ")}" else ""
            val ageText = formatRelativeTime(nowMs - ts)
            setLookingFor(needle)
            return "I last saw your $key$nearText$ageText."
        }

        setLookingFor(needle)
        return "I haven't spotted your $needle yet, but I'll let you know if it comes into view."
    }

    @Synchronized
    fun whatChanged(currentlyVisible: List<String>): String {
        val previous = read("previous_scene").ifEmpty { read("current_scene") }
        return CompanionBrain.describeWorldChange(previous, currentlyVisible)
    }

    @Synchronized
    fun worldMemorySummary(): String {
        val places = readObjectPlaces()
        val keys = places.keys().asSequence().toList().takeLast(5)
        if (keys.isEmpty()) return ""
        val items = keys.mapNotNull { k ->
            val near = places.optJSONObject(k)?.optJSONArray("near")
            val firstNear = near?.optString(0)?.takeIf { it.isNotBlank() }
            if (firstNear != null) "$k near $firstNear" else k
        }
        return "Recently seen objects: ${items.joinToString(", ")}."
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

    /** Only explicitly shared likes, notes, projects, and goals are sent as optional assistant context. */
    @Synchronized
    fun contextForAssistant(): String {
        val likes = read("likes").map { "User likes $it." }
        val notes = read("notes")
        val structured = readStructuredEntries().filter { !it.done && it.category in setOf("project", "goal", "decision", "struggle") }
            .takeLast(5)
            .map { "${it.category}: ${it.text}." }
        return (likes + notes + structured).distinct().takeLast(8).joinToString(" ").take(520)
    }

    @Synchronized
    fun clear() {
        val modeBackup = companionMode
        val proactiveBackup = proactiveEnabled
        val quietBackup = quietHoursEnabled
        prefs.edit().clear().apply()
        companionMode = modeBackup
        proactiveEnabled = proactiveBackup
        quietHoursEnabled = quietBackup
    }

    private fun formatRelativeTime(diffMs: Long): String {
        if (diffMs <= 0L) return ""
        val minutes = diffMs / 60_000L
        return when {
            minutes < 2 -> " just a moment ago"
            minutes < 60 -> " about $minutes minutes ago"
            minutes < 1440 -> " about ${minutes / 60} hours ago"
            else -> " earlier"
        }
    }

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

    private fun readStructuredEntries(): List<MemoryEntry> =
        readJsonArray("structured_entries").mapNotNull { obj ->
            val id = obj.optString("id")
            val cat = obj.optString("cat")
            val text = obj.optString("text")
            if (id.isBlank() || text.isBlank()) null
            else MemoryEntry(id, cat, text, obj.optLong("ts"), obj.optBoolean("done", false))
        }

    private fun writeStructuredEntries(entries: List<MemoryEntry>) {
        val list = entries.map { e ->
            JSONObject().put("id", e.id).put("cat", e.category).put("text", e.text).put("ts", e.ts).put("done", e.done)
        }
        writeJsonArray("structured_entries", list)
    }

    private fun readObjectPlaces(): JSONObject = try {
        JSONObject(prefs.getString("object_places", "{}") ?: "{}")
    } catch (_: Exception) { JSONObject() }

    private fun readJsonArray(key: String): MutableList<JSONObject> = try {
        val array = JSONArray(prefs.getString(key, "[]") ?: "[]")
        (0 until array.length()).mapNotNull { array.optJSONObject(it) }.toMutableList()
    } catch (_: Exception) { mutableListOf() }

    private fun writeJsonArray(key: String, items: List<JSONObject>) {
        val array = JSONArray()
        items.forEach(array::put)
        prefs.edit().putString(key, array.toString()).apply()
    }

    private fun readLearned(): MutableList<JSONObject> = readJsonArray("learned")

    private fun writeLearned(entries: List<JSONObject>) = writeJsonArray("learned", entries)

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
        private const val MAX_STRUCTURED_ENTRIES = 45
        private const val MAX_PERSISTED_TURNS = 10
        private val STOPWORDS = setOf(
            "the", "and", "for", "with", "that", "this", "from", "what", "whats", "how", "why",
            "who", "where", "when", "which", "can", "could", "does", "are", "you", "your",
            "about", "tell", "explain", "describe", "please", "into", "some", "have", "has"
        )
    }
}
