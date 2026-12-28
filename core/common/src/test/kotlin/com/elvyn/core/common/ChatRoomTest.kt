package com.elvyn.core.common

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatRoomTest {
    private val mib = 1024L * 1024
    private val gib = 1024 * mib
    private val everyday = 1_600 * mib // Gemma 4 E2B without the part that stays in storage

    private fun room(weights: Long, phone: Double, free: Double, trained: Int? = 131_072, profile: PerformanceProfile = PerformanceProfile.BALANCED, freed: Long = 0) =
        ChatRoom.automatic(weights, trained, profile, PhoneMemory((phone * gib).toLong(), (free * gib).toLong()), freed)

    @Test
    fun theRoomFollowsThePhone() {
        assertEquals("a Nothing Phone (2a) Plus with 12 GB", 16_384, room(everyday, 11.0, 6.0))
        assertEquals(8_192, room(everyday, 7.4, 4.0))
        assertEquals(8_192, room(everyday, 5.6, 3.0))
        assertEquals(4_096, room(500 * mib, 3.7, 1.5))
        assertEquals("a small phone with a model that only just fits gets less room instead of no model", 2_048, room(1_190 * mib, 2.7, 0.5))
    }

    @Test
    fun moreRoomNeverCostsTheFastCopyOfTheWeights() {
        val memory = PhoneMemory(11 * gib, 3 * gib)
        val picked = ChatRoom.automatic(3_450 * mib, 131_072, PerformanceProfile.BALANCED, memory)
        assertEquals(4_096, picked)
        assertEquals(ModelFit.Copy, ModelFit.check(3_450 * mib, picked, memory))
        assertEquals("what the last model leaves counts", 16_384, ChatRoom.automatic(3_450 * mib, 131_072, PerformanceProfile.BALANCED, memory, freed = 3 * gib))
        assertEquals("a model that has to be read from storage anyway", 4_096, room(5 * gib, 11.0, 3.0))
    }

    @Test
    fun theModelAndTheProfileSetTheLimit() {
        assertEquals(2_048, room(everyday, 11.0, 6.0, trained = 2_048))
        assertEquals(1_024, room(everyday, 11.0, 6.0, trained = 1_024))
        assertEquals("nothing is known about the model", 4_096, room(everyday, 11.0, 6.0, trained = null))
        assertEquals(4_096, room(everyday, 11.0, 6.0, profile = PerformanceProfile.EFFICIENCY))
        assertEquals("Fastest takes twice the memory for each word", 8_192, room(everyday, 11.0, 6.0, profile = PerformanceProfile.PERFORMANCE))
        assertEquals("the size of the phone is unknown", 4_096, room(everyday, 0.0, 0.0))
        assertEquals("too big at any size: the check says so", 4_096, room(9 * gib, 11.0, 6.0))
    }

    @Test
    fun aQuestionAndItsReplyAlwaysShareTheRoom() {
        for (context in listOf(512, 1_024, 2_048, 4_096, 8_192, 16_384, 32_768)) for (own in listOf(null, 32, 1_024, 20_000)) {
            val reply = ChatRoom.forReply(context, own)
            val question = ChatRoom.forQuestion(context, own)
            assertTrue("$context $own", reply >= minOf(own ?: 128, context / 4, 2_048) && question > context / 4 && question + reply < context)
        }
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun stored(text: String) = json.decodeFromString<GenerationSettings>(text)

    @Test
    fun theDefaultsOfOlderVersionsBecomeAutomaticAndChosenNumbersStay() {
        for (old in listOf("{}", """{"contextLength":4096,"maxNewTokens":1024}""", """{"contextLength":2048,"maxNewTokens":1024,"performanceProfile":"EFFICIENCY"}""")) {
            assertNull(old, stored(old).ownContextLength)
            assertNull(old, stored(old).ownReplyLength)
        }
        val chosen = stored("""{"contextLength":6000,"maxNewTokens":300}""")
        assertEquals(6_000 to 300, chosen.ownContextLength to chosen.ownReplyLength)
        assertEquals(2_048, stored("""{"contextLength":2048}""").ownContextLength)
    }

    @Test
    fun aNumberTypedNowCountsEvenIfItIsAnOldDefault() {
        val typed = GenerationSettings().withLimits(context = 4_096, reply = 1_024)
        assertEquals(4_096 to 1_024, stored(json.encodeToString(typed)).let { it.ownContextLength to it.ownReplyLength })
        val again = stored(json.encodeToString(typed)).withLimits(context = null, reply = null)
        assertNull(again.ownContextLength)
        assertNull(again.ownReplyLength)
        assertEquals("no more than the engine takes, and more than 2048", 32_768 to 32_768, GenerationSettings().withLimits(99_999, 99_999).let { it.contextLength to it.maxNewTokens })
    }

    @Test
    fun aReplyInSeveralPartsHasOneSetOfNumbers() {
        val first = TokenStats(promptTokens = 100, decodeTokens = 50, ttftMs = 900, promptEvalMs = 800, decodeMs = 5_000)
        val both = first + TokenStats(promptTokens = 60, decodeTokens = 10, ttftMs = 400, promptEvalMs = 300, decodeMs = 1_000)
        assertEquals(TokenStats(promptTokens = 160, decodeTokens = 60, ttftMs = 900, promptEvalMs = 1_100, decodeMs = 6_000), both)
        assertEquals(first, TokenStats() + first)
    }
}
