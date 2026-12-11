package com.iris.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.util.Log
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

data class NearbyPlace(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val metres: Float,
    val imageUrl: String? = null,
    val wikiHint: String? = null
)
data class NearbySearchResult(
    val latitude: Double,
    val longitude: Double,
    val places: List<NearbyPlace>,
    val radiusMeters: Int = 1000,
    val label: String = ""
)

/**
 * Parses a distance the user names for a wider place search — "5 kilometres",
 * "2.5 km", "two point five kilometres", "500 metres" — instead of offering a
 * fixed set of options. Pure Kotlin/JVM so it can be verified directly.
 * A bare number (only accepted when [allowBare], i.e. Iri just asked "how far?")
 * is read as kilometres below 100 and metres above, matching how people answer.
 * Returns metres, or null when no distance was spoken.
 */
object DistanceParser {
    private val wordNumbers = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18,
        "nineteen" to 19, "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90, "hundred" to 100
    )
    private val wordsByLength = wordNumbers.keys.sortedByDescending { it.length }.joinToString("|")
    private val digitWords = wordNumbers.filterValues { it <= 9 }.keys.sortedByDescending { it.length }.joinToString("|")
    private val unit = "(km|kilometres?|kilometers?|metres?|meters?|m)"

    fun parse(raw: String, allowBare: Boolean): Int? {
        val text = raw.lowercase()
            .replace('-', ' ')
            .replace(",", "")
            .replace(Regex("\\b(?:one|a)\\s+hundred\\b"), "hundred")
        fun toMetres(value: Double, unitText: String): Int? {
            if (value <= 0.0) return null
            val metres = if (unitText.startsWith("k")) value * 1000.0 else value
            return Math.round(metres).toInt()
        }
        // "2.5 kilometres" / "500 metres"
        Regex("\\b(\\d+(?:\\.\\d+)?)\\s*$unit\\b").find(text)?.let { m ->
            return toMetres(m.groupValues[1].toDouble(), m.groupValues[2])
        }
        // "two point five kilometres"
        Regex("\\b($wordsByLength)\\s+point\\s+($digitWords)\\s*$unit\\b").find(text)?.let { m ->
            val whole = wordNumbers[m.groupValues[1]] ?: return@let
            val fraction = wordNumbers[m.groupValues[2]] ?: return@let
            return toMetres(whole + fraction / 10.0, m.groupValues[3])
        }
        // "five kilometres" / "ten km"
        Regex("\\b($wordsByLength)\\s*$unit\\b").find(text)?.let { m ->
            val value = wordNumbers[m.groupValues[1]] ?: return@let
            return toMetres(value.toDouble(), m.groupValues[2])
        }
        if (!allowBare) return null
        // Bare answer to "how far should I search?": "5" = 5 km, "500" = 500 m.
        Regex("\\b(\\d+(?:\\.\\d+)?)\\b").find(text)?.let { m ->
            val value = m.groupValues[1].toDouble()
            return if (value >= 100.0) toMetres(value, "m") else toMetres(value, "km")
        }
        Regex("\\b($wordsByLength)\\b").find(text)?.let { m ->
            val value = wordNumbers[m.groupValues[1]] ?: return null
            return toMetres(value.toDouble(), "km")
        }
        return null
    }
}

/** Iri's personality, the clock, and real places around the user. */
class Guide(private val activity: Activity,
            private val say: (String) -> Unit,
            private val withLocation: (() -> Unit) -> Unit,
            private val onPlacesFound: (NearbySearchResult) -> Unit = {},
            private val onPlacesSearchStarted: () -> Unit = {},
            private val onExplorePrompt: () -> Unit = {},
            private val onExplorePromptDismissed: () -> Unit = {}) {

    private class Kind(val words: String, val label: String, val filters: List<String>, val photonTags: List<String>)

    private val net = Executors.newSingleThreadExecutor()
    @Volatile private var closed = false
    private val locationHandler = Handler(Looper.getMainLooper())
    private var locationManager: LocationManager? = null
    private var locationListener: LocationListener? = null
    private var locationTimeout: Runnable? = null
    private var awaitingPlaceKind = false
    private class WiderSearch(
        val label: String, val filters: List<String>, val travel: Boolean,
        val photonTags: List<String>, val radiusMeters: Int, val hasResults: Boolean
    )
    private var widerSearch: WiderSearch? = null
    private var awaitingWiderDistance = false
    // Widest radius Iri will search on a wider-search follow-up.
    private val maxWiderMeters = 100_000
    private val kinds = listOf(
        Kind("hotels?|hostels?|guest ?house", "hotels", listOf("[tourism~\"^(hotel|hostel|guest_house)$\"]"), listOf("tourism:hotel", "tourism:hostel", "tourism:guest_house")),
        Kind("restaurants?|food|eat|lunch|dinner", "restaurants", listOf("[amenity=restaurant]", "[amenity=fast_food]"), listOf("amenity:restaurant", "amenity:fast_food")),
        Kind("cafes?|coffee|tea", "cafes", listOf("[amenity=cafe]"), listOf("amenity:cafe")),
        Kind("hospitals?|clinics?|doctors?|medical|healthcare", "hospitals", listOf("[amenity=hospital]", "[amenity=clinic]", "[healthcare=hospital]", "[healthcare=clinic]"), listOf("amenity:hospital", "amenity:clinic", "healthcare:hospital", "healthcare:clinic")),
        Kind("pharmacy|pharmacies|medicine|chemist", "pharmacies", listOf("[amenity=pharmacy]", "[shop=chemist]"), listOf("amenity:pharmacy", "shop:chemist")),
        Kind("atms?|banks?", "banks and ATMs", listOf("[amenity=atm]", "[amenity=bank]"), listOf("amenity:atm", "amenity:bank")),
        Kind("mosques?|masjid", "mosques", listOf("[amenity=place_of_worship][religion=muslim]"), listOf("amenity:place_of_worship")),
        Kind("parks?", "parks", listOf("[leisure=park]"), listOf("leisure:park")),
        Kind("museums?", "museums", listOf("[tourism=museum]"), listOf("tourism:museum")),
        Kind("schools?", "schools", listOf("[amenity=school]", "[education=school]"), listOf("amenity:school", "education:school")),
        Kind("colleges?", "colleges", listOf("[amenity=college]", "[education=college]"), listOf("amenity:college", "education:college")),
        Kind("universit(?:y|ies)|unis?", "universities", listOf("[amenity=university]", "[education=university]"), listOf("amenity:university", "education:university")),
        Kind(
            "tourist spots?|tourist places?|tourist attractions?|tourist destinations?|attractions?|sightseeing|viewpoints?|landmarks?|monuments?|historic places?|heritage sites?",
            "tourist spots",
            listOf(
                "[tourism~\"^(attraction|museum|viewpoint|gallery|zoo|theme_park)$\"][name]",
                "[historic~\"^(monument|memorial|fort|castle|palace|ruins|archaeological_site)$\"][name]",
                "[natural~\"^(waterfall|beach|peak)$\"][name]"
            ),
            listOf(
                "tourism:attraction", "tourism:museum", "historic:monument",
                "historic:memorial", "historic:fort", "historic:castle",
                "historic:palace", "historic:archaeological_site", "tourism:viewpoint",
                "tourism:gallery", "tourism:zoo", "tourism:theme_park"
            )
        ),
        Kind("police", "police stations", listOf("[amenity=police]"), listOf("amenity:police")),
        Kind("super ?shops?|supermarkets?|grocer(?:y|ies)|shops?|market|mall", "shops", listOf("[shop]"), listOf("shop:supermarket", "shop:convenience", "shop:department_store", "shop:mall", "shop:grocery", "shop:general"))
    )

    /** True if this was a question for the guide. [q] is lower case. */
    fun handle(q: String): Boolean {
        fun has(pattern: String) = Regex("\\b($pattern)\\b").containsMatchIn(q)
        if (has("cards?")) return false

        // Wider-search follow-up: Iri never names preset distances — the user says
        // how far to search ("5 kilometres", "500 metres", "yes, 2.5 km", or just
        // "yes" and then a distance). This also fires after a search that found
        // nothing (e.g. tourist spots within 1 km), not only after a successful one.
        widerSearch?.let { request ->
            val accepted = has("yes|yeah|yep|sure|okay|ok|go ahead|search farther|search further|search wider|wider area|farther|further")
            val bareAnswer = Regex("^\\s*(?:maybe|around|about)?\\s*(?:\\d+(?:\\.\\d+)?|[a-z]+)\\s*$").matches(q)
            val parsed = DistanceParser.parse(q, awaitingWiderDistance || accepted || bareAnswer)
            if (parsed != null) {
                if (parsed <= request.radiusMeters) {
                    awaitingWiderDistance = true
                    say("That's not wider than the ${radiusText(request.radiusMeters)} I've already searched. How far should I search?")
                    return true
                }
                widerSearch = null
                awaitingWiderDistance = false
                withLocation {
                    search(request.label, request.filters,
                        parsed.coerceAtMost(maxWiderMeters), request.travel, request.photonTags)
                }
                return true
            }
            val wantsNewKind = kinds.any { has(it.words) } &&
                has("near|nearest|nearby|closest|around|find|where|explore|show")
            if (!wantsNewKind) {
                if (has("no|nope|no thanks|not now|not right now|never mind|that's enough|that is enough|stay here")) {
                    widerSearch = null
                    awaitingWiderDistance = false
                    if (request.hasResults) {
                        say("Okay. We'll keep this search area.")
                    } else {
                        awaitingPlaceKind = true
                        onExplorePrompt()
                        say("Okay. What else would you like to explore? Restaurants, cafes, shops, hospitals, schools, colleges, universities, parks, and tourist spots all work.")
                    }
                    return true
                }
                if (accepted) {
                    awaitingWiderDistance = true
                    say("How far should I search?")
                    return true
                }
                if (awaitingWiderDistance) {
                    say("How far should I search? Tell me a distance in kilometres or metres, or say no.")
                    return true
                }
            }
            // A different request entirely: drop the stale wider offer and let the
            // normal handling below deal with this utterance.
            widerSearch = null
            awaitingWiderDistance = false
        }

        if (awaitingPlaceKind) {
            if (Regex("^\\s*(?:open|show|go to|back to)?\\s*home(?:\\s*screen)?\\s*$").matches(q)) {
                cancelPlacePrompt()
                say("Back at home. Point at an object and tap it to make a card.")
                return true
            }
            if (has("cancel|never mind|nevermind|go back|stop")) {
                cancelPlacePrompt()
                say("Okay. We can explore places whenever you're ready.")
                return true
            }
            val promptRadius = DistanceParser.parse(q, allowBare = false)?.coerceIn(100, maxWiderMeters) ?: 1000
            val requestedKind = kinds.firstOrNull { has(it.words) }
            if (requestedKind != null) {
                awaitingPlaceKind = false
                withLocation { search(requestedKind.label, requestedKind.filters, promptRadius, false, requestedKind.photonTags) }
                return true
            }
            if (has("okay|ok|sure|anything|whatever|i don't know|i do not know|no|cancel")) {
                say("What would you like to explore? Try restaurants, shops, hospitals, schools, universities, or parks.")
                return true
            }
            val category = q.trim().removePrefix("iri").trim().take(48)
            val safe = category.replace(Regex("[^\\p{L}\\p{N} '-]"), " ").trim()
            if (safe.isNotBlank()) {
                awaitingPlaceKind = false
                val nameFilter = safe.replace("\"", "")
                withLocation { search(safe, listOf("[name~\"$nameFilter\",i]"), promptRadius, false) }
            } else say("What would you like to explore? Try restaurants, shops, hospitals, schools, or parks.")
            return true
        }
        val wordCount = q.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.size
        val pureGreeting = Regex("^(?:hi|hello|hey|good morning|good afternoon|good evening)(?:\\s+(?:iri|there))?$")
            .matches(q.trim().trimEnd('.', '!', '?'))
        val hasConversationalIntent = has("coffee|tea|cup|hungry|food|eat|drink|make|brew|cafe|restaurant|pharmacy|medicine|park|shop")
        val reply = when {
            !hasConversationalIntent && has("who are you|your name|what are you|introduce yourself") ->
                "I'm Iri, the voice of IRIS. I'm named after the iris, the flower and the part of your eye. " +
                "I help you look closely at the world: what things are, where you are and where to go next."
            !hasConversationalIntent && has("who made you|who created you|who built you") ->
                "I was built as part of Project IRIS, an Android app that sees through your camera."
            !hasConversationalIntent && has("what can you do|what can iri do|what are your features|what is your features|what are its features|what is its features|" +
                "what features do you have|what features does iri have|what are your capabilities|what is your capability|" +
                "what can i ask you|tell me your features|tell me about your features|help me out|your features|its features|your capabilities") ->
                "I can identify what you see, explore how objects work, save and find your cards, tell the time, " +
                "read printed text and common equations, find places near you and suggest somewhere to visit today."
            wordCount <= 4 && has("how are you") -> "Curious, as always. What shall we discover?"
            !hasConversationalIntent && has("are you human|are you real") -> "No, I'm a program on your phone, but I do enjoy your questions."
            wordCount <= 4 && has("thank you|thanks") -> "You're welcome."
            pureGreeting -> Assistant.timeAwareHello()
            wordCount <= 5 && has("joke") -> "Why did the photon travel without luggage? Because it was travelling light."
            has("what time|the time") -> "It is " + now("h:mm a") + "."
            has("what day|date|today's day") && !has("travel|visit|go") -> "Today is " + now("EEEE, d MMMM yyyy") + "."
            else -> null
        }
        if (reply != null) { say(reply); return true }

        if (Regex("\\b(i want to explore|i would like to explore|i'd like to explore|let me explore|lets? explore|can we explore|explore|show me|find|discover)\\b.*\\b(places|somewhere|some places|nearby places)\\b|\\bexplore some places\\b")
                .containsMatchIn(q)) {
            awaitingPlaceKind = true
            onExplorePrompt()
            say("What would you like to explore? Restaurants, cafes, shops, hospitals, schools, colleges, universities, parks, and tourist spots all work.")
            return true
        }

        if (has("where am i|my location")) { withLocation { whereAmI() }; return true }

        val explicitRadius = DistanceParser.parse(q, allowBare = false)?.coerceIn(100, maxWiderMeters)
        val kind = kinds.firstOrNull { has(it.words) }
        val wantsPlaceNavigation = has("near|nearest|nearby|closest|around|find|where") ||
            (has("go to|take me to") && !has("how to|make|brew|recipe")) ||
            explicitRadius != null
        if (kind != null && wantsPlaceNavigation) {
            withLocation { search(kind.label, kind.filters, explicitRadius ?: 1000, false, kind.photonTags) }
            return true
        }
        if (has("near|nearest|nearby|closest|around")) {
            val category = q
                .replace(Regex("\\b(?:within|in|for|up to)?\\s*\\d+(?:\\.\\d+)?\\s*(?:km|kilometres?|kilometers?|metres?|meters?|m)\\b"), " ")
                .replace(Regex("\\b(find|show|me|near|nearest|nearby|closest|around|the|any|are|is|there|place|places|my|within)\\b"), " ")
                .replace(Regex("\\s+"), " ").trim()
            if (category.isNotBlank()) { searchNearby(category, explicitRadius ?: 1000); return true }
        }
        if (has("where can i go|where should i go|places to go|places to visit|sightseeing") ||
            (has("travel|visit|trip") && has("near|nearby|around|today|recommend|suggest|here|where"))) {
            withLocation {
                search("places to visit", listOf(
                    "[tourism~\"^(attraction|museum|viewpoint|zoo|theme_park|gallery)$\"]",
                    "[leisure=park][name]", "[historic~\"^(monument|fort|castle|palace|ruins)$\"]"),
                    explicitRadius ?: 12000, true)
            }
            return true
        }
        return false
    }

    /** Nearby search entry used by Explore; known categories use typed OSM tags. */
    fun beginExplorePrompt() {
        widerSearch = null
        awaitingWiderDistance = false
        awaitingPlaceKind = true
        onExplorePrompt()
        say("What would you like to explore? Restaurants, cafes, shops, hospitals, schools, colleges, universities, parks, and tourist spots all work.")
    }

    fun searchNearby(query: String, radius: Int = 1000) {
        val clean = query.trim().take(64)
        if (clean.isBlank()) return say("Tell me what kind of place you want to find.")
        val targetRadius = radius.coerceIn(100, maxWiderMeters)
        val kind = kinds.firstOrNull { Regex("\\b(${it.words})\\b", RegexOption.IGNORE_CASE).containsMatchIn(clean) }
        withLocation {
            if (kind != null) {
                search(kind.label, kind.filters, targetRadius, false, kind.photonTags)
            } else {
                val safe = clean.replace(Regex("[^\\p{L}\\p{N} '-]"), " ").replace(Regex("\\s+"), " ").trim()
                if (safe.isBlank()) say("I couldn't understand that place search.")
                else {
                    val regexName = safe.replace("\"", "")
                    search(safe, listOf("[name~\"$regexName\",i]"), targetRadius, false)
                }
            }
        }
    }

    /** Clears any pending Explore voice prompt state when switching to another tab. */
    fun clearPendingPrompt() {
        awaitingPlaceKind = false
        widerSearch = null
        awaitingWiderDistance = false
    }

    fun cancelPlacePrompt() {
        clearPendingPrompt()
        onExplorePromptDismissed()
    }

    private fun now(pattern: String) = SimpleDateFormat(pattern, Locale.US).format(Date())

    private fun ui(block: () -> Unit) = activity.runOnUiThread { if (!closed) block() }

    fun close() {
        closed = true
        locationTimeout?.let(locationHandler::removeCallbacks)
        try { locationListener?.let { locationManager?.removeUpdates(it) } } catch (_: Exception) {}
        locationListener = null
        locationManager = null
        net.shutdownNow()
    }

    /** Gets a fresh position. The caller has already obtained permission. */
    @SuppressLint("MissingPermission")
    private fun locate(done: (Location) -> Unit) {
        if (closed) return
        val manager = activity.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = manager.getProviders(true)
        val last = providers.mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.time }
        if (last != null && System.currentTimeMillis() - last.time < 120000) return done(last)
        if (providers.none { it != LocationManager.PASSIVE_PROVIDER })
            return say("Please turn on location on your phone.")

        say("Finding where you are.")
        locationManager = manager
        var finished = false
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (finished || closed) return
                finished = true
                manager.removeUpdates(this)
                locationListener = null
                locationTimeout?.let(locationHandler::removeCallbacks)
                done(location)
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        try {
            providers.filter { it != LocationManager.PASSIVE_PROVIDER }
                .forEach { manager.requestLocationUpdates(it, 1000L, 5f, listener) }
        } catch (_: SecurityException) {
            try { manager.removeUpdates(listener) } catch (_: Exception) {}
            say("Location permission is no longer available. Please allow it and try again.")
            return
        }
        locationListener = listener
        locationTimeout = Runnable {
            if (!finished) {
                finished = true
                manager.removeUpdates(listener)
                locationListener = null
                if (!closed) {
                    if (last != null) done(last) else say("I couldn't get your location. Try near a window.")
                }
            }
        }
        locationHandler.postDelayed(locationTimeout!!, 12000)
    }

    private fun whereAmI() = locate { here ->
        net.execute {
            val address = try {
                @Suppress("DEPRECATION")
                Geocoder(activity, Locale.US).getFromLocation(here.latitude, here.longitude, 1)
                    ?.firstOrNull()?.getAddressLine(0)
            } catch (e: Exception) { null }
            ui {
                say(if (address != null) "You are near $address."
                    else "You are at %.4f, %.4f.".format(here.latitude, here.longitude))
            }
        }
    }

    private fun fetch(url: String, post: String? = null): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            // Overpass often takes longer for a multi-category travel search.
            c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "IRIS Android app (https://github.com/Radit-Raian/Iris)")
            if (post != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                c.outputStream.use { it.write(post.toByteArray()) }
            }
            val response = if (c.responseCode in 200..299) c.inputStream else c.errorStream
            val body = response?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            return body
        } finally {
            c.disconnect()
        }
    }

    private fun weather(here: Location): String = try {
        val now = JSONObject(fetch("https://api.open-meteo.com/v1/forecast?latitude=${here.latitude}" +
            "&longitude=${here.longitude}&current=temperature_2m,weather_code")).getJSONObject("current")
        val sky = when (now.getInt("weather_code")) {
            0 -> "clear"; 1, 2, 3 -> "partly cloudy"; 45, 48 -> "foggy"
            in 51..67, in 80..82 -> "rainy"; in 95..99 -> "stormy"; else -> "mixed"
        }
        "It is ${now.getDouble("temperature_2m").toInt()} degrees and $sky. "
    } catch (e: Exception) { "" }

    private fun photoUrl(tags: JSONObject?): String? {
        if (tags == null) return null
        val direct = tags.optString("image").trim()
        if (direct.startsWith("https://")) return direct
        val commons = tags.optString("wikimedia_commons").trim()
        if (commons.startsWith("File:", ignoreCase = true)) {
            val filename = URLEncoder.encode(commons.substringAfter(':'), "UTF-8").replace("+", "%20")
            return "https://commons.wikimedia.org/wiki/Special:FilePath/$filename?width=720"
        }
        return null
    }

    private fun wikiHint(tags: JSONObject?): String? {
        if (tags == null) return null
        val wikipedia = tags.optString("wikipedia").trim()
        if (wikipedia.isNotEmpty()) {
            return if (':' in wikipedia) "wp:$wikipedia" else "wp:en:$wikipedia"
        }
        val wikidata = tags.optString("wikidata").trim()
        if (wikidata.startsWith("Q")) return "wd:$wikidata"
        return null
    }

    /** Fast SPARQL lookup for tourist landmarks across wide radii (up to 100 km), returning Commons P18 photos. */
    private fun findWikidataTouristSpots(radius: Int, here: Location): List<NearbyPlace>? {
        val radiusKm = kotlin.math.ceil(radius / 1000.0).toInt().coerceIn(1, 100)
        val sparql = """
            SELECT DISTINCT ?place ?placeLabel ?coord ?image WHERE {
              SERVICE wikibase:around {
                ?place wdt:P625 ?coord .
                bd:serviceParam wikibase:center "Point(${here.longitude} ${here.latitude})"^^geo:wktLiteral .
                bd:serviceParam wikibase:radius "$radiusKm" .
              }
              VALUES ?type {
                wd:Q570116 wd:Q33506 wd:Q4989906 wd:Q839954 wd:Q23413
                wd:Q57821 wd:Q16560 wd:Q43501 wd:Q22698 wd:Q751876
                wd:Q2065736 wd:Q5003624 wd:Q34038 wd:Q40080
              }
              ?place wdt:P31 ?type .
              OPTIONAL { ?place wdt:P18 ?image . }
              SERVICE wikibase:label { bd:serviceParam wikibase:language "en". }
            } LIMIT 40
        """.trimIndent()
        return try {
            val url = "https://query.wikidata.org/sparql?format=json&query=" + URLEncoder.encode(sparql, "UTF-8")
            val c = URL(url).openConnection() as HttpURLConnection
            val raw = try {
                c.connectTimeout = 8000
                c.readTimeout = 15000
                c.setRequestProperty("User-Agent", "IRIS Android app (https://github.com/Radit-Raian/Iris)")
                c.setRequestProperty("Accept", "application/sparql-results+json")
                if (c.responseCode !in 200..299) return null
                c.inputStream.bufferedReader().use { it.readText() }
            } finally {
                c.disconnect()
            }
            val bindings = JSONObject(raw).getJSONObject("results").getJSONArray("bindings")
            val coordRegex = Regex("Point\\(([+-]?\\d+(?:\\.\\d+)?)\\s+([+-]?\\d+(?:\\.\\d+)?)\\)")
            val places = (0 until bindings.length()).mapNotNull { i ->
                val row = bindings.getJSONObject(i)
                val name = row.optJSONObject("placeLabel")?.optString("value")?.trim().orEmpty()
                if (name.isEmpty() || Regex("^Q\\d+$").matches(name)) return@mapNotNull null
                val coordText = row.optJSONObject("coord")?.optString("value").orEmpty()
                val match = coordRegex.find(coordText) ?: return@mapNotNull null
                val lon = match.groupValues[1].toDoubleOrNull() ?: return@mapNotNull null
                val lat = match.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null
                val distance = FloatArray(1)
                Location.distanceBetween(here.latitude, here.longitude, lat, lon, distance)
                if (distance[0] > radius) return@mapNotNull null
                val rawImg = row.optJSONObject("image")?.optString("value")?.trim().orEmpty()
                val imageUrl = rawImg.takeIf {
                    it.isNotEmpty() && !it.endsWith(".svg", true) && !it.endsWith(".pdf", true)
                }?.replaceFirst("http://", "https://")?.let { "$it?width=720" }
                val qid = row.optJSONObject("place")?.optString("value")?.substringAfterLast('/')
                    ?.takeIf { it.startsWith("Q") }
                NearbyPlace(name, lat, lon, distance[0], imageUrl, qid?.let { "wd:$it" })
            }
            selectSpreadPlaces(places, radius).ifEmpty { null }
        } catch (e: Exception) {
            Log.w("IRIS-Places", "Wikidata tourist lookup failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Keep the closest places for the floating cards and sample across the wider radius so pins fill the map. */
    private fun selectSpreadPlaces(raw: List<NearbyPlace>, radius: Int): List<NearbyPlace> {
        val sorted = raw.sortedBy { it.metres }.distinctBy { it.name }
        if (sorted.size <= 12) return sorted
        if (radius <= 1000) return sorted.take(10)
        val picked = ArrayList<NearbyPlace>(12)
        picked.addAll(sorted.take(4))
        val rest = sorted.drop(4)
        val extra = 8
        for (i in 0 until extra) {
            val idx = ((i + 0.5) * rest.size / extra).toInt().coerceIn(0, rest.lastIndex)
            val candidate = rest[idx]
            if (picked.none { it.name == candidate.name }) picked.add(candidate)
        }
        return picked.sortedBy { it.metres }
    }

    /** Public Overpass instances can be busy; try independent instances before reporting failure. */
    private fun findPlaces(query: String, here: Location, radius: Int): List<NearbyPlace>? {
        val endpoints = listOf(
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
            "https://overpass-api.de/api/interpreter",
            "https://overpass.private.coffee/api/interpreter"
        )
        for (endpoint in endpoints) {
            try {
                val items = JSONObject(fetch(endpoint, "data=" + URLEncoder.encode(query, "UTF-8")))
                    .getJSONArray("elements")
                val results = (0 until items.length()).mapNotNull { i ->
                    val e = items.getJSONObject(i)
                    val tags = e.optJSONObject("tags") ?: return@mapNotNull null
                    val name = tags.optString("name:en").ifBlank { tags.optString("name") }
                    if (name.isBlank()) return@mapNotNull null
                    val spot = e.optJSONObject("center") ?: e
                    val lat = spot.optDouble("lat", Double.NaN)
                    val lon = spot.optDouble("lon", Double.NaN)
                    if (!lat.isFinite() || !lon.isFinite()) return@mapNotNull null
                    val distance = FloatArray(1)
                    Location.distanceBetween(here.latitude, here.longitude, lat, lon, distance)
                    if (distance[0] > radius * 1.05f) return@mapNotNull null
                    NearbyPlace(name, lat, lon, distance[0], photoUrl(tags), wikiHint(tags))
                }
                val selected = selectSpreadPlaces(results, radius)
                if (selected.isNotEmpty()) return selected
            } catch (e: Exception) {
                // Log only the host and failure class; never log a user's location or query.
                Log.w("IRIS-Places", "Nearby lookup failed at ${URL(endpoint).host}: ${e.javaClass.simpleName}")
            }
        }
        return null
    }

    /** Photon provides an independent nearby search path when public Overpass replicas fail. */
    private fun findPhotonNearby(radius: Int, here: Location, tags: List<String>): List<NearbyPlace>? {
        if (tags.isEmpty()) return null
        val collected = mutableListOf<NearbyPlace>()
        for ((index, tag) in tags.take(6).withIndex()) {
            if (index > 0) Thread.sleep(450) // Stay within the public demo service's fair-use rate.
            try {
                val url = "https://photon.komoot.io/reverse?lon=${here.longitude}&lat=${here.latitude}" +
                    "&radius=${kotlin.math.ceil(radius / 1000.0).toInt().coerceAtLeast(1)}" +
                    "&osm_tag=${URLEncoder.encode(tag, "UTF-8")}&limit=40&lang=en"
                val features = JSONObject(fetch(url)).getJSONArray("features")
                for (i in 0 until features.length()) {
                    val feature = features.getJSONObject(i)
                    val name = feature.optJSONObject("properties")?.optString("name").orEmpty()
                    val coordinates = feature.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
                    if (name.isBlank() || coordinates.length() < 2) continue
                    val lon = coordinates.optDouble(0, Double.NaN)
                    val lat = coordinates.optDouble(1, Double.NaN)
                    if (!lat.isFinite() || !lon.isFinite()) continue
                    val distance = FloatArray(1)
                    Location.distanceBetween(here.latitude, here.longitude, lat, lon, distance)
                    if (distance[0] > radius) continue
                    val extra = feature.optJSONObject("properties")?.optJSONObject("extra")
                    collected.add(NearbyPlace(name, lat, lon, distance[0], photoUrl(extra), wikiHint(extra)))
                }
                if (collected.distinctBy { it.name }.size >= 12) break
            } catch (e: Exception) {
                Log.w("IRIS-Places", "Photon nearby lookup failed: ${e.javaClass.simpleName}")
            }
        }
        return selectSpreadPlaces(collected, radius).ifEmpty { null }
    }

    /** Text-category fallback for place types not covered by the curated OSM tag list. */
    private fun findPhotonTextNearby(query: String, radius: Int, here: Location): List<NearbyPlace>? {
        return try {
            val url = "https://photon.komoot.io/api/?q=${URLEncoder.encode(query, "UTF-8")}" +
                "&lat=${here.latitude}&lon=${here.longitude}&limit=30&lang=en"
            val features = JSONObject(fetch(url)).getJSONArray("features")
            val raw = (0 until features.length()).mapNotNull { i ->
                val feature = features.getJSONObject(i)
                val props = feature.optJSONObject("properties") ?: return@mapNotNull null
                val name = props.optString("name").ifBlank { props.optString("street") }
                val coords = feature.optJSONObject("geometry")?.optJSONArray("coordinates")
                    ?: return@mapNotNull null
                if (name.isBlank() || coords.length() < 2) return@mapNotNull null
                val lon = coords.optDouble(0, Double.NaN)
                val lat = coords.optDouble(1, Double.NaN)
                if (!lat.isFinite() || !lon.isFinite()) return@mapNotNull null
                val distance = FloatArray(1)
                Location.distanceBetween(here.latitude, here.longitude, lat, lon, distance)
                if (distance[0] > radius) return@mapNotNull null
                val extra = props.optJSONObject("extra")
                NearbyPlace(name, lat, lon, distance[0], photoUrl(extra), wikiHint(extra))
            }
            selectSpreadPlaces(raw, radius).ifEmpty { null }
        } catch (e: Exception) {
            Log.w("IRIS-Places", "Photon text lookup failed: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun search(label: String, filters: List<String>, radius: Int, travel: Boolean, photonTags: List<String> = emptyList()) {
        widerSearch = null
        awaitingWiderDistance = false
        onPlacesSearchStarted()
        locate { here ->
            say("Looking for $label.")
            net.execute {
                val isTourist = travel || label == "tourist spots"
                val places = try {
                    val overpass = {
                        val query = if (radius > 15_000) {
                            val rKm = radius / 1000.0
                            val dLat = rKm / 111.132
                            val dLon = rKm / (111.320 * kotlin.math.cos(Math.toRadians(here.latitude)).coerceAtLeast(0.1))
                            val s = here.latitude - dLat; val n = here.latitude + dLat
                            val w = here.longitude - dLon; val e = here.longitude + dLon
                            val parts = filters.joinToString("") { "node$it;" }
                            "[out:json][timeout:18][bbox:$s,$w,$n,$e];($parts);out 60;"
                        } else {
                            val parts = filters.joinToString("") {
                                "nwr$it(around:$radius,${here.latitude},${here.longitude});"
                            }
                            val limit = if (radius > 1000) 80 else 50
                            "[out:json][timeout:20];($parts);out center $limit;"
                        }
                        findPlaces(query, here, radius)
                    }
                    when {
                        isTourist && radius > 15_000 -> {
                            findWikidataTouristSpots(radius, here)
                                ?: overpass()
                                ?: findPhotonNearby(radius, here, photonTags)
                        }
                        radius > 15_000 -> {
                            overpass()
                                ?: findPhotonNearby(radius, here, photonTags)
                                ?: (if (!travel) findPhotonTextNearby(label, radius, here) else null)
                        }
                        isTourist -> {
                            val photon = findPhotonNearby(radius, here, photonTags).orEmpty()
                            if (photon.size >= 3) photon
                            else {
                                val extra = findWikidataTouristSpots(radius, here) ?: overpass().orEmpty()
                                selectSpreadPlaces(photon + extra, radius).ifEmpty { null }
                            }
                        }
                        else -> {
                            findPhotonNearby(radius, here, photonTags)
                                ?: (if (!travel) findPhotonTextNearby(label, radius, here) else null)
                                ?: overpass()
                        }
                    }
                } catch (e: Exception) { null }
                // Don't lead with weather when the requested location results were not found.
                val sky = if (travel && !places.isNullOrEmpty()) weather(here) else ""

                ui {
                    if (places.isNullOrEmpty()) {
                        awaitingWiderDistance = false
                        if (radius < maxWiderMeters) {
                            // Offer a wider search even when nothing was found — a 1 km
                            // tourist-spot search often returns 0, and that is exactly
                            // when the wider offer matters most. The user names the
                            // distance; no preset options are read out.
                            widerSearch = WiderSearch(label, filters, travel, photonTags, radius, hasResults = false)
                            awaitingPlaceKind = false
                            say("I couldn't find $label within ${radiusText(radius)}. Want me to search a wider area? " +
                                "Tell me how far to search, or say no and pick something else.")
                        } else {
                            widerSearch = null
                            awaitingPlaceKind = true
                            onExplorePrompt()
                            say("I couldn't find $label within ${radiusText(radius)} right now. What else would you like to explore? You can try supermarkets or hospitals.")
                        }
                    } else {
                        onPlacesFound(NearbySearchResult(here.latitude, here.longitude, places, radius, label))
                        val count = places.size
                        val nearest = places.minByOrNull { it.metres }
                        widerSearch = if (radius < maxWiderMeters)
                            WiderSearch(label, filters, travel, photonTags, radius, hasResults = true) else null
                        awaitingWiderDistance = false
                        val distanceMessage = nearest?.let { " The nearest is ${far(it.metres)} away." }.orEmpty()
                        val widerMessage = if (widerSearch != null)
                            " Want to search a wider area? Tell me how far to go, or say no to keep this area." else ""
                        val cardMessage = if (count == 1) {
                            " I've pinned it in your camera view and opened its IRIS card."
                        } else {
                            " I've pinned them in your camera view and opened all $count as swipeable IRIS cards. Swipe left or right to browse, or tap a pin to jump to its card."
                        }
                        say(sky + (if (travel) "I found $count places to visit." else "I found $count $label within ${radiusText(radius)}.") +
                            distanceMessage + cardMessage + widerMessage)
                    }
                }
            }
        }
    }

    private fun radiusText(radius: Int): String = when {
        radius < 1000 -> "$radius metres"
        radius % 1000 == 0 -> "${radius / 1000} ${if (radius == 1000) "kilometre" else "kilometres"}"
        else -> "%.1f kilometres".format(radius / 1000f)
    }

    private fun far(m: Float) =
        if (m < 1000) "${m.toInt()} metres" else "%.1f kilometres".format(m / 1000)

}
