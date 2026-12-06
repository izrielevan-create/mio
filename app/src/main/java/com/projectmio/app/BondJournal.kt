package com.projectmio.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.exp
import kotlin.math.sqrt

/*
 * v0.9.2 Bond Journal: our own memory model (no vector DB, no outside memory service), built on the same idea as Mio's
 * diary and the notes the crew keeps: a small, readable log of what happened between him and her, kept on the phone.
 *
 * Core mechanic = the SESSION-START REVIEW. When a new session starts she "rereads her journal" and gets a briefing
 * (last time, open threads, how she felt, what's pinned) so she opens already knowing where they left off.
 *
 * Each piece answers one player complaint from the market research (companion-gacha/report.md):
 *  - "forgets me between sessions"         -> SessionBriefing (start of session) + MemoryRetrieval (relevant facts every turn, token budget)
 *  - "an update turned her into a stranger" -> PersonaPin (frozen persona text in saved state; updates never swap it silently)
 *  - "after ~50 msgs they all sound the same" -> VoiceCard re-injected every turn + StyleGuard (repetition / generic-assistant drift)
 * Everything here is pure or file-only so it is unit-tested on the JVM.
 */

enum class FactKind(val id: String) {
    PINNED("pinned"), AUTO("auto"), MILESTONE("milestone");
    companion object { fun of(id: String) = entries.firstOrNull { it.id == id } ?: AUTO }
}

/** One thing she knows. [remembered] = she has brought it up herself in a later session (a collectible "she remembers" moment). */
data class MemoryFact(
    val id: String, val text: String, val kind: FactKind, val category: String = "", val createdAt: Long,
    val lastUsedAt: Long = 0, val uses: Int = 0, val remembered: Boolean = false, val rememberedAt: Long = 0, val source: String = "chat",
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("text", text).put("kind", kind.id).put("cat", category).put("at", createdAt)
        .put("used", lastUsedAt).put("uses", uses).put("rem", remembered).put("remAt", rememberedAt).put("src", source)
    companion object {
        fun from(o: JSONObject) = MemoryFact(o.optString("id"), o.optString("text"), FactKind.of(o.optString("kind")), o.optString("cat"), o.optLong("at"),
            o.optLong("used"), o.optInt("uses"), o.optBoolean("rem"), o.optLong("remAt"), o.optString("src", "chat"))
    }
}

/** One line in the log of what happened between them. */
data class JournalEvent(val at: Long, val type: String, val text: String, val mood: String = "") {
    fun toJson(): JSONObject = JSONObject().put("at", at).put("type", type).put("text", text).put("mood", mood)
    companion object { fun from(o: JSONObject) = JournalEvent(o.optLong("at"), o.optString("type"), o.optString("text"), o.optString("mood")) }
}

/** Something he said is coming up ("exam Friday") that she should ask about next time. */
data class OpenThread(val id: String, val text: String, val createdAt: Long, val closed: Boolean = false, val closedAt: Long = 0) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("text", text).put("at", createdAt).put("closed", closed).put("closedAt", closedAt)
    companion object { fun from(o: JSONObject) = OpenThread(o.optString("id"), o.optString("text"), o.optLong("at"), o.optBoolean("closed"), o.optLong("closedAt")) }
}

/** Frozen copy of who she is. [baseTemplate] has {LOCATION} where the city goes. */
data class PersonaPin(val version: String, val baseTemplate: String, val voiceCard: String, val pinnedAt: Long) {
    fun base(location: String) = baseTemplate.replace(PersonaPinning.LOC, location.trim().ifBlank { PersonaBase.DEFAULT_LOCATION })
    fun toJson(): JSONObject = JSONObject().put("v", version).put("base", baseTemplate).put("voice", voiceCard).put("at", pinnedAt)
    companion object { fun from(o: JSONObject) = PersonaPin(o.optString("v"), o.optString("base"), o.optString("voice"), o.optLong("at")) }
}

data class SessionState(val startedAt: Long, val lastAt: Long, val exchanges: Int = 0, val summarized: Boolean = false, val briefing: String = "") {
    fun toJson(): JSONObject = JSONObject().put("start", startedAt).put("last", lastAt).put("n", exchanges).put("sum", summarized).put("brief", briefing)
    companion object { fun from(o: JSONObject) = SessionState(o.optLong("start"), o.optLong("last"), o.optInt("n"), o.optBoolean("sum"), o.optString("brief")) }
}

data class JournalState(
    val facts: List<MemoryFact> = emptyList(), val events: List<JournalEvent> = emptyList(), val threads: List<OpenThread> = emptyList(),
    val lastMood: String = "", val pin: PersonaPin? = null, val session: SessionState? = null,
    /** One-shot banner after a damaged file was repaired or reset. Never sent to the model. */
    val notice: String = "",
)

/** What an LLM (or the heuristic fallback) pulled out of one session. */
data class SessionSummary(val summary: String, val facts: List<Pair<String, String>>, val threads: List<String>, val closedThreads: List<String>, val mood: String)

// ------------------------------------------------------------------------------------------------------------------
// Text helpers
// ------------------------------------------------------------------------------------------------------------------
object MemText {
    private val STOP = setOf(
        "the", "and", "you", "your", "for", "are", "was", "but", "not", "with", "that", "this", "have", "has", "had", "his", "her", "him", "she",
        "they", "them", "what", "when", "where", "who", "how", "why", "just", "like", "really", "about", "from", "into", "out", "then", "than",
        "too", "very", "can", "could", "would", "should", "will", "did", "does", "doing", "done", "its", "it's", "i'm", "im", "i've", "i'll",
        "dont", "don't", "yeah", "yes", "okay", "lol", "haha", "know", "think", "get", "got", "going", "want", "some", "any", "one", "all",
        "there", "here", "our", "ours", "mine", "been", "being", "were", "also", "only", "still", "much", "more", "most", "say", "said", "tell",
        "today", "tonight", "tomorrow", "name", "named", "called", "work", "works", "favorite", "love", "loves", "hate", "hates", "likes", "his",
    )
    fun stem(w: String): String = when {
        w.length > 5 && w.endsWith("ing") -> w.dropLast(3)
        w.length > 4 && w.endsWith("ed") -> w.dropLast(2)
        w.length > 4 && w.endsWith("es") -> w.dropLast(2)
        w.length > 3 && w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
        else -> w
    }
    fun terms(s: String): Set<String> = Regex("[a-z0-9']+").findAll(s.lowercase()).map { it.value.trim('\'') }
        .filter { it.length >= 3 && it !in STOP }.map { stem(it) }.toSet()
    /** Names and acronyms inside a fact ("Diesel", "Brandy", "BSN"): one of these in her reply is enough to count as remembering. */
    fun properTerms(s: String): Set<String> = Regex("(?<=\\s)(?:[A-Z][a-z']{2,}|[A-Z]{2,5}\\b)").findAll(s).map { stem(it.value.lowercase().trim('\'')) }.filter { it !in STOP }.toSet()
    fun norm(s: String) = s.lowercase().replace('’', '\'').replace("he's", "he is").replace("i'm", "i am").replace("'s", " s")
        .replace(Regex("\\b(btw|lol|lmao|haha|tho|though)\\b"), " ").replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
    /** Rough token count (≈4 chars per token, what xAI/OpenAI tokenizers average for English). */
    fun tokens(s: String): Int = (s.length + 3) / 4
    fun clip(s: String, n: Int) = if (s.length <= n) s else s.take(n - 1).trimEnd() + "…"
}

// ------------------------------------------------------------------------------------------------------------------
// Extraction (complaint: "forgets me") — on-device rules every turn, plus an LLM session summary off the main thread.
// ------------------------------------------------------------------------------------------------------------------
object MemoryExtract {
    data class Found(val facts: List<Pair<String, String>>, val threads: List<String>)

    private const val CAP = "([A-Z][a-zA-Z'-]{1,20})"
    private const val CHUNK = "([^.,!?;\\n]{2,40})"
    private val JOBS = "nurse|doctor|teacher|marine|soldier|cop|firefighter|paramedic|medic|engineer|programmer|developer|mechanic|chef|cook|barista|" +
        "student|writer|author|artist|electrician|plumber|trucker|driver|lawyer|accountant|manager|cashier|veteran|welder|farmer|pilot"
    private val RELS = "dog|cat|puppy|kitten|son|daughter|wife|husband|girlfriend|boyfriend|mom|mother|dad|father|brother|sister|kid|best friend|grandma|grandpa"
    private val WHEN = "tomorrow|tonight|later today|this weekend|next week|on monday|on tuesday|on wednesday|on thursday|on friday|on saturday|on sunday|" +
        "monday|tuesday|wednesday|thursday|friday|saturday|sunday"

    private val rName = Regex("\\b(?:my name(?:'s| is)|call me|i'm called)\\s+$CAP", RegexOption.IGNORE_CASE)
    private val rJobIs = Regex("\\bi(?:'m| am)\\s+(?:an?\\s+)?((?:\\w+\\s)?(?:$JOBS))\\b", RegexOption.IGNORE_CASE)
    private val rJobAt = Regex("\\bi work (as an?|at|in|for)\\s+$CHUNK", RegexOption.IGNORE_CASE)
    private val rRel = Regex("\\bmy ($RELS)(?:'s name)?\\s+(?:is named|is called|named|called|is)\\s+$CAP", RegexOption.IGNORE_CASE)
    private val rLike = Regex("\\bi (?:really |absolutely |totally )?(love|like|hate|can't stand|cant stand|adore)\\s+$CHUNK", RegexOption.IGNORE_CASE)
    private val rFav = Regex("\\bmy fav(?:orite|ourite|e)?\\s+(\\w+(?:\\s\\w+)?)\\s+(?:is|are)\\s+$CHUNK", RegexOption.IGNORE_CASE)
    private val rAge = Regex("\\bi(?:'m| am)\\s+(\\d{2})\\s*(?:years? old|yo|y/o)\\b", RegexOption.IGNORE_CASE)
    private val rShift = Regex("\\bi work\\s+(nights?|days?|weekends?|overnights?|swing shifts?|12s)\\b", RegexOption.IGNORE_CASE)
    private val rStudy = Regex("\\bi(?:'m| am)\\s+(?:studying|going to school for|in school for|studying for)\\s+$CHUNK", RegexOption.IGNORE_CASE)
    private val rBirthday = Regex("\\bmy birthday(?: is|'s)\\s+(?:on\\s+)?([A-Z][a-z]+ \\d{1,2}(?:st|nd|rd|th)?|\\d{1,2}/\\d{1,2})", RegexOption.IGNORE_CASE)
    private val rFear = Regex("\\bi(?:'m| am)\\s+(?:scared|afraid|terrified)\\s+of\\s+$CHUNK", RegexOption.IGNORE_CASE)
    private val rLive = Regex("\\bi (?:live in|'m from|am from|grew up in)\\s+$CHUNK", RegexOption.IGNORE_CASE)
    private val rThread = Regex("\\bi (?:have|got|'ve got|need to do|gotta do)\\s+(?:an?|my|the|this|that)\\s+([^.,!?;\\n]{3,40}?)\\s+($WHEN)\\b", RegexOption.IGNORE_CASE)
    private val rThread2 = Regex("\\b($WHEN),?\\s+i(?:'m| am| have| got|'ve got| will|'ll)\\s+([^.,!?;\\n]{3,50})", RegexOption.IGNORE_CASE)
    private val rThread3 = Regex("\\bi(?:'m| am) (?:going to|gonna|starting|taking|working)\\s+([^.,!?;\\n]{3,40}?)\\s+($WHEN)\\b", RegexOption.IGNORE_CASE)
    private val BAD_OBJ = Regex("^(you|u|it|that|this|them|her|him|when|how|to|being|doing)\\b", RegexOption.IGNORE_CASE)

    private fun tidy(s: String) = s.trim().trimEnd('.', '!', '?').replace(Regex("\\s+(btw|lol|lmao|haha|tho)$", RegexOption.IGNORE_CASE), "").replace(Regex("\\s+"), " ")

    /** Pure, rule-based. Cheap enough to run on every message he sends. */
    fun heuristic(userText: String): Found {
        val t = userText.replace('’', '\'')
        val facts = mutableListOf<Pair<String, String>>()
        rName.find(t)?.let { facts += "name" to "His name is ${it.groupValues[1].replaceFirstChar { c -> c.uppercase() }}." }
        rJobIs.find(t)?.let { facts += "job" to "He's ${article(it.groupValues[1])} ${tidy(it.groupValues[1]).lowercase()}." }
        rJobAt.find(t)?.let { facts += "job" to "He works ${it.groupValues[1].lowercase()} ${tidy(it.groupValues[2])}." }
        rRel.findAll(t).forEach { facts += "people" to "His ${it.groupValues[1].lowercase()} is named ${it.groupValues[2].replaceFirstChar { c -> c.uppercase() }}." }
        rFav.findAll(t).forEach { facts += "likes" to "His favorite ${it.groupValues[1].lowercase()} is ${tidy(it.groupValues[2])}." }
        rLike.findAll(t).forEach { m ->
            val obj = tidy(m.groupValues[2])
            if (!BAD_OBJ.containsMatchIn(obj) && MemText.terms(obj).isNotEmpty()) {
                val v = when (m.groupValues[1].lowercase()) { "love", "adore" -> "loves"; "like" -> "likes"; else -> "hates" }
                facts += "likes" to "He $v $obj."
            }
        }
        rAge.find(t)?.let { facts += "name" to "He is ${it.groupValues[1]} years old." }
        rShift.find(t)?.let { facts += "job" to "He works ${it.groupValues[1].lowercase().let { w -> if (w == "12s") "12-hour shifts" else w }}." }
        rStudy.find(t)?.let { m -> tidy(m.groupValues[1]).takeIf { MemText.terms(it).isNotEmpty() && !BAD_OBJ.containsMatchIn(it) }?.let { facts += "goals" to "He's studying ${it.lowercase().removePrefix("for ").removePrefix("to be ")}." } }
        rBirthday.find(t)?.let { facts += "name" to "His birthday is ${it.groupValues[1]}." }
        rFear.find(t)?.let { m -> tidy(m.groupValues[1]).takeIf { MemText.terms(it).isNotEmpty() && !BAD_OBJ.containsMatchIn(it) }?.let { facts += "likes" to "He's afraid of ${it.lowercase()}." } }
        rLive.find(t)?.let { facts += "place" to "He ${if (it.value.lowercase().contains("live")) "lives in" else "is from"} ${tidy(it.groupValues[1])}." }
        val threads = mutableListOf<String>()
        rThread.findAll(t).forEach { threads += "He has ${article(it.groupValues[1])} ${tidy(it.groupValues[1])} ${it.groupValues[2].lowercase()}." }
        rThread2.findAll(t).forEach { threads += "${it.groupValues[1].replaceFirstChar { c -> c.uppercase() }} he said: \"${tidy(it.value).take(80)}\"." }
        rThread3.findAll(t).forEach { threads += "He's ${tidy(it.value).substringAfter(' ').substringAfter(' ').let { s -> MemText.clip(s, 70) }}." }
        return Found(facts.distinctBy { MemText.norm(it.second) }, threads.distinctBy { MemText.norm(it) }.take(2))
    }

    private fun article(w: String) = if (w.trim().firstOrNull()?.lowercaseChar() in setOf('a', 'e', 'i', 'o', 'u')) "an" else "a"

    /** Fallback session summary when there's no model: what he talked about most + his last line. Pure. */
    fun heuristicSummary(xs: List<Exchange>): SessionSummary {
        val counts = HashMap<String, Int>()
        xs.forEach { e -> MemText.terms(e.user).forEach { counts[it] = (counts[it] ?: 0) + 1 } }
        val top = counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(3).map { it.key }
        val last = xs.lastOrNull()?.user?.let { MemText.clip(it.trim(), 90) }.orEmpty()
        val s = buildString {
            append("You talked ${xs.size} time${if (xs.size == 1) "" else "s"}")
            if (top.isNotEmpty()) append(" about ${top.joinToString(", ")}")
            append('.')
            if (last.isNotBlank()) append(" The last thing he said: \"$last\"")
        }
        val found = xs.map { heuristic(it.user) }
        return SessionSummary(s, found.flatMap { it.facts }, found.flatMap { it.threads }, emptyList(), "")
    }

    const val SUMMARY_MAX_TOKENS = 400

    fun summaryPrompt(persona: String): String =
        "You are $persona's memory keeper. Read this chat between him and $persona and update her journal. " +
            "Return ONLY JSON: {\"summary\": \"1-2 sentences, past tense, what happened between them, from her point of view (use 'he' and 'you')\", " +
            "\"facts\": [{\"text\": \"a short durable fact about HIM, e.g. 'His dog is named Rex.'\", \"category\": \"name|job|people|likes|place|health|goals|other\"}], " +
            "\"threads\": [\"things coming up he mentioned that she should ask about next time, e.g. 'His exam is Friday.'\"], " +
            "\"closed_threads\": [\"earlier threads he resolved in this chat\"], \"mood\": \"one word: how she felt at the end\"}. " +
            "Max 6 facts, max 3 threads. Only facts he actually said; never invent. No explicit sexual details."

    fun summaryRequest(xs: List<Exchange>, persona: String, openThreads: List<String>, key: String): XaiChat.Request {
        val chat = xs.takeLast(40).joinToString("\n") { "Him: ${it.user.take(300)}\n$persona: ${Tags.parse(it.reply).text.take(300)}" }.take(8000)
        val user = (if (openThreads.isEmpty()) "" else "Open threads before this chat: ${openThreads.joinToString("; ")}\n\n") + "Chat:\n$chat"
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", summaryPrompt(persona)))
            .put(JSONObject().put("role", "user").put("content", user))
        val body = JSONObject().put("model", XaiChat.MODEL).put("messages", messages).put("max_tokens", SUMMARY_MAX_TOKENS)
            .put("temperature", 0.2).put("reasoning_effort", XaiChat.REASONING).toString()
        return XaiChat.Request(XaiChat.URL, mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json"), body)
    }

    /**
     * Proxy mode: the proxy holds the key and writes the summary prompt itself; we send only the finished session
     * (same trimming as [summaryRequest]) and the open threads. Pure; unit-tested.
     */
    fun summaryProxyRequest(xs: List<Exchange>, persona: String, openThreads: List<String>, proxyUrl: String, installId: String): XaiChat.Request {
        val ex = JSONArray()
        xs.takeLast(40).forEach { ex.put(JSONObject().put("user", it.user.take(300)).put("reply", Tags.parse(it.reply).text.take(300))) }
        val body = JSONObject().put("persona", persona.take(20)).put("exchanges", ex).put("open_threads", JSONArray(openThreads.take(5).map { it.take(160) })).toString()
        return XaiChat.Request(ProxyConfig.summaryUrl(proxyUrl), ProxyConfig.headers(installId), body)
    }

    /** Tolerates code fences and stray text. Pure; unit-tested. */
    fun parseSummary(raw: String): SessionSummary? {
        val t = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val i = t.indexOf('{'); val j = t.lastIndexOf('}')
        if (i < 0 || j <= i) return null
        return try {
            val o = JSONObject(t.substring(i, j + 1))
            val facts = o.optJSONArray("facts")?.let { a -> (0 until a.length()).mapNotNull { k ->
                val f = a.opt(k)
                when (f) {
                    is JSONObject -> f.optString("text").trim().takeIf { it.length in 4..160 }?.let { f.optString("category", "other").ifBlank { "other" } to it }
                    is String -> f.trim().takeIf { it.length in 4..160 }?.let { "other" to it }
                    else -> null
                } } }.orEmpty().take(6)
            fun strs(k: String, n: Int) = o.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).trim().takeIf { s -> s.length in 4..160 } } }.orEmpty().take(n)
            val summary = o.optString("summary").trim().take(400)
            if (summary.isBlank() && facts.isEmpty()) null
            else SessionSummary(summary, facts, strs("threads", 3), strs("closed_threads", 5), o.optString("mood").trim().lowercase().take(20))
        } catch (_: Exception) { null }
    }
}

// ------------------------------------------------------------------------------------------------------------------
// Retrieval (complaint: "forgets me") — most relevant facts for THIS turn, not just the last 8 messages.
// ------------------------------------------------------------------------------------------------------------------
object MemoryRetrieval {
    data class Scored(val fact: MemoryFact, val score: Double)

    private const val DAY = 86_400_000.0
    private val CATEGORY_CUES = mapOf(
        "name" to setOf("name", "call", "who"), "job" to setOf("work", "job", "shift", "boss", "career"),
        "people" to setOf("family", "dog", "cat", "son", "daughter", "wife", "mom", "dad", "kid", "pet", "brother", "sister"),
        "place" to setOf("live", "home", "city", "town", "from"), "likes" to setOf("favorite", "like", "love", "hate", "fan"),
    )

    /** Scores every fact against what he just said (+ a bit of the last two turns). Pure; unit-tested. */
    fun rank(facts: List<MemoryFact>, query: String, context: List<String> = emptyList(), now: Long): List<Scored> {
        val q = MemText.terms(query); val ctx = context.flatMap { MemText.terms(it) }.toSet() - q
        val rawQ = query.lowercase()
        return facts.map { f ->
            val ft = MemText.terms(f.text)
            val hitQ = ft.count { it in q }; val hitC = ft.count { it in ctx }
            var s = (hitQ * 1.0 + hitC * 0.4) / sqrt(ft.size.coerceAtLeast(1).toDouble())
            CATEGORY_CUES[f.category]?.let { cues -> if (cues.any { rawQ.contains(it) }) s += 0.35 }
            if (f.kind == FactKind.PINNED) s += 0.6
            if (f.kind == FactKind.MILESTONE) s -= 0.15
            val ageDays = ((now - maxOf(f.createdAt, f.lastUsedAt)).coerceAtLeast(0)) / DAY
            s += 0.25 * exp(-ageDays / 14.0)
            s += 0.03 * f.uses.coerceAtMost(5)
            Scored(f, s)
        }.sortedWith(compareByDescending<Scored> { it.score }.thenByDescending { it.fact.createdAt })
    }

    /** A fact must clear this to ride a turn on its own merits: pinned, or it shares words with what he just said / the last turns, or it is brand new. */
    const val RELEVANCE_FLOOR = 0.3
    /** Facts that still ride when nothing clears the floor, so she always knows the basics (name, job). */
    const val BASELINE_FACTS = 2
    const val MAX_FACTS_PER_TURN = 8

    /**
     * Greedy: best-scored facts that fit [budgetTokens], at most [max]. Only facts above [floor] ride (plus the top [baseline] so she is never blank);
     * sending all the journal every turn was most of its token cost. Never exceeds the budget. Pure; unit-tested.
     */
    fun select(facts: List<MemoryFact>, query: String, context: List<String>, budgetTokens: Int, now: Long, max: Int = MAX_FACTS_PER_TURN,
               floor: Double = RELEVANCE_FLOOR, baseline: Int = BASELINE_FACTS): List<MemoryFact> {
        val out = mutableListOf<MemoryFact>(); var used = 0
        for ((i, sc) in rank(facts, query, context, now).withIndex()) {
            if (out.size >= max) break
            if (sc.score < floor && i >= baseline) break // ranked best-first, so nothing after this clears it either
            val cost = MemText.tokens("- ${sc.fact.text}\n")
            if (used + cost > budgetTokens) continue
            out += sc.fact; used += cost
        }
        return out
    }
}

// ------------------------------------------------------------------------------------------------------------------
// Persona pin (complaint: "an update turned her into a stranger")
// ------------------------------------------------------------------------------------------------------------------
object PersonaPinning {
    const val LOC = "{LOCATION}"
    /** Bump only when the base text or voice card is deliberately changed. Saved journals keep the version they pinned. */
    const val VERSION = "persona-1"
    fun current(now: Long): PersonaPin = PersonaPin(VERSION, PersonaBase.base(LOC), VoiceCard.MIO, now)
    fun updateAvailable(pin: PersonaPin?): Boolean = pin != null && (pin.version != VERSION || pin.baseTemplate != PersonaBase.base(LOC) || pin.voiceCard != VoiceCard.MIO)
}

/** Her voice in one card, re-sent at the END of every system prompt (recency keeps it from flattening over long chats). */
object VoiceCard {
    /** Placeholder voice card. The shipped app's real persona/voice text is private and not part of this tree: supply your own. */
    const val MIO =
        "Stay in character every message. Keep your own details coming up naturally, vary how you open, " +
            "and never sound like a generic assistant: no \"How can I help\", no \"As an AI\", no lists."
}

/** Catches the flattening that players complain about after ~50 messages. Pure; unit-tested. */
object StyleGuard {
    private val GENERIC = listOf(
        "as an ai", "i'm here to help", "i am here to help", "how can i help", "how can i assist", "is there anything else", "i understand how you feel",
        "it's important to", "it is important to", "feel free to", "i'm just an ai", "language model", "certainly!", "absolutely! i", "great question",
    )
    private val QUIRKS = listOf("*", "hmph")

    data class Report(val replies: Int, val genericHits: Int, val quirkRate: Double, val repeatedOpeners: Int, val questionRate: Double, val avgWords: Double,
                      val repeatedPhrase: String = "", val phraseRepeats: Int = 0) {
        /** 0..1, higher = more in character. */
        val score: Double get() = if (replies == 0) 1.0 else
            (1.0 - (genericHits.toDouble() / replies).coerceAtMost(1.0)) * 0.5 + quirkRate.coerceAtMost(1.0) * 0.3 + (1.0 - ((repeatedOpeners + phraseRepeats).toDouble() / replies).coerceAtMost(1.0)) * 0.2
    }

    /** The 4-word phrase that shows up in the most replies (a verbal tic), and in how many beyond the first. */
    fun repeatedPhrase(replies: List<String>): Pair<String, Int> {
        val words = replies.map { r -> MemText.norm(Tags.parse(r).text).split(' ').filter { it.isNotBlank() } }
        for (n in 6 downTo 4) { // longest repeated phrase first, so "tell me i am beautiful" beats "tell me i am"
            val counts = HashMap<String, Int>()
            words.forEach { w -> (0..w.size - n).map { w.subList(it, it + n).joinToString(" ") }.toSet().forEach { counts[it] = (counts[it] ?: 0) + 1 } }
            val best = counts.entries.filter { it.value >= 3 }.maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            if (best != null) return best.key to best.value - 1
        }
        return "" to 0
    }

    fun generic(reply: String): Boolean { val r = reply.lowercase(); return GENERIC.any { r.contains(it) } }
    fun quirky(reply: String): Boolean { val r = reply.lowercase(); return QUIRKS.any { r.contains(it) } || Kaomoji.count(reply) > 0 }
    fun opener(reply: String): String = MemText.norm(Tags.parse(reply).text).split(' ').filter { it.isNotBlank() }.take(2).joinToString(" ")

    fun report(replies: List<String>): Report {
        if (replies.isEmpty()) return Report(0, 0, 1.0, 0, 0.0, 0.0)
        val openers = replies.map { opener(it) }.filter { it.isNotBlank() }
        val repeated = openers.groupingBy { it }.eachCount().values.sumOf { if (it > 1) it - 1 else 0 }
        val words = replies.map { Tags.parse(it).text.split(Regex("\\s+")).count { w -> w.isNotBlank() } }
        val (phrase, reps) = repeatedPhrase(replies)
        return Report(replies.size, replies.count { generic(it) }, replies.count { quirky(it) }.toDouble() / replies.size, repeated,
            replies.count { Tags.parse(it).text.trimEnd().endsWith("?") }.toDouble() / replies.size, words.average(), phrase, reps)
    }

    /** Extra steer for the next turn when her last replies have gone flat. Empty when she's fine. */
    fun reanchor(recentReplies: List<String>): String {
        val last = recentReplies.takeLast(6)
        if (last.size < 3) return ""
        val r = report(last); val out = mutableListOf<String>()
        if (r.genericHits > 0) out += "You slipped into assistant-speak lately; drop it and talk like yourself."
        if (r.repeatedOpeners >= 2) out += "You've been starting replies the same way (\"${last.map { opener(it) }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key}\"); open differently."
        if (r.phraseRepeats >= 2) out += "You keep saying \"${r.repeatedPhrase}\"; it's turning into a tic, drop it for a while and find a new bit."
        if (r.quirkRate < 0.2 && last.size >= 5) out += "You've gone a bit bland: tease him or let one of your own details slip in."
        if (r.questionRate >= 0.99 && last.size >= 5) out += "Not every reply needs a question; sometimes just react."
        return out.joinToString(" ")
    }
}

// ------------------------------------------------------------------------------------------------------------------
// Session briefing (the core mechanic)
// ------------------------------------------------------------------------------------------------------------------
object SessionBriefing {
    const val SESSION_GAP_MS = 30 * 60_000L
    const val THREAD_TTL_DAYS = 10L
    const val HEAD = "BRIEFING (you reread your journal before he showed up):\n"
    const val TAIL = "\nEarly on, naturally bring up ONE of these like someone who remembers (don't recite them, never mention a journal)."
    /** Just the dated lines of a built briefing, without our wrapper wording (the proxy adds its own). */
    fun body(full: String): String {
        val lines = full.trim().lines().toMutableList()
        if (lines.firstOrNull()?.let { it.startsWith("SESSION BRIEFING") || it.startsWith("BRIEFING") } == true) lines.removeAt(0) // also strips briefings saved by older builds
        if (lines.lastOrNull()?.let { it.startsWith("Pick up where you left off") || it.startsWith("Early on, naturally") } == true) lines.removeAt(lines.lastIndex)
        return lines.joinToString("\n").trim()
    }

    /** After the opening exchanges the full briefing has done its job; what's left worth carrying is the open threads. "" when there are none. Pure; unit-tested. */
    fun compact(s: JournalState, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val threads = openThreads(s, now).take(2)
        if (threads.isEmpty()) return ""
        return "Still open from before (ask if it fits): " + threads.joinToString(" ") { threadLine(it, now, zone) }
    }

    fun relative(then: Long, now: Long, zone: ZoneId): String {
        val a = Instant.ofEpochMilli(then).atZone(zone); val b = Instant.ofEpochMilli(now).atZone(zone)
        val days = ChronoUnit.DAYS.between(a.toLocalDate(), b.toLocalDate())
        val part = when (a.hour) { in 5..11 -> "morning"; in 12..16 -> "afternoon"; in 17..21 -> "evening"; else -> "night" }
        return when {
            days <= 0L -> { val mins = (now - then) / 60_000; if (mins < 120) "earlier today, ${mins.coerceAtLeast(1)} minutes ago" else "earlier today ($part)" }
            days == 1L -> if (part == "night" || part == "evening") "last night" else "yesterday $part"
            days < 7L -> "${a.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }} $part ($days days ago)"
            days < 14L -> "about a week ago"
            else -> "$days days ago"
        }
    }

    private val WEEKDAYS = java.time.DayOfWeek.values().associateBy { it.name.lowercase() }
    private val DAY_WORD = Regex("\\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b", RegexOption.IGNORE_CASE)

    /**
     * Resolves a weekday in a thread ("exam friday") against today, so the model never has to do the calendar math (it once opened with
     * "how did your exam go?" the day before). "" when the text names no weekday. Pure; unit-tested.
     */
    fun dateNote(text: String, said: Long, now: Long, zone: ZoneId): String {
        val day = DAY_WORD.find(text)?.value?.lowercase()?.let { WEEKDAYS[it] } ?: return ""
        val saidDate = Instant.ofEpochMilli(said).atZone(zone).toLocalDate()
        val target = saidDate.plusDays(((day.value - saidDate.dayOfWeek.value + 7) % 7).toLong().let { if (it == 0L) 7L else it }) // the next such day after he said it
        val diff = ChronoUnit.DAYS.between(Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), target)
        val label = day.name.lowercase().replaceFirstChar { it.uppercase() }
        return when {
            diff == 0L -> "$label is TODAY"
            diff == 1L -> "$label is TOMORROW, not happened yet"
            diff > 1L -> "$label is in $diff days, not happened yet"
            diff == -1L -> "$label was yesterday, already happened"
            else -> "$label was ${-diff} days ago, already happened"
        }
    }

    fun threadLine(t: OpenThread, now: Long, zone: ZoneId): String {
        val note = dateNote(t.text, t.createdAt, now, zone)
        return "${t.text.trimEnd('.')} (he said this ${relative(t.createdAt, now, zone)}${if (note.isBlank()) "" else "; $note"})."
    }

    fun openThreads(s: JournalState, now: Long): List<OpenThread> =
        s.threads.filter { !it.closed && now - it.createdAt < THREAD_TTL_DAYS * 86_400_000L }.sortedByDescending { it.createdAt }

    /**
     * What she rereads before he shows up. Empty when there's no previous session (first chat ever).
     * Phrased as data about the past, with one natural instruction at the end. Pure; unit-tested.
     */
    fun build(s: JournalState, now: Long, zone: ZoneId = ZoneId.systemDefault(), maxChars: Int = 700): String {
        val lastSession = s.events.lastOrNull { it.type == "session" } ?: return ""
        val lines = mutableListOf<String>()
        val today = Instant.ofEpochMilli(now).atZone(zone)
        lines += "Today is ${today.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }}, ${today.month.name.lowercase().replaceFirstChar { it.uppercase() }} ${today.dayOfMonth}."
        lines += "Last time you two talked was ${relative(lastSession.at, now, zone)}: ${lastSession.text}"
        if (s.lastMood.isNotBlank()) lines += "When he left you were feeling ${s.lastMood}."
        val threads = openThreads(s, now).take(3)
        if (threads.isNotEmpty()) lines += "Open threads to ask about: " + threads.joinToString(" ") { threadLine(it, now, zone) } +
            " Check the date before assuming it already happened."
        val pinned = s.facts.filter { it.kind == FactKind.PINNED }.take(3)
        if (pinned.isNotEmpty()) lines += "He asked you to always remember: " + pinned.joinToString(" ") { it.text }
        s.events.lastOrNull { it.type == "milestone" && it.at > now - 5 * 86_400_000L }?.let { lines += "Recent milestone: ${it.text}" }
        val head = HEAD; val tail = TAIL
        val room = maxChars - head.length - tail.length
        // too long: drop the least useful lines (milestone, then mood) before ever clipping into the threads or pinned facts
        for (prefix in listOf("Recent milestone", "When he left")) {
            if (lines.sumOf { it.length + 3 } > room) lines.removeAll { it.startsWith(prefix) }
        }
        var body = lines.joinToString("\n") { "- $it" }
        if (body.length > room) body = MemText.clip(body, room.coerceAtLeast(40))
        return head + body + tail
    }

    /** No model / offline: still open like she remembers. Pure; unit-tested. */
    fun offlineOpener(s: JournalState, now: Long): String? {
        openThreads(s, now).firstOrNull()?.let { t ->
            val what = t.text.removePrefix("He has ").removePrefix("His ").trimEnd('.')
            return "[happy] *perks up* You're back! Okay, first things first: how did it go? The $what thing. I've been wondering."
        }
        s.facts.firstOrNull { it.kind == FactKind.PINNED }?.let { return "[relaxed] There you are. I didn't forget, you know: ${it.text.trimEnd('.')}. Now tell me about your day." }
        val last = s.events.lastOrNull { it.type == "session" } ?: return null
        return "[happy] You came back~ I was just thinking about last time. ${MemText.clip(last.text, 80)} So... what are we doing today?"
    }

    /** The user turn that asks the model for a "picks up where we left off" opener when he opens the app. */
    const val OPENER_CUE = "(He just opened the app and hasn't said anything yet. Greet him first in 1-2 sentences and naturally pick up ONE thing from your session briefing.)"
}

// ------------------------------------------------------------------------------------------------------------------
// The prompt block that goes in every turn
// ------------------------------------------------------------------------------------------------------------------
object BondMemory {
    /** Ceiling for the journal block while the session is young: briefing + relevant facts + voice card. Measured use is well under it. */
    const val DIRECT_BUDGET = 450
    /** Once the opening exchanges are past, the full briefing drops to its open threads and the ceiling falls to this. */
    const val LATE_BUDGET = 300
    const val BRIEFING_FULL_EXCHANGES = 4
    /** Same as direct: the proxy appends the voice card itself, but its tokens still count against the budget so both paths stay in step. */
    const val PROXY_BUDGET = DIRECT_BUDGET

    /**
     * What the journal contributes to one turn, kept in pieces so a direct-key build can paste it into its own system prompt
     * and a proxy build can send the same pieces to the proxy (which wraps them in its own wording). Memory stays on the phone.
     * [briefing] is the full SessionBriefing text (head + body + tail); [voice] is blank when the server owns the voice card.
     */
    data class Parts(val briefing: String = "", val facts: List<String> = emptyList(), val voice: String = "", val steer: String = "") {
        val tail: String get() = listOf(voice, steer).filter { it.isNotBlank() }.joinToString(" ")
        val isEmpty: Boolean get() = briefing.isBlank() && facts.isEmpty() && tail.isBlank()
    }

    const val STEER_HEADER = "Style reminder about your last few replies (from the app; only the style advice applies):"
    const val FACTS_HEADER = "Things you know about him (from your journal):\n"

    /**
     * Briefing (fixed for the session) + facts retrieved for this message + voice card + drift re-anchor, all within [budgetTokens].
     * [includeVoice] false (proxy mode): the proxy appends the voice card itself, so we reserve room for it but don't send it.
     * Pure; unit-tested.
     */
    fun parts(s: JournalState, userText: String, history: List<Exchange>, budget: Int, now: Long, includeVoice: Boolean = true): Parts {
        val late = (s.session?.exchanges ?: 0) >= BRIEFING_FULL_EXCHANGES
        val budgetTokens = if (late) minOf(budget, LATE_BUDGET) else budget
        var left = budgetTokens
        val voice = s.pin?.voiceCard ?: VoiceCard.MIO
        val anchor = StyleGuard.reanchor(history.map { it.reply })
        // The voice card rides every turn unless the budget is too small to hold it and still leave room for memory. The drift re-anchor
        // rides with it, trimmed to whole sentences so it can never push the voice card out.
        val voiceFits = MemText.tokens(voice) + 2 <= budgetTokens / 2
        val anchorRoom = (budgetTokens * 6 / 10) - MemText.tokens(voice) - 2
        val anchorShown = if (voiceFits) fitSentences(anchor, anchorRoom) else ""
        val fits = voiceFits
        if (fits) left -= MemText.tokens(voice) + 2 + (if (anchorShown.isBlank()) 0 else MemText.tokens(anchorShown) + 1)
        var brief = if (late) SessionBriefing.compact(s, now) else s.session?.briefing.orEmpty()
        if (brief.isNotBlank() && left > 40) {
            if (MemText.tokens(brief) > left / 2) brief = MemText.clip(brief, (left / 2) * 4)
            left -= MemText.tokens(brief) + 1
        } else brief = ""
        val ctx = history.takeLast(2).flatMap { listOf(it.user, it.reply) }
        var facts = emptyList<String>()
        if (left > MemText.tokens(FACTS_HEADER) + 8) {
            facts = MemoryRetrieval.select(s.facts.filter { it.kind != FactKind.MILESTONE || it.remembered }, userText, ctx, left - MemText.tokens(FACTS_HEADER), now).map { it.text }
        }
        return Parts(brief, facts, if (fits && includeVoice) voice else "", anchorShown)
    }

    /** Whole sentences of [text] that fit in [maxTokens] (nothing when even the first doesn't). */
    fun fitSentences(text: String, maxTokens: Int): String {
        if (text.isBlank() || maxTokens <= 0) return ""
        val out = StringBuilder()
        for (sent in text.split(Regex("(?<=[.!?])\\s+"))) {
            val next = if (out.isEmpty()) sent else "$out $sent"
            if (MemText.tokens(next) > maxTokens) break
            out.clear(); out.append(next)
        }
        return out.toString()
    }

    /** The direct-key system-prompt block (what the app pastes after its own prompt). Pure. */
    fun compose(p: Parts): String {
        val out = mutableListOf<String>()
        if (p.briefing.isNotBlank()) out += p.briefing
        if (p.facts.isNotEmpty()) out += FACTS_HEADER + p.facts.joinToString("\n") { "- $it" }
        if (p.tail.isNotBlank()) out += p.tail
        return out.joinToString("\n")
    }

    fun block(s: JournalState, userText: String, history: List<Exchange>, budgetTokens: Int, now: Long, includeVoice: Boolean = true): String =
        compose(parts(s, userText, history, budgetTokens, now, includeVoice))
}

// ------------------------------------------------------------------------------------------------------------------
// Storage: one JSON file on the phone, like memory.json and diary.json.
// ------------------------------------------------------------------------------------------------------------------
class BondJournalStore(private val file: File, private val clock: () -> Long = { System.currentTimeMillis() }, private val zone: ZoneId = ZoneId.systemDefault()) {
    companion object {
        const val MAX_FACTS = 300; const val MAX_EVENTS = 500; const val MAX_THREADS = 60
        fun forDir(dir: File) = BondJournalStore(File(dir, "bond_journal.json"))
    }
    private var st = JournalState()
    private var seq = 0
    /** False after a RESET so the first save does not overwrite a (quarantined/missing) backup with an empty file. */
    private var keepBackup = true
    /** Last load result, for tests and the repair banner. */
    var health: FileHealth = FileHealth.EMPTY; private set

    init { load(); var dirty = false; if (st.pin == null) { st = st.copy(pin = PersonaPinning.current(clock())); dirty = true }; if (health == FileHealth.RECOVERED || health == FileHealth.RESET || dirty) save() }

    @Synchronized fun state(): JournalState = st
    @Synchronized fun dismissNotice() { if (st.notice.isNotBlank()) { st = st.copy(notice = ""); save() } }
    private fun newId(p: String) = "$p${clock().toString(36)}${(seq++).toString(36)}"

    // ---- facts ----
    /** Adds or merges a fact (same wording or one containing the other). Returns the stored fact. */
    @Synchronized fun addFact(text: String, kind: FactKind = FactKind.AUTO, category: String = "", source: String = "chat"): MemoryFact? {
        val clean = text.trim().replace(Regex("\\s+"), " ").take(200)
        if (clean.length < 3) return null
        val n = MemText.norm(clean)
        val same = st.facts.firstOrNull { val m = MemText.norm(it.text); m == n || (m.length > 12 && n.length > 12 && (m.contains(n) || n.contains(m))) ||
            (it.category == category && category in setOf("name", "place") && kind == FactKind.AUTO && it.kind == FactKind.AUTO) }
        val f = if (same != null) {
            // never downgrade a pinned fact; a longer version of the same fact wins; a new name/job/place replaces the old one
            val keepPinned = same.kind == FactKind.PINNED && kind != FactKind.PINNED
            same.copy(text = if (keepPinned || same.source == "edited") same.text else if (category in setOf("name", "place") || source == "summary" || (same.source != "summary" && clean.length >= same.text.length)) clean else same.text,
                kind = if (keepPinned) same.kind else if (kind == FactKind.PINNED) kind else same.kind, lastUsedAt = clock())
        } else MemoryFact(newId("f"), clean, kind, category, clock(), source = source)
        val list = (st.facts.filter { it.id != f.id } + f)
        st = st.copy(facts = trimFacts(list)); save(); return f
    }
    private fun trimFacts(list: List<MemoryFact>): List<MemoryFact> {
        if (list.size <= MAX_FACTS) return list
        val drop = list.filter { it.kind == FactKind.AUTO }.sortedBy { maxOf(it.createdAt, it.lastUsedAt) }.take(list.size - MAX_FACTS).map { it.id }.toSet()
        return list.filter { it.id !in drop }
    }
    @Synchronized fun editFact(id: String, text: String): Boolean {
        val f = st.facts.firstOrNull { it.id == id } ?: return false
        val t = text.trim().take(200); if (t.length < 3) return false
        st = st.copy(facts = st.facts.map { if (it.id == id) it.copy(text = t, source = "edited") else it }); save(); return f.text != t
    }
    @Synchronized fun deleteFact(id: String): Boolean {
        if (st.facts.none { it.id == id }) return false
        st = st.copy(facts = st.facts.filter { it.id != id }); save(); return true
    }
    @Synchronized fun setPinned(id: String, pinned: Boolean): Boolean {
        if (st.facts.none { it.id == id }) return false
        st = st.copy(facts = st.facts.map { if (it.id == id) it.copy(kind = if (pinned) FactKind.PINNED else FactKind.AUTO) else it }); save(); return true
    }

    // ---- threads / events ----
    @Synchronized fun addThread(text: String, source: String = "chat"): OpenThread? {
        val t = text.trim().take(160).let { if (it.endsWith(".") || it.endsWith("?") || it.endsWith("!")) it else "$it." }; if (t.length < 5) return null
        val n = MemText.norm(t)
        st.threads.firstOrNull { !it.closed && MemText.norm(it.text) == n }?.let { return it }
        // same plan in other words ("His BSN exam on Friday" vs "He has a big exam friday"): keep one, the longer wording
        val tt = MemText.terms(t)
        st.threads.firstOrNull { !it.closed && MemText.terms(it.text).let { o -> o.count { w -> w in tt } >= minOf(2, o.size, tt.size) } }?.let { old ->
            val keep = if (source == "summary" || t.length > old.text.length) old.copy(text = t) else old
            st = st.copy(threads = st.threads.map { if (it.id == old.id) keep else it }); save(); return keep
        }
        val th = OpenThread(newId("t"), t, clock())
        st = st.copy(threads = (st.threads + th).takeLast(MAX_THREADS)); save(); return th
    }
    @Synchronized fun closeThread(id: String) { st = st.copy(threads = st.threads.map { if (it.id == id) it.copy(closed = true, closedAt = clock()) else it }); save() }
    @Synchronized fun log(type: String, text: String, mood: String = "") { st = st.copy(events = (st.events + JournalEvent(clock(), type, text.take(400), mood)).takeLast(MAX_EVENTS)); save() }
    /** A milestone is both a log event and a collectible moment. */
    @Synchronized fun milestone(text: String) {
        log("milestone", text)
        val f = MemoryFact(newId("m"), text.take(200), FactKind.MILESTONE, "milestone", clock(), remembered = true, rememberedAt = clock(), source = "milestone")
        st = st.copy(facts = trimFacts(st.facts + f)); save()
    }

    // ---- sessions (the review happens here) ----
    data class TurnStart(val newSession: Boolean, val briefing: String, val previous: SessionState?)

    /**
     * Call before every message he sends and when the app opens. A gap over [SessionBriefing.SESSION_GAP_MS] closes the last session
     * (heuristic summary unless the model already summarized it) and starts a new one with a fresh briefing.
     */
    @Synchronized fun beginTurn(previousExchanges: (SessionState) -> List<Exchange> = { emptyList() }): TurnStart {
        val now = clock()
        val cur = st.session
        if (cur != null && now - cur.lastAt <= SessionBriefing.SESSION_GAP_MS) return TurnStart(false, cur.briefing, null)
        if (cur != null && cur.exchanges > 0 && !cur.summarized) applySummary(MemoryExtract.heuristicSummary(previousExchanges(cur)), cur, now)
        val brief = SessionBriefing.build(st, now, zone)
        st = st.copy(session = SessionState(now, now, 0, false, brief)); save()
        return TurnStart(true, brief, cur)
    }

    /** After each exchange: rules-based extraction, thread follow-ups, "she remembers" moments, mood. Returns facts she just recalled. */
    @Synchronized fun recordExchange(e: Exchange, mood: String?): List<MemoryFact> {
        val now = clock()
        val sess = st.session ?: SessionState(now, now)
        // he followed up on an open thread from an earlier session -> closed
        val uTerms = MemText.terms(e.user)
        st.threads.filter { !it.closed && it.createdAt < sess.startedAt }.forEach { th ->
            val tt = MemText.terms(th.text); if (tt.isNotEmpty() && tt.count { it in uTerms } >= minOf(2, tt.size)) closeThread(th.id)
        }
        val found = MemoryExtract.heuristic(e.user)
        found.facts.forEach { (cat, text) -> addFact(text, FactKind.AUTO, cat) }
        found.threads.forEach { addThread(it) }
        // "she remembers": her reply brings up a fact learned in an EARLIER session
        val rTerms = MemText.terms(Tags.parse(e.reply).text)
        val recalled = st.facts.filter { f ->
            if (f.kind == FactKind.MILESTONE || f.remembered || f.createdAt >= sess.startedAt) return@filter false
            val ft = MemText.terms(f.text)
            val named = MemText.properTerms(f.text).any { it in rTerms }
            ft.isNotEmpty() && (named || ft.count { it in rTerms } >= minOf(2, ft.size)) && ft.any { it in rTerms && it !in uTerms }
        }
        if (recalled.isNotEmpty()) {
            val ids = recalled.map { it.id }.toSet()
            st = st.copy(facts = st.facts.map { if (it.id in ids) it.copy(remembered = true, rememberedAt = now, uses = it.uses + 1, lastUsedAt = now) else it })
            recalled.forEach { log("remembered", "She remembered: ${it.text}") }
        }
        st = st.copy(lastMood = mood?.takeIf { it.isNotBlank() } ?: st.lastMood, session = sess.copy(lastAt = now, exchanges = sess.exchanges + 1)); save()
        return recalled
    }

    /** Merges a session summary (LLM or heuristic) and logs the session. Marks it summarized. */
    @Synchronized fun applySummary(sum: SessionSummary, of: SessionState? = st.session, now: Long = clock()) {
        sum.facts.forEach { (cat, text) -> addFact(text, FactKind.AUTO, cat, source = "summary") }
        sum.threads.forEach { addThread(it, "summary") }
        sum.closedThreads.forEach { c -> val ct = MemText.terms(c); st.threads.filter { !it.closed }.firstOrNull { th -> MemText.terms(th.text).count { it in ct } >= 2 }?.let { closeThread(it.id) } }
        val at = of?.lastAt ?: now
        // replace an earlier summary of the same session (heuristic first, model later)
        val ev = st.events.filterNot { it.type == "session" && of != null && it.at == at }
        st = st.copy(events = (ev + JournalEvent(at, "session", sum.summary.ifBlank { "You talked for a bit." }, sum.mood)).sortedBy { it.at }.takeLast(MAX_EVENTS),
            lastMood = sum.mood.ifBlank { st.lastMood },
            session = st.session?.let { s -> if (of != null && s.startedAt == of.startedAt) s.copy(summarized = true) else s })
        save()
    }

    /** He chose to move her to the newest persona text from an app update. */
    @Synchronized fun adoptCurrentPersona() { st = st.copy(pin = PersonaPinning.current(clock())); log("note", "Persona updated to ${PersonaPinning.VERSION}"); save() }
    /** Reset memory: chats, facts, log and threads go; the persona pin stays (who she is doesn't reset). */
    @Synchronized fun clear() { st = JournalState(pin = st.pin); save() }
    /** Debug/demo seeding and tests only. */
    @Synchronized fun replace(state: JournalState) { st = state.copy(pin = state.pin ?: st.pin); save() }

    // ---- file ----
    private fun load() {
        val (o, health, _) = JsonFile.read(file, clock())
        this.health = health
        keepBackup = health != FileHealth.RESET
        if (o == null) {
            st = JournalState(notice = JsonFile.notice("journal", health))
            return
        }
        fun <T> arr(k: String, f: (JSONObject) -> T) = o.optJSONArray(k)?.let { a ->
            (0 until a.length()).mapNotNull { i -> try { f(a.getJSONObject(i)) } catch (_: Exception) { null } }
        }.orEmpty()
        val notice = o.optString("notice").ifBlank { JsonFile.notice("journal", health) }
        st = JournalState(arr("facts", MemoryFact::from), arr("events", JournalEvent::from), arr("threads", OpenThread::from), o.optString("mood"),
            o.optJSONObject("pin")?.let { try { PersonaPin.from(it) } catch (_: Exception) { null } },
            o.optJSONObject("session")?.let { try { SessionState.from(it) } catch (_: Exception) { null } },
            notice)
    }
    private fun save() {
        val o = JSONObject().put("v", 1).put("mood", st.lastMood).put("notice", st.notice)
            .put("facts", JSONArray().also { a -> st.facts.forEach { a.put(it.toJson()) } })
            .put("events", JSONArray().also { a -> st.events.forEach { a.put(it.toJson()) } })
            .put("threads", JSONArray().also { a -> st.threads.forEach { a.put(it.toJson()) } })
        st.pin?.let { o.put("pin", it.toJson()) }; st.session?.let { o.put("session", it.toJson()) }
        JsonFile.write(file, o.toString(), keepBackup)
        keepBackup = true
    }
}
