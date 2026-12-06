package com.projectmio.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local-only conversation memory, one JSON file on the phone. v0.7.3: keeps the FULL transcript (up to [HISTORY_MAX]
 * exchanges) for SMS / Work mode; [max] is only how many recent exchanges go into her prompt ([recent]).
 */
class MemoryStore(private val file: File, max: Int = 10) {
    companion object { const val HISTORY_MAX = 2000 }
    var max: Int = max
        private set
    private val items = mutableListOf<Exchange>()

    init { load() }

    @Synchronized fun all(): List<Exchange> = items.toList()
    @Synchronized fun recent(n: Int = max): List<Exchange> = items.takeLast(n.coerceAtLeast(0))

    @Synchronized fun add(e: Exchange) {
        items += e
        trim()
        save()
    }

    @Synchronized fun clear() { items.clear(); save() }
    /** v0.9.4: pick up texts she sent on her own (the nudge worker writes the same file while the app is in the background). */
    @Synchronized fun reload() { load() }

    @Synchronized fun setMax(n: Int) { max = n.coerceIn(0, 50) }
    @Synchronized fun size() = items.size

    private fun trim() { while (items.size > HISTORY_MAX) items.removeAt(0) }

    private fun load() {
        items.clear()
        if (!file.exists()) return
        try {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                items += Exchange(o.optString("u"), o.optString("r"), o.optLong("t"))
            }
            trim()
        } catch (_: Exception) { items.clear() } // damaged file: start fresh rather than crash
    }

    private fun save() {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("u", it.user).put("r", it.reply).put("t", it.at)) }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(file)) { file.writeText(arr.toString()); tmp.delete() }
    }
}
