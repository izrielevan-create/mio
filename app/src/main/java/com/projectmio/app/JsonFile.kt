package com.projectmio.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** How a JSON file on the phone came back after open. Pure besides the file reads it describes. */
enum class FileHealth { OK, EMPTY, RECOVERED, RESET }

/**
 * Atomic writes + backup/quarantine for the on-phone JSON files (bond_journal.json, diary.json).
 * A bad file never crashes the app: we copy it aside, try the last good `.bak`, and only then start fresh.
 */
object JsonFile {
    fun bak(file: File) = File(file.path + ".bak")

    fun quarantine(file: File, now: Long): File? {
        if (!file.isFile || file.length() == 0L) { file.delete(); return null }
        val dest = File(file.parentFile, "${file.name}.corrupt-$now")
        return if (file.renameTo(dest)) dest else try { file.copyTo(dest, overwrite = true); file.delete(); dest } catch (_: Exception) { null }
    }

    /**
     * Read [file] as an object (or array, wrapped as `{"_":[...]}` when [array] is true).
     * On parse failure: quarantine the bad file, try [bak], and report RECOVERED or RESET. Never throws.
     */
    fun read(file: File, now: Long = System.currentTimeMillis(), array: Boolean = false): Triple<JSONObject?, FileHealth, File?> {
        if (!file.isFile) {
            val b = bak(file)
            if (b.isFile) {
                parse(b, array)?.let { return Triple(it, FileHealth.RECOVERED, b) }
                quarantine(b, now)
            }
            return Triple(null, FileHealth.EMPTY, null)
        }
        parse(file, array)?.let { return Triple(it, FileHealth.OK, null) }
        val ruined = quarantine(file, now)
        val b = bak(file)
        if (b.isFile) {
            parse(b, array)?.let { return Triple(it, FileHealth.RECOVERED, b) }
            quarantine(b, now)
        }
        return Triple(null, FileHealth.RESET, ruined)
    }

    /** Write [text] via a temp file. Refreshes `.bak` from the previous file only when [keepBackup] is true (don't overwrite a good backup with an empty reset). */
    fun write(file: File, text: String, keepBackup: Boolean) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) { file.writeText(text); tmp.delete() }
        // last known good = this successful write (so even the first save has a backup)
        if (keepBackup && file.isFile) try { file.copyTo(bak(file), overwrite = true) } catch (_: Exception) { /* a backup failure must not block the save */ }
    }

    fun parse(file: File, array: Boolean): JSONObject? = try {
        val t = file.readText()
        if (array) JSONObject().put("_", JSONArray(t)) else JSONObject(t)
    } catch (_: Exception) { null }

    fun notice(kind: String, health: FileHealth): String = when (health) {
        FileHealth.RECOVERED -> "Her $kind was repaired from a backup on this phone. A few recent notes may be missing."
        FileHealth.RESET -> "Her $kind file was damaged and couldn't be repaired. A copy was kept on this phone. This page starts fresh."
        else -> ""
    }
}
