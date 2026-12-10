package com.iris.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Online: Wikipedia summary. Offline: built-in notes. Call off the main thread. */
object Info {
    private val articles = mapOf(
        "mouse" to "Computer mouse",
        "keyboard" to "Computer keyboard",
        "computer keyboard" to "Computer keyboard",
        "tv" to "Television set",
        "television" to "Television set",
        "cell phone" to "Smartphone",
        "cellular telephone" to "Mobile phone",
        "remote" to "Remote control",
        "potted plant" to "Houseplant",
        "orange" to "Orange (fruit)",
        "printer" to "Printer (computing)",
        "monitor" to "Computer monitor",
        "sax" to "Saxophone",
        "upright" to "Upright piano",
        "teddy" to "Teddy bear",
        "ballpoint" to "Ballpoint pen",
        "sunglass" to "Sunglasses",
        "rule" to "Ruler",
        "vacuum" to "Vacuum cleaner",
        "iron" to "Clothes iron",
        "toilet" to "Flush toilet",
        "sink" to "Sink",
        "fork" to "Fork",
        "knife" to "Kitchen knife",
        "spoon" to "Spoon",
        "cup" to "Cup",
        "bowl" to "Bowl",
        "tie" to "Necktie",
        "skis" to "Ski",
        "radio" to "Radio receiver",
        "cassette" to "Cassette tape",
        "balloon" to "Balloon",
        "daisy" to "Bellis perennis",
        "fountain" to "Fountain"
    )

    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun offline(name: String): Pair<String, String> {
        val f = Knowledge.facts[name]
        return "${(f?.title ?: name).uppercase()}  [OFFLINE]" to
            (f?.text ?: "My vision recognizes this as a $name, though I don't have offline notes for it yet.")
    }

<<<<<<< HEAD
    /** Finds the best Wikipedia article for a phrase such as "clock ticking". */
    fun search(query: String): Pair<String, String>? {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL("https://en.wikipedia.org/w/rest.php/v1/search/page?limit=1&q=" +
                URLEncoder.encode(query, "UTF-8")).openConnection() as HttpURLConnection
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            connection.setRequestProperty("User-Agent", "IRIS-student-project/0.4")
            val pages = JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).getJSONArray("pages")
            if (pages.length() == 0) null else online(pages.getJSONObject(0).getString("title"))
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

=======
>>>>>>> origin/main
    fun online(name: String): Pair<String, String>? {
        val article = articles[name] ?: name.replaceFirstChar { it.uppercase() }
        val path = URLEncoder.encode(article.replace(' ', '_'), "UTF-8")
        var connection: HttpURLConnection? = null
        return try {
            connection = URL("https://en.wikipedia.org/api/rest_v1/page/summary/$path")
                .openConnection() as HttpURLConnection
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            connection.setRequestProperty("User-Agent", "IRIS-student-project/0.4")
            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            var body = json.getString("extract")
            if (body.length > 320) body = body.take(320).substringBeforeLast(' ') + "..."
            "${json.getString("title").uppercase()}  [ONLINE: Wikipedia]" to body
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}
