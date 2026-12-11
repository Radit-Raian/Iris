package com.iris.app

/** What the user said they like, and the everyday things that connect to each topic. */
object Interests {
    // Labels are the ones the object detector can produce, so a touch on them can be linked to a topic.
    val related = mapOf(
        "Art History" to listOf("book", "vase", "tv"),
        "Chemistry" to listOf("bottle", "cup", "bowl"),
        "Biology" to listOf("potted plant", "banana", "bird"),
        "Botany" to listOf("potted plant", "vase", "apple"),
        "Physics" to listOf("clock", "sports ball", "kite"),
        "Space" to listOf("clock", "tv", "cell phone"),
        "Music" to listOf("keyboard", "cell phone", "tv"),
        "History" to listOf("clock", "book", "vase"),
        "Food" to listOf("banana", "apple", "cup"),
        "Design" to listOf("chair", "laptop", "vase"),
        "Trains" to listOf("clock", "suitcase", "bench"),
        "Aviation" to listOf("kite", "bird", "umbrella"),
        "XR" to listOf("cell phone", "laptop", "tv")
    )

    /** The chosen topic that best explains [obj], or "" when none of them do. */
    fun topicFor(chosen: List<String>, obj: String): String =
        chosen.firstOrNull { related[it]?.contains(obj) == true } ?: ""

    fun natural(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        else -> items.dropLast(1).joinToString(", ") + " and " + items.last()
    }

    /** Spoken suggestion built from the chosen topics. */
    fun suggestion(chosen: List<String>): String {
        if (chosen.isEmpty()) return "Touch anything you're curious about, or tell me a topic you like."
        val things = chosen.flatMap { related[it] ?: emptyList() }.distinct().take(3)
        val lead = "Great picks: ${natural(chosen.take(3))}."
        return if (things.isEmpty()) "$lead Touch anything around you and I'll connect it to your topics. Or tell me anything else you're curious about."
        else "$lead Try touching ${natural(things)} and I'll connect it to your topics. Or tell me anything else you're curious about."
    }
}
