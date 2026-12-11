package com.iris.app

import android.content.Context

/** A city title is the best available location when a source photo has no GPS metadata. */
data class MemoryPlace(val name: String, val latitude: Double, val longitude: Double)

data class MemoryRegion(
    val id: String,
    val label: String,
    val aliases: List<String>,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Int,
    val places: List<MemoryPlace>,
    val locationNote: String
)

object MemorySamples {
    private val photoCaptions = mapOf(
        "bangkok.jpeg" to "City lights shimmer below on a night flight.\nGolden highways weave across the Bangkok skyline.",
        "bogura.jpg" to "A lively crowd gathers beneath colourful flags.\nWarm daylight fills an open square in Bogura.",
        "chattogram.jpg" to "Still water rests beneath a lush green canopy.\nA quiet lakeside pause in coastal Chattogram.",
        "chattogram_2.jpeg" to "A shaded path winds through dense greenery.\nFiltered sunlight falls across tall hillside trees.",
        "dhaka.jpg" to "A flower silhouette meets the evening sky.\nDusk settles softly over busy Dhaka streets.",
        "dhaka_2.jpg" to "The bright moon hangs over the city at night.\nRooftops glow quietly beneath clear evening air.",
        "hanoi.jpeg" to "A Hanoi food experience at a shared table.\nFresh local dishes bring everyone together.",
        "hanoi_2.jpeg" to "A glowing lantern warms the Hanoi evening.\nSoft amber light illuminates a quiet street corner.",
        "hanoi_3.jpeg" to "A bright garden opens to the clear blue sky.\nLush blooms frame a peaceful afternoon walk.",
        "moscow.jpg" to "A wide quiet field stretches under cloudy skies.\nCool northern air drifts across the open horizon.",
        "pabna.jpg" to "Bright flowers and palms line the quiet road.\nWarm afternoon light touches every green leaf.",
        "sirajganj.jpg" to "An old gate stands framed in black and white.\nTimeless stonework echoes years of local history.",
        "sochi.jpg" to "Tall palm trees rise above the sunny waterfront.\nBreezes roll in gently from the Black Sea coast.",
        "sylhet.jpg" to "The moon glows over a calm hillside skyline.\nNight settles gently across the Sylhet valley.",
        "sylhet_2.jpeg" to "Green branches reflect across mirror-still water.\nQuiet nature surrounds a tranquil Sylhet stream.",
        "moulovibazar.jpeg" to "A broad green landscape meets the winding river.\nOpen fields stretch toward distant misty hills.",
        "moulovibazar_2.jpeg" to "Floating lily pads cover a calm stretch of water.\nSoft reflections ripple in the quiet afternoon light.",
        "sharjah.jpeg" to "A calm waterfront opens into the evening sky.\nWarm lights shimmer along the Sharjah shoreline."
    )

    val regions = listOf(
        region("dhaka", "Dhaka, Bangladesh", listOf("dhaka", "dacca"), 23.803978, 90.436340, 7000),
        region("sylhet", "Sylhet, Bangladesh", listOf("sylhet"), 24.9000, 91.8670, 5000),
        region("bogura", "Bogura, Bangladesh", listOf("bogura", "bogra"), 24.850980, 89.371080, 5000),
        region("pabna", "Pabna, Bangladesh", listOf("pabna"), 24.0068, 89.2448, 5000),
        region("chattogram", "Chattogram, Bangladesh", listOf("chattogram", "chittagong"), 22.3569, 91.7832, 7000),
        region("sirajganj", "Sirajganj, Bangladesh", listOf("sirajganj", "serajganj"), 24.45771, 89.70802, 5000),
        region("moulvibazar", "Moulvibazar, Bangladesh", listOf("moulvibazar", "moulovibazar", "maulvibazar"), 24.48611, 91.77639, 5000),
        region("hanoi", "Hanoi, Vietnam", listOf("hanoi"), 21.0285, 105.8542, 6000),
        region("sharjah", "Sharjah, UAE", listOf("sharjah"), 25.3463, 55.4209, 6000),
        region("moscow", "Moscow, Russia", listOf("moscow", "moskva"), 55.7558, 37.6173, 7000),
        region("bangkok", "Bangkok, Thailand", listOf("bangkok"), 13.75398, 100.50144, 7000),
        region("sochi", "Sochi, Russia", listOf("sochi"), 43.58528, 39.72028, 6000)
    )

    private fun region(
        id: String, label: String, aliases: List<String>, latitude: Double, longitude: Double, radius: Int
    ) = MemoryRegion(
        id, label, aliases, latitude, longitude, radius,
        listOf(MemoryPlace("${label.substringBefore(',')} city area", latitude, longitude)),
        "City area from the photo title; exact capture coordinates are unavailable."
    )

    @Volatile
    private var bundledCache: List<Saved>? = null

    /** Load every packaged image, preserving each filename as its memory title. */
    fun bundled(context: Context): List<Saved> = bundledCache ?: synchronized(this) {
        bundledCache ?: context.assets.list("memories").orEmpty()
            .filter { it.endsWith(".jpg", true) || it.endsWith(".jpeg", true) || it.endsWith(".png", true) }
            .sorted()
            .map { file ->
                val title = file.substringBeforeLast('.').replace('_', ' ').split(Regex("\\s+"))
                    .joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }
                val region = regionForTitle(title)
                val body = photoCaptions[file.lowercase()] ?: "A moment captured while exploring ${region?.label ?: "somewhere new"}."
                Saved(bundledId(file), title, body, "asset:memories/$file")
            }.also { bundledCache = it }
    }

    fun captionFor(card: Saved): String {
        val filename = card.image.takeIf { it.startsWith("asset:") }?.substringAfterLast('/')
        photoCaptions[filename?.lowercase()]?.let { return it }
        val lines = card.body.trim()
            .replace(Regex("^${Regex.escape(card.name)}\\s*[·:–-]\\s*", RegexOption.IGNORE_CASE), "")
            .lineSequence().map { it.trim() }.filter { it.isNotBlank() }.take(2).toList()
        return if (lines.isNotEmpty()) lines.joinToString("\n").take(180)
        else "A moment from your saved memories.\nCaptured and kept on-device in IRIS."
    }

    private val searchFillers = setOf(
        "i", "me", "my", "mine", "we", "our", "you", "your", "want", "wanna", "would", "like",
        "could", "can", "let", "lets", "see", "view", "watch", "look", "check", "pull", "bring",
        "get", "give", "show", "find", "search", "open", "display", "take", "go", "navigate",
        "photo", "photos", "photoes", "picture", "pictures", "image", "images", "card", "cards",
        "memory", "memories", "folder", "collection", "trip", "trips", "travel", "visit",
        "the", "a", "an", "some", "those", "these", "this", "that", "any", "all", "previous",
        "saved", "save", "remember", "remembered", "about", "of", "from", "for", "in", "on",
        "at", "to", "into", "with", "please", "city", "place", "places", "region", "area", "up"
    )

    fun extractQueryTerms(raw: String): List<String> =
        normalize(raw).split(' ').filter { it.isNotBlank() && it !in searchFillers }

    fun search(context: Context, query: String): List<Saved> {
        val all = bundled(context)
        if (query.isBlank()) return all
        val words = extractQueryTerms(query)
        if (words.isEmpty()) return all
        val indexed = all.map { card ->
            val aliases = regionFor(card)?.aliases.orEmpty().joinToString(" ")
            card to normalize("${card.name} ${card.body} $aliases")
        }
        val exact = indexed.filter { (_, text) -> words.all { it in text } }.map { it.first }
        if (exact.isNotEmpty()) return exact
        return indexed
            .map { (card, text) -> card to words.count { it in text } }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    fun regionFor(card: Saved?): MemoryRegion? {
        if (card == null) return null
        return regionForTitle("${card.name} ${card.body}")
    }

    fun regionForQuery(query: String, cards: List<Saved>): MemoryRegion? =
        regionForTitle(query) ?: cards.firstNotNullOfOrNull(::regionFor)

    private fun regionForTitle(title: String): MemoryRegion? {
        val normalized = normalize(title)
        return regions.firstOrNull { region -> region.aliases.any { normalize(it) in normalized } }
    }

    private fun normalize(value: String): String = value.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun bundledId(filename: String): Long {
        var hash = 1_125_899_906_842_597L
        filename.lowercase().forEach { hash = hash * 31L + it.code }
        return -(hash and 0x3fff_ffff_ffff_ffffL) - 1L
    }
}
