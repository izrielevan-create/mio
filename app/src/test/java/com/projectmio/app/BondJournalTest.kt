package com.projectmio.app

import org.junit.Assert.*
import org.junit.Test

class BondJournalTest {
    private val now = 1_800_000_000_000L

    @Test fun heuristicExtractsNameJobPetAndUpcomingThread() {
        val f = MemoryExtract.heuristic("My name is Sam. I'm a nurse and my dog is named Rex. I have an exam on friday.")
        val texts = f.facts.map { it.second }
        assertTrue(texts.any { it.contains("Sam") })
        assertTrue(texts.any { it.contains("nurse", ignoreCase = true) })
        assertTrue(texts.any { it.contains("Rex") })
        assertTrue(f.threads.any { it.contains("exam", ignoreCase = true) })
    }

    @Test fun retrievalRanksRelevantFactsFirstAndRespectsTheTokenBudget() {
        val facts = listOf(
            MemoryFact("1", "His dog is named Rex.", FactKind.AUTO, "people", now - 1_000),
            MemoryFact("2", "He likes black coffee.", FactKind.AUTO, "likes", now - 1_000),
            MemoryFact("3", "He works nights.", FactKind.AUTO, "job", now - 1_000),
        )
        val ranked = MemoryRetrieval.rank(facts, "how is my dog Rex doing", emptyList(), now)
        assertEquals("1", ranked.first().fact.id)
        val picked = MemoryRetrieval.select(facts, "how is my dog Rex doing", emptyList(), budgetTokens = 8, now = now)
        assertTrue(picked.sumOf { MemText.tokens("- ${it.text}\n") } <= 8)
    }

    @Test fun summaryJsonParsesEvenInsideCodeFences() {
        val raw = "```json\n{\"summary\":\"They talked about his week.\",\"facts\":[{\"text\":\"His dog is Rex.\",\"category\":\"people\"}],\"threads\":[\"His exam is Friday.\"],\"closed_threads\":[],\"mood\":\"warm\"}\n```"
        val s = MemoryExtract.parseSummary(raw)!!
        assertEquals("warm", s.mood)
        assertEquals(1, s.facts.size)
        assertEquals(listOf("His exam is Friday."), s.threads)
    }

    @Test fun summaryProxyRequestSendsNoProviderKey() {
        val req = MemoryExtract.summaryProxyRequest(listOf(Exchange("hi", "hello")), "Friend", emptyList(), "https://p.test", "install-1234567890")
        assertEquals("https://p.test/v1/journal/summary", req.url)
        assertFalse(req.headers.keys.any { it.equals("Authorization", true) })
    }
}
