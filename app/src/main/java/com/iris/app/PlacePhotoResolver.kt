package com.iris.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Location
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Resolves a real photo for an Explore [NearbyPlace], using its direct OSM/Wikidata URL first,
 * optional Google Places API (when configured), and public Wikipedia / Wikimedia Commons lookups.
 */
object PlacePhotoResolver {
    private const val USER_AGENT = "IRIS Android app (https://github.com/Radit-Raian/Iris)"

    fun load(context: Context, place: NearbyPlace): Bitmap? {
        val dir = File(context.filesDir, "nearby_place_images").apply { mkdirs() }
        val keySource = place.imageUrl ?: "${place.name}|${"%.4f".format(place.latitude)}|${"%.4f".format(place.longitude)}"
        val cacheFile = File(dir, "${Integer.toHexString(keySource.hashCode())}.img")
        if (cacheFile.isFile && cacheFile.length() > 0L) {
            BitmapFactory.decodeFile(cacheFile.absolutePath)?.let { return it }
            cacheFile.delete()
        }

        val candidates = sequence {
            place.imageUrl?.let { yield(it) }
            fetchGooglePlacePhotoUrl(place)?.let { yield(it) }
            fetchWikiHintPhotoUrl(place.wikiHint)?.let { yield(it) }
            fetchWikipediaSearchPhotoUrl(place)?.let { yield(it) }
            fetchCommonsNearbyPhotoUrl(place)?.let { yield(it) }
        }

        for (url in candidates) {
            val bitmap = downloadBitmap(url) ?: continue
            try {
                cacheFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            } catch (_: Exception) {
                cacheFile.delete()
            }
            return bitmap
        }
        return null
    }

    private fun fetchGooglePlacePhotoUrl(place: NearbyPlace): String? {
        val apiKey = BuildConfig.GOOGLE_MAPS_API_KEY.trim()
        if (apiKey.isEmpty()) return null
        return try {
            val body = JSONObject()
                .put("textQuery", place.name)
                .put("maxResultCount", 1)
                .put(
                    "locationBias",
                    JSONObject().put(
                        "circle",
                        JSONObject()
                            .put(
                                "center",
                                JSONObject()
                                    .put("latitude", place.latitude)
                                    .put("longitude", place.longitude)
                            )
                            .put("radius", 2500.0)
                    )
                )
            val conn = URL("https://places.googleapis.com/v1/places:searchText").openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 5000
                conn.readTimeout = 7000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                conn.setRequestProperty("X-Goog-Api-Key", apiKey)
                conn.setRequestProperty("X-Goog-FieldMask", "places.photos")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode !in 200..299) return null
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val photoName = json.optJSONArray("places")
                    ?.optJSONObject(0)
                    ?.optJSONArray("photos")
                    ?.optJSONObject(0)
                    ?.optString("name")
                    ?.trim()
                    .orEmpty()
                if (photoName.isEmpty()) null
                else "https://places.googleapis.com/v1/$photoName/media?maxWidthPx=720&key=${URLEncoder.encode(apiKey, "UTF-8")}"
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchWikiHintPhotoUrl(hint: String?): String? {
        if (hint.isNullOrBlank()) return null
        return try {
            when {
                hint.startsWith("wp:") -> {
                    val rest = hint.removePrefix("wp:")
                    val lang = rest.substringBefore(':', "en").ifBlank { "en" }
                    val title = if (':' in rest) rest.substringAfter(':') else rest
                    val encoded = URLEncoder.encode(title.trim().replace(' ', '_'), "UTF-8").replace("+", "%20")
                    val json = JSONObject(fetchText("https://$lang.wikipedia.org/api/rest_v1/page/summary/$encoded") ?: return null)
                    json.optJSONObject("thumbnail")?.optString("source")?.takeIf { isRasterImageUrl(it) }
                        ?: json.optJSONObject("originalimage")?.optString("source")?.takeIf { isRasterImageUrl(it) }
                }
                hint.startsWith("wd:") -> {
                    val qid = hint.removePrefix("wd:").trim()
                    val json = JSONObject(
                        fetchText("https://www.wikidata.org/w/api.php?action=wbgetclaims&entity=${URLEncoder.encode(qid, "UTF-8")}&property=P18&format=json")
                            ?: return null
                    )
                    val filename = json.optJSONObject("claims")
                        ?.optJSONArray("P18")
                        ?.optJSONObject(0)
                        ?.optJSONObject("mainsnak")
                        ?.optJSONObject("datavalue")
                        ?.optString("value")
                        ?.trim()
                        .orEmpty()
                    if (filename.isEmpty() || !isRasterImageUrl(filename)) null
                    else "https://commons.wikimedia.org/wiki/Special:FilePath/${URLEncoder.encode(filename, "UTF-8").replace("+", "%20")}?width=720"
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchWikipediaSearchPhotoUrl(place: NearbyPlace): String? {
        return try {
            val encoded = URLEncoder.encode(place.name, "UTF-8")
            val url = "https://en.wikipedia.org/w/api.php?action=query&generator=search" +
                "&gsrsearch=$encoded&gsrlimit=3&prop=pageimages|coordinates&piprop=thumbnail&pithumbsize=720&format=json"
            val pages = JSONObject(fetchText(url) ?: return null)
                .optJSONObject("query")?.optJSONObject("pages") ?: return null
            val nameWords = normalizeWords(place.name)
            val keys = pages.keys()
            while (keys.hasNext()) {
                val page = pages.optJSONObject(keys.next()) ?: continue
                val source = page.optJSONObject("thumbnail")?.optString("source")?.trim().orEmpty()
                if (!isRasterImageUrl(source)) continue
                val coords = page.optJSONArray("coordinates")?.optJSONObject(0)
                if (coords != null) {
                    val lat = coords.optDouble("lat", Double.NaN)
                    val lon = coords.optDouble("lon", Double.NaN)
                    if (lat.isFinite() && lon.isFinite()) {
                        val d = FloatArray(1)
                        Location.distanceBetween(place.latitude, place.longitude, lat, lon, d)
                        if (d[0] <= 8000f) return source else continue
                    }
                }
                val titleWords = normalizeWords(page.optString("title"))
                if (nameWords.size >= 2 && nameWords.all { it in titleWords }) return source
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchCommonsNearbyPhotoUrl(place: NearbyPlace): String? {
        return try {
            val url = "https://commons.wikimedia.org/w/api.php?action=query&generator=geosearch" +
                "&ggsprimary=all&ggsnamespace=6&ggscoord=${place.latitude}|${place.longitude}" +
                "&ggsradius=400&ggslimit=5&prop=imageinfo&iiprop=url|mime&iiurlwidth=720&format=json"
            val pages = JSONObject(fetchText(url) ?: return null)
                .optJSONObject("query")?.optJSONObject("pages") ?: return null
            val keys = pages.keys()
            while (keys.hasNext()) {
                val page = pages.optJSONObject(keys.next()) ?: continue
                val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
                val mime = info.optString("mime").lowercase()
                if (mime != "image/jpeg" && mime != "image/png" && mime != "image/webp") continue
                val imageUrl = info.optString("thumburl").ifBlank { info.optString("url") }.trim()
                if (isRasterImageUrl(imageUrl)) return imageUrl
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchText(url: String): String? {
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 4500
            conn.readTimeout = 6500
            conn.setRequestProperty("User-Agent", USER_AGENT)
            if (conn.responseCode !in 200..299) null
            else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadBitmap(url: String): Bitmap? {
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 6000
                conn.readTimeout = 9000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", USER_AGENT)
                if (conn.responseCode !in 200..299) null
                else conn.inputStream.use { BitmapFactory.decodeStream(it) }
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun isRasterImageUrl(value: String): Boolean {
        val lower = value.trim().lowercase()
        if (lower.isEmpty()) return false
        return !lower.contains(".svg") && !lower.contains(".pdf") && !lower.contains(".ogg") && !lower.contains(".ogv")
    }

    private fun normalizeWords(value: String): Set<String> =
        value.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").split(' ').filter { it.length >= 2 }.toSet()
}
