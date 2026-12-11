package com.iris.app

import android.content.Context
import android.graphics.Bitmap
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Saved(val id: Long, val name: String, val body: String, val image: String)

/** Saved cards, kept on the phone as a JSON file plus small pictures. */
class CardStore(context: Context) {
    private val folder = File(context.filesDir, "cards").apply { mkdirs() }
    private val index = File(folder, "cards.json")
    private val atomicIndex = AtomicFile(index)

    private fun hasValidImageFile(path: String): Boolean {
        val trimmed = path.trim()
        return trimmed.isNotEmpty() && File(trimmed).let { it.isFile && it.length() > 0L }
    }

    @Synchronized
    fun all(): List<Saved> = try {
        val a = JSONArray(atomicIndex.openRead().bufferedReader().use { it.readText() })
        val parsed = (0 until a.length()).map { a.getJSONObject(it) }.map {
            Saved(it.getLong("id"), it.getString("name"), it.getString("body"), it.getString("image"))
        }
        val valid = parsed.filter { hasValidImageFile(it.image) }
        if (valid.size != parsed.size) write(valid)
        valid
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun add(name: String, body: String, picture: Bitmap?): Boolean {
        if (picture == null || picture.isRecycled) return false
        val old = all()
        val id = maxOf(System.currentTimeMillis(), (old.maxOfOrNull { it.id } ?: 0L) + 1L)
        val f = File(folder, "$id.jpg")
        val ok = try { f.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
        catch (_: Exception) { false }
        if (!ok || !f.isFile || f.length() <= 0L) {
            f.delete()
            return false
        }
        val path = f.absolutePath
        val replaced = old.filter { it.name == name }
        val updated = listOf(Saved(id, name, body, path)) + old.filter { it.name != name }
        val saved = write(updated)
        if (saved) replaced.forEach { if (it.image != path) File(it.image).delete() }
        else File(path).delete()
        return saved
    }

    @Synchronized
    fun delete(card: Saved): Boolean {
        val deleted = write(all().filter { it.id != card.id })
        if (deleted && card.image.isNotBlank()) File(card.image).delete()
        return deleted
    }

    @Synchronized
    fun clear(): Int {
        val cards = all()
        if (cards.isEmpty()) return 0
        if (!write(emptyList())) return 0
        cards.filter { it.image.isNotBlank() }.forEach { File(it.image).delete() }
        return cards.size
    }

    /** Every word must appear in the name or the text. */
    fun search(query: String): List<Saved> {
        val words = query.lowercase().split(" ").filter { it.isNotBlank() }
        return all().filter { c ->
            val text = "${c.name} ${c.body}".lowercase()
            words.all { it in text }
        }
    }

    private fun write(cards: List<Saved>): Boolean {
        val a = JSONArray()
        cards.forEach {
            a.put(JSONObject().put("id", it.id).put("name", it.name)
                .put("body", it.body).put("image", it.image))
        }
        return try {
            val out = atomicIndex.startWrite()
            try {
                out.write(a.toString().toByteArray(Charsets.UTF_8))
                atomicIndex.finishWrite(out)
            } catch (e: Exception) {
                atomicIndex.failWrite(out)
                throw e
            }
            true
        } catch (_: Exception) {
            false
        }
    }
}
