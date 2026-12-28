package com.elvyn.app

import com.elvyn.core.common.NightQuestion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NightWorkTest {
    private class Desk(vararg questions: NightQuestion, val documents: Int = 0) : NightDesk {
        val waiting = questions.associateBy { it.messageId }.toMutableMap()
        val log = mutableListOf<String>()
        var steps = Int.MAX_VALUE // how many before the user comes back
        var loads = true
        var answers = true
        var says: (String) -> String? = { "about $it" }

        override fun questions() = waiting.values.toList()
        override fun save(question: NightQuestion) { waiting[question.messageId] = question }
        override fun remove(question: NightQuestion) { waiting.remove(question.messageId) }
        override fun mayWork() = steps > 0
        override suspend fun load(modelId: String) = loads
        override fun parts(question: NightQuestion, skip: Int, limit: Int) = (skip until minOf(skip + limit, documents)).map { "doc" to "part $it" }
        override suspend fun note(question: NightQuestion, texts: List<Pair<String, String>>): String? {
            steps--
            return says(texts.first().second).also { log += "read ${texts.first().second.take(8)}+${texts.size}" }
        }
        override suspend fun answer(question: NightQuestion): Boolean {
            steps--
            log += "answer ${question.messageId}"
            return answers
        }
        override fun tell(answered: Boolean) { log += if (answered) "ready" else "gave up" }
        fun run() = runBlocking { NightWork(this@Desk).run() }
    }

    private fun question(id: String, readAll: Boolean = false) = NightQuestion(id, "model", readAll)

    @Test
    fun answersEachQuestionOnce() {
        val desk = Desk(question("a"), question("b"))
        assertFalse("nothing is left", desk.run())
        assertEquals(listOf("answer a", "ready", "answer b", "ready"), desk.log)
    }

    @Test
    fun readsEveryPartAndGoesOnTheNextNightWhereItStopped() {
        val desk = Desk(question("a", readAll = true), documents = 12)
        desk.steps = 2
        assertTrue(desk.run())
        assertEquals(10, desk.waiting.getValue("a").chunksRead)
        assertEquals("reading is progress and not a failed try", 0, desk.waiting.getValue("a").tries)
        desk.steps = 100
        assertFalse(desk.run())
        assertEquals(listOf("read part 0+5", "read part 5+5", "read part 10+2", "answer a", "ready"), desk.log)
    }

    @Test
    fun keepsOnlyWhatHelpsAndNeverMoreThanFits() {
        val desk = Desk(question("a", readAll = true), documents = 60)
        desk.answers = false
        desk.says = { if (it == "part 0") "NOTHING." else "x".repeat(900) }
        desk.run()
        val notes = desk.waiting.getValue("a").notes
        assertFalse("NOTHING" in notes)
        assertTrue("${notes.length}", notes.length in 1..NightWork.MOST_NOTES)
        assertTrue("long notes are made shorter by the model", desk.log.any { it.startsWith("read x") })
    }

    /** Also when the app ended in the middle: the try was counted before it began. */
    @Test
    fun givesUpAfterThreeNights() {
        val desk = Desk(question("a"))
        desk.answers = false
        repeat(3) { assertTrue(desk.run()) }
        assertFalse(desk.run())
        assertEquals(listOf("answer a", "answer a", "answer a", "gave up"), desk.log)
    }

    @Test
    fun aModelThatDoesNotLoadIsAFailedTry() {
        val desk = Desk(question("a"))
        desk.loads = false
        assertTrue(desk.run())
        assertEquals(1, desk.waiting.getValue("a").tries)
        assertTrue(desk.log.isEmpty())
    }

    @Test
    fun aHotPhoneCostsNoTry() {
        val desk = Desk(question("a"))
        desk.steps = 0
        assertTrue(desk.run())
        assertEquals(0, desk.waiting.getValue("a").tries)
    }
}
