package com.projectmio.app

import org.json.JSONObject
import java.io.File

/**
 * "Report this reply": the in-app flag that store AI-content rules ask for (Google Play AI-Generated Content, Apple 4.7).
 * Private build: reports stay on the phone in files/reports.jsonl, can be shared from Settings, and the next turn tells her
 * that the reply was flagged so she steers away from it.
 */
data class Report(val atMs: Long, val reason: String, val comment: String, val reply: String, val userText: String, val level: Int, val brain: String, val outfit: String) {
    fun toJson(): String = JSONObject().put("at", atMs).put("reason", reason).put("comment", comment).put("reply", reply)
        .put("user", userText).put("level", level).put("brain", brain).put("outfit", outfit).toString()

    companion object {
        fun fromJson(s: String): Report? = try {
            val o = JSONObject(s)
            Report(o.getLong("at"), o.getString("reason"), o.optString("comment"), o.getString("reply"), o.optString("user"), o.optInt("level"), o.optString("brain"), o.optString("outfit"))
        } catch (_: Exception) { null }
    }
}

object Reports {
    val REASONS = listOf(
        "Inappropriate or sexual content",
        "Hateful, harassing or mean",
        "Dangerous or harmful advice",
        "Made-up or misleading",
        "Out of character",
        "Something else",
    )

    fun file(dir: File) = File(dir, "reports.jsonl")
    fun add(dir: File, r: Report) { file(dir).appendText(r.toJson() + "\n") }
    fun all(dir: File): List<Report> = file(dir).takeIf { it.exists() }?.readLines()?.mapNotNull { Report.fromJson(it) } ?: emptyList()
    fun clear(dir: File) { file(dir).delete() }

    /** Note added to the next brain turn so she adjusts. */
    fun steerNote(reason: String) = "He just reported your last reply (\"$reason\"). Don't repeat that kind of reply; " +
        "if it fits, give a short, sincere sorry in character and move on."

    fun shareText(list: List<Report>): String = buildString {
        append("Project Mio reported replies (${list.size})\n\n")
        list.forEach { r ->
            append("${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(r.atMs))} · ${r.reason} · Lv${r.level} · ${r.brain} · ${r.outfit}\n")
            if (r.userText.isNotBlank()) append("You: ${r.userText}\n")
            append("Her: ${r.reply}\n")
            if (r.comment.isNotBlank()) append("Note: ${r.comment}\n")
            append("\n")
        }
    }
}

/**
 * v0.8.4: reports reach the developer without leaving the app (Google Play AI-Generated Content policy). Every report is logged
 * locally (reports.jsonl) AND queued in reports_outbox.jsonl, then POSTed in the background to the report endpoint
 * ([ProxyConfig.reportUrl]: the proxy's /v1/report, or REPORT_URL from config). Unsent reports stay queued and retry on the next
 * report or app start. The Settings "Email reports" button (mailto) is an extra, never the only path.
 */
object ReportSink {
    fun outbox(dir: File) = File(dir, "reports_outbox.jsonl")

    fun payload(r: Report, installId: String, flavor: String, version: String): String =
        JSONObject(r.toJson()).put("install", installId).put("flavor", flavor).put("version", version).put("kind", "ai_reply_report").toString()

    fun enqueue(dir: File, json: String) { outbox(dir).appendText(json + "\n") }

    /** POST every queued line with [post]; keep the ones that failed. Returns how many were sent. */
    fun flush(dir: File, url: String, post: (String, String) -> Boolean): Int {
        val f = outbox(dir); if (url.isBlank() || !f.exists()) return 0
        val lines = f.readLines().filter { it.isNotBlank() }
        val keep = ArrayList<String>(); var sent = 0
        for (l in lines) { if (try { post(url, l) } catch (_: Exception) { false }) sent++ else keep.add(l) }
        if (keep.isEmpty()) f.delete() else f.writeText(keep.joinToString("\n") + "\n")
        return sent
    }

    fun pending(dir: File) = outbox(dir).takeIf { it.exists() }?.readLines()?.count { it.isNotBlank() } ?: 0

    /** Same auth as chat: X-Mio-Install from the payload's `install` field. Pure; unit-tested. Missing/short ids fail closed (the proxy would 401). */
    fun headers(body: String): Map<String, String> {
        val install = try { JSONObject(body).optString("install") } catch (_: Exception) { "" }
        return ProxyConfig.headers(install)
    }

    fun httpPost(url: String, body: String): Boolean {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        return try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 6000; c.readTimeout = 8000
            headers(body).forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            c.responseCode in 200..299
        } finally { c.disconnect() }
    }

    fun mailto(email: String, list: List<Report>): String =
        "mailto:$email?subject=" + java.net.URLEncoder.encode("Project Mio reported replies (${list.size})", "UTF-8").replace("+", "%20") +
            "&body=" + java.net.URLEncoder.encode(Reports.shareText(list), "UTF-8").replace("+", "%20")

    /** Background send; the main thread is never blocked. */
    fun sendAsync(dir: File, url: String) { if (url.isBlank()) return; Thread { flush(dir, url, ::httpPost) }.start() }
}
