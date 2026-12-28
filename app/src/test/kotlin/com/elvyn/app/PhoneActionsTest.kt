package com.elvyn.app

import com.elvyn.app.PhoneAction.Alarm
import com.elvyn.app.PhoneAction.Event
import com.elvyn.app.PhoneAction.Sum
import com.elvyn.app.PhoneAction.Timer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class PhoneActionsTest {
    /** A Monday, two in the afternoon. */
    private val now = LocalDateTime.of(2026, 12, 28, 14, 0)
    private fun find(text: String) = ActionFinder.find(text, now)
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 12, day, hour, minute)
    private fun check(vararg cases: Pair<String, PhoneAction?>) = cases.forEach { (text, action) -> assertEquals(text, action, find(text)) }

    @Test
    fun remindersWithinADayRing() = check(
        "Remind me at 6 to call mom" to Alarm(at(28, 18), "call mom"),
        "remind me to call mom at 6" to Alarm(at(28, 18), "call mom"),
        "Hey Coco, can you remind me at 6:30 pm to take out the bins?" to Alarm(at(28, 18, 30), "take out the bins"),
        "Remind me at 9 to take my medicine" to Alarm(at(28, 21), "take my medicine"),
        "remind me tomorrow at 9 to call the bank" to Alarm(at(29, 9), "call the bank"),
        "Remind me to lock the door tonight at 10" to Alarm(at(28, 22), "lock the door"),
        "remind me at 13:15 to stretch" to Alarm(at(29, 13, 15), "stretch"),
        "please remind me at noon about the parcel" to Alarm(at(29, 12), "the parcel"),
        "set a reminder for 5pm to water the plants" to Alarm(at(28, 17), "water the plants"),
    )

    @Test
    fun alarmsAndWaking() = check(
        "Set an alarm for 6:30" to Alarm(at(28, 18, 30), ""),
        "set an alarm for 6:30 am" to Alarm(at(29, 6, 30), ""),
        "Wake me up at 6" to Alarm(at(29, 6), ""),
        "wake me tomorrow at 7:15" to Alarm(at(29, 7, 15), ""),
        "Set an alarm for 7 in the morning" to Alarm(at(29, 7), ""),
        // No clock app takes an alarm for a certain date.
        "Set an alarm for Friday at 7" to null,
        "Set an alarm" to null,
    )

    @Test
    fun timersAndSpans() = check(
        "Set a timer for 10 minutes" to Timer(600, ""),
        "start a 5 minute timer" to Timer(300, ""),
        "Set a 1 hour 30 minute timer" to Timer(5400, ""),
        "timer for 1 hour and 20 minutes" to Timer(4800, ""),
        "set a timer for an hour and a half" to Timer(5400, ""),
        "Set a timer for 12 minutes for the rice" to Timer(720, "the rice"),
        "remind me in 20 minutes to check the oven" to Timer(1200, "check the oven"),
        "Wake me in half an hour" to Timer(1800, ""),
        "remind me in 3 days to renew the permit" to Event(LocalDate.of(2026, 12, 31), LocalTime.of(14, 0), "renew the permit"),
        "set a timer" to null,
        "set a timer for 90 hours" to null,
    )

    @Test
    fun laterDaysGoToTheCalendar() = check(
        "Remind me on Friday at 10 to send the report" to Event(LocalDate.of(2027, 1, 1), LocalTime.of(10, 0), "send the report"),
        "remind me tomorrow at 3 to pick up Leo" to Event(LocalDate.of(2026, 12, 29), LocalTime.of(15, 0), "pick up Leo"),
        "remind me on 5 March to pay the fee" to Event(LocalDate.of(2027, 3, 5), null, "pay the fee"),
        "Remind me tomorrow to buy milk" to Event(LocalDate.of(2026, 12, 29), null, "buy milk"),
        "Add dentist on January 14th at 4:30 pm to my calendar" to Event(LocalDate.of(2027, 1, 14), LocalTime.of(16, 30), "dentist"),
        "put lunch with Priya in my calendar on Wednesday at 1" to Event(LocalDate.of(2026, 12, 30), LocalTime.of(13, 0), "lunch with Priya"),
        "remind me on 31 February to laugh" to null,
        "remind me today at 1 pm to eat" to null, // that was an hour ago
    )

    @Test
    fun sums() = check(
        "17% of 2340" to Sum("17% of 2340", "397.8"),
        "What is 12.5 * (3 + 4)?" to Sum("12.5 * (3 + 4)", "87.5"),
        "what's 1,00,000 / 8" to Sum("1,00,000 / 8", "12500"),
        "3,500 x 12" to Sum("3,500 x 12", "42000"),
        "calculate 0.1 + 0.2" to Sum("0.1 + 0.2", "0.3"),
        "12 divided by 5 =" to Sum("12 divided by 5", "2.4"),
        "5 - 5" to Sum("5 - 5", "0"),
        "1 / 0" to null,
        "3,5 + 1" to null, // three and a half, or thirty-five?
    )

    /** A wrong button is worse than none. */
    @Test
    fun ordinaryMessagesBringUpNothing() = check(
        "2026-12-28" to null,
        "24/7" to null,
        "98-76-54-32" to null,
        "What is 5G?" to null,
        "What is the capital of France at 6" to null,
        "Do you remember when I told you to remind me at 6?" to null,
        "He said: remind me at 6 to call mom" to null,
        "Write a story about a timer that runs for 10 minutes" to null,
        "Remind me what we decided" to null,
        "remind me to be kind" to null,
        "Summarise this:\nremind me at 6 to call mom" to null,
        "Add a function that checks the calendar on Friday" to null,
        "Set the timer variable to 10 minutes" to null,
        "Create a calendar in HTML for January 5" to null,
    )

    @Test
    fun theModelIsToldThatNothingIsSetYet() {
        val today = now.toLocalDate()
        val note = ActionWords.forModel(find("Remind me at 6 to call mom")!!, today)
        assertTrue(note, "Alarm today at 18:00" in note && "Nothing is set until they tap" in note)
        assertFalse("what they wrote is not repeated as the app's words", "call mom" in note)
        assertTrue("17% of 2340 = 397.8" in ActionWords.forModel(find("17% of 2340")!!, today))
        assertEquals("Alarm tomorrow at 6:00 AM", ActionWords.title(find("wake me at 6")!!, today, hours24 = false))
        assertEquals("Timer for 1 hour 20 minutes", ActionWords.title(find("timer for 1 hour and 20 minutes")!!, today, true))
        assertEquals("Calendar: Friday, 1 January 2027 at 10:00", ActionWords.title(find("Remind me on Friday at 10 to send it")!!, today, true))
        assertNull(find("x".repeat(400)))
    }
}
