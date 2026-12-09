package com.iris.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Iri's personality, the clock, and real places around the user. */
class Guide(private val activity: Activity,
            private val say: (String) -> Unit,
            private val withLocation: (() -> Unit) -> Unit) {

    private class Kind(val words: String, val label: String, val filters: List<String>)
    private class Place(val name: String, val lat: Double, val lon: Double, val metres: Float)

    private val net = Executors.newSingleThreadExecutor()
    @Volatile private var closed = false
    private val locationHandler = Handler(Looper.getMainLooper())
    private var locationManager: LocationManager? = null
    private var locationListener: LocationListener? = null
    private var locationTimeout: Runnable? = null
    private val kinds = listOf(
        Kind("hotels?|hostels?|guest ?house", "hotels", listOf("[tourism~\"^(hotel|hostel|guest_house)$\"]")),
        Kind("restaurants?|food|eat|lunch|dinner", "restaurants", listOf("[amenity~\"^(restaurant|fast_food)$\"]")),
        Kind("cafes?|coffee|tea", "cafes", listOf("[amenity=cafe]")),
        Kind("hospitals?|clinics?|doctors?", "hospitals", listOf("[amenity~\"^(hospital|clinic)$\"]")),
        Kind("pharmacy|pharmacies|medicine", "pharmacies", listOf("[amenity=pharmacy]")),
        Kind("atms?|banks?", "banks and ATMs", listOf("[amenity~\"^(atm|bank)$\"]")),
        Kind("mosques?|masjid", "mosques", listOf("[amenity=place_of_worship][religion=muslim]")),
        Kind("parks?", "parks", listOf("[leisure=park]")),
        Kind("museums?", "museums", listOf("[tourism=museum]")),
        Kind("police", "police stations", listOf("[amenity=police]")),
        Kind("shops?|market|supermarket", "shops", listOf("[shop~\"^(supermarket|convenience|mall)$\"]"))
    )

    /** True if this was a question for the guide. [q] is lower case. */
    fun handle(q: String): Boolean {
        fun has(pattern: String) = Regex("\\b($pattern)\\b").containsMatchIn(q)
        if (has("cards?")) return false
        val reply = when {
            has("who are you|your name|what are you|introduce yourself") ->
                "I'm Iri, the voice of IRIS. I'm named after the iris, the flower and the part of your eye. " +
                "I help you look closely at the world: what things are, where you are and where to go next."
            has("who made you|who created you|who built you") ->
                "I was built as part of Project IRIS, an Android app that sees through your camera."
            has("what can you do|help me out|your features") ->
                "I can identify what you see, explore how objects work, save and find your cards, tell the time, " +
                "read printed text and common equations, find places near you and suggest somewhere to visit today."
            has("how are you") -> "Curious, as always. What shall we discover?"
            has("are you human|are you real") -> "No, I'm a program on your phone, but I do enjoy your questions."
            has("thank you|thanks") -> "You're welcome."
            has("hello|hi|good morning|good evening|good afternoon") && q.length < 24 ->
                Assistant.timeAwareHello()
            has("joke") -> "Why did the photon travel without luggage? Because it was travelling light."
            has("what time|the time") -> "It is " + now("h:mm a") + "."
            has("what day|date|today's day") && !has("travel|visit|go") -> "Today is " + now("EEEE, d MMMM yyyy") + "."
            else -> null
        }
        if (reply != null) { say(reply); return true }

        if (has("where am i|my location")) { withLocation { whereAmI() }; return true }

        val kind = kinds.firstOrNull { has(it.words) }
        if (kind != null && has("near|nearest|nearby|closest|around|find|where")) {
            withLocation { search(kind.label, kind.filters, 3000, kind.label, false) }
            return true
        }
        if (has("travel|visit|trip|where can i go|where should i go|places to go|sightseeing")) {
            withLocation {
                search("places to visit", listOf(
                    "[tourism~\"^(attraction|museum|viewpoint|zoo|theme_park|gallery)$\"]",
                    "[leisure=park][name]", "[historic~\"^(monument|fort|castle|palace|ruins)$\"]"),
                    12000, "tourist attractions", true)
            }
            return true
        }
        return false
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
                openMap("geo:${here.latitude},${here.longitude}?q=${here.latitude},${here.longitude}")
            }
        }
    }

    private fun fetch(url: String, post: String? = null): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 5000
            c.readTimeout = 10000
            c.setRequestProperty("User-Agent", "IRIS-student-project/1.0 (Android)")
            if (post != null) {
                c.doOutput = true
                c.outputStream.use { it.write(post.toByteArray()) }
            }
            return c.inputStream.bufferedReader().use { it.readText() }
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

    private fun search(label: String, filters: List<String>, radius: Int, mapWords: String, travel: Boolean) =
        locate { here ->
            say("Looking for $label.")
            net.execute {
                val sky = if (travel) weather(here) else ""
                val places = try {
                    val parts = filters.joinToString("") {
                        "nwr$it(around:$radius,${here.latitude},${here.longitude});"
                    }
                    val query = "[out:json][timeout:20];($parts);out center 80;"
                    val items = JSONObject(fetch("https://overpass-api.de/api/interpreter",
                        "data=" + URLEncoder.encode(query, "UTF-8"))).getJSONArray("elements")
                    (0 until items.length()).mapNotNull { i ->
                        val e = items.getJSONObject(i)
                        val tags = e.optJSONObject("tags") ?: return@mapNotNull null
                        val name = tags.optString("name:en", tags.optString("name"))
                        if (name.isEmpty()) return@mapNotNull null
                        val spot = e.optJSONObject("center") ?: e
                        val lat = spot.optDouble("lat")
                        val lon = spot.optDouble("lon")
                        val d = FloatArray(1)
                        Location.distanceBetween(here.latitude, here.longitude, lat, lon, d)
                        Place(name, lat, lon, d[0])
                    }.sortedBy { it.metres }.distinctBy { it.name }.take(10)
                } catch (e: Exception) { null }

                ui {
                    val mapSearch = "geo:${here.latitude},${here.longitude}?q=" + Uri.encode(mapWords)
                    if (places.isNullOrEmpty()) {
                        say(sky + "I couldn't get a list of $label, so I'm opening the map.")
                        openMap(mapSearch)
                    } else {
                        val top = places.take(3).joinToString(", ") { "${it.name}, ${far(it.metres)}" }
                        say(sky + (if (travel) "You could visit: " else "The nearest are: ") + "$top.")
                        show(label, sky, places, mapSearch)
                    }
                }
            }
        }

    private fun far(m: Float) =
        if (m < 1000) "${m.toInt()} metres" else "%.1f kilometres".format(m / 1000)

    private fun openMap(uri: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
        } catch (e: Exception) {
            say("I couldn't find a maps app.")
        }
    }

    private fun show(label: String, sky: String, places: List<Place>, mapSearch: String) {
        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val bold = Typeface.createFromAsset(activity.assets, "fonts/jost_bold.ttf")
        val medium = Typeface.createFromAsset(activity.assets, "fonts/jost_medium.ttf")
        fun words(s: String, size: Float, face: Typeface, colour: Int) = TextView(activity).apply {
            text = s; textSize = size; typeface = face; setTextColor(colour)
        }
        val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        places.forEach { p ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = Theme.round(Theme.glass, 20 * dp)
                setPadding(px(18), px(14), px(18), px(14))
                setOnClickListener {
                    openMap("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}(${Uri.encode(p.name)})")
                }
            }
            row.addView(words(p.name, 17f, bold, Theme.blush))
            row.addView(words("${far(p.metres)} away  -  tap for map", 13f, medium, Theme.gold))
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) })
        }
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = Theme.background()
            fitsSystemWindows = true
            setPadding(px(16), px(16), px(16), px(16))
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val iriOrb = IriView(activity).apply { state = IriView.State.SPEAKING }
        val titles = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(words(label.replaceFirstChar { it.uppercase() }, 26f, bold, Theme.blush))
        titles.addView(words(sky + "${now("EEEE h:mm a")}. Data: OpenStreetMap contributors.", 13f, medium, Color.LTGRAY))
        header.addView(iriOrb, LinearLayout.LayoutParams(px(54), px(54)).apply { rightMargin = px(12) })
        header.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(header)
        page.addView(ScrollView(activity).apply { addView(list) },
            LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = px(14) })
        fun button(s: String, action: () -> Unit) = words(s, 17f, bold, Theme.ink).apply {
            gravity = android.view.Gravity.CENTER
            background = Theme.round(Theme.blush, 32 * dp)
            setPadding(px(20), px(14), px(20), px(14))
            setOnClickListener { action() }
            page.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        }
        button("See all on map") { openMap(mapSearch) }
        button("Back to camera") { dialog.dismiss() }
        dialog.setContentView(page)
        dialog.show()
    }
}
