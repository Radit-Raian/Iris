package com.iris.app

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

data class AiMessage(val role: String, val content: String)
data class AiContribution(val provider: String, val model: String, val text: String)
data class AiReply(
    val text: String,
    val provider: String,
    val model: String,
    val contributions: List<AiContribution> = emptyList()
)

/** App-facing, provider-neutral client. Provider keys and provider URLs never enter the APK. */
class AiClient(private val context: Context) {
    private val prefs = context.getSharedPreferences("iri_settings", Context.MODE_PRIVATE)
    val gatewayUrl: String get() = prefs.getString("ai_gateway_url", BuildConfig.IRIS_AI_BASE_URL).orEmpty().trim().trimEnd('/')
    val isConfigured: Boolean get() = gatewayUrl.isNotBlank()

    /** Stores only the gateway address; provider credentials never belong in the app. */
    fun setGatewayUrl(value: String): Boolean {
        val url = value.trim().trimEnd('/')
        if (url.isNotEmpty()) {
            val uri = try { URI(url) } catch (_: Exception) { return false }
            val localDebugHttp = BuildConfig.DEBUG && uri.scheme == "http" && isDevelopmentHost(uri.host)
            if ((uri.scheme != "https" && !localDebugHttp) || uri.host.isNullOrBlank() ||
                uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) return false
        }
        prefs.edit().putString("ai_gateway_url", url).apply()
        return true
    }

    private fun isDevelopmentHost(host: String?): Boolean {
        if (host == null) return false
        if (host in setOf("localhost", "127.0.0.1", "10.0.2.2")) return true
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        return octets[0] == 10 || (octets[0] == 192 && octets[1] == 168) ||
            (octets[0] == 172 && octets[1] in 16..31)
    }

    fun reply(
        task: String,
        messages: List<AiMessage>,
        memory: String,
        image: Bitmap? = null
    ): AiReply? {
        if (!isConfigured || messages.isEmpty()) return null
        val body = JSONObject()
            .put("task", task)
            .put("messages", JSONArray().apply {
                messages.takeLast(13).forEach { put(JSONObject().put("role", it.role).put("content", it.content.take(6000))) }
            })
            .put("memory", memory.take(1000))
        if (image != null) {
            val bytes = compressedCrop(image) ?: return null
            body.put("image", JSONObject().put("mimeType", "image/jpeg")
                .put("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)))
        }
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(gatewayUrl + "/v1/iri/respond")
                .openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 8000
            connection.readTimeout = 60000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            AppCheckRuntime.token(context)?.let { connection.setRequestProperty("X-Firebase-AppCheck", it) }
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (connection.responseCode !in 200..299) return null
            val result = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val text = result.optString("text").trim()
            val contributionsArray = result.optJSONArray("contributions")
            val contributions = if (contributionsArray != null) {
                (0 until contributionsArray.length()).mapNotNull { idx ->
                    val item = contributionsArray.optJSONObject(idx) ?: return@mapNotNull null
                    val p = item.optString("provider").trim()
                    val t = item.optString("text").trim()
                    if (p.isNotEmpty() && t.isNotEmpty()) AiContribution(p, item.optString("model"), t) else null
                }
            } else emptyList()
            if (text.isEmpty()) null else AiReply(text, result.optString("provider"), result.optString("model"), contributions)
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun compressedCrop(bitmap: Bitmap): ByteArray? = try {
        val maxSide = maxOf(bitmap.width, bitmap.height)
        val scaled = if (maxSide > 512) Bitmap.createScaledBitmap(bitmap,
            (bitmap.width * 512f / maxSide).toInt().coerceAtLeast(1),
            (bitmap.height * 512f / maxSide).toInt().coerceAtLeast(1), true) else bitmap
        val output = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 72, output)
        if (scaled !== bitmap) scaled.recycle()
        output.toByteArray().takeIf { it.isNotEmpty() && it.size <= 700_000 }
    } catch (_: Exception) { null }
}

/** Short rolling conversation persisted across restarts and shared across backend providers. */
class IriConversation(private val maxMessages: Int = 12) {
    private val messages = mutableListOf<AiMessage>()

    @Synchronized
    fun seed(initial: List<AiMessage>) {
        if (messages.isNotEmpty() || initial.isEmpty()) return
        messages.addAll(initial)
        trim()
    }

    @Synchronized
    fun begin(userText: String): List<AiMessage> {
        messages += AiMessage("user", userText.take(6000))
        trim()
        return messages.toList()
    }

    @Synchronized
    fun finish(assistantText: String) {
        if (assistantText.isNotBlank()) messages += AiMessage("assistant", assistantText.take(4000))
        trim()
    }

    @Synchronized
    private fun trim() {
        while (messages.size > maxMessages) messages.removeAt(0)
        while (messages.firstOrNull()?.role == "assistant") messages.removeAt(0)
    }
}
