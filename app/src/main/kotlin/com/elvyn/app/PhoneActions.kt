package com.elvyn.app

import android.content.Intent
import android.provider.AlarmClock
import android.provider.CalendarContract
import com.elvyn.core.agent.SafeCalculator
import com.elvyn.core.common.ElvynResult
import java.math.BigDecimal
import java.math.MathContext
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Month
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Something the phone can do about a message. Nothing happens until the user taps it (ADR-041). */
sealed interface PhoneAction {
    /** Rings within the next 24 hours, in the phone's own clock app. */
    data class Alarm(val at: LocalDateTime, val label: String) : PhoneAction
    data class Timer(val seconds: Int, val label: String) : PhoneAction

    /** An entry in the phone's own calendar app. Without [time] it lasts the whole day. */
    data class Event(val day: LocalDate, val time: LocalTime?, val title: String) : PhoneAction

    /** Already done, because it changes nothing. */
    data class Sum(val expression: String, val result: String) : PhoneAction
}

/** An action and the chat it was asked for in. */
data class OfferedAction(val chat: String, val action: PhoneAction)

/**
 * Finds what a message asks the phone to do. It reads only what the user typed as a request of its own, from the first
 * word on, so a pasted text or a document cannot bring up an action. Rules and no model: they are the same every time,
 * need no memory, and work before a model is loaded. They know English only.
 */
object ActionFinder {
    private const val LONGEST = 300
    private const val DAY_SECONDS = 24 * 60 * 60

    private val leadIn = Regex("(?i)^(?:(?:hey|hi|hello|ok|okay)[\\s,]+)?(?:coco[\\s,]+)?(?:please\\s+)?(?:(?:can|could|would|will)\\s+you\\s+)?(?:please\\s+)?")
    private val alarmRequest = Regex("(?i)^(?:set|make|create)\\s+(?:an?\\s+|the\\s+|my\\s+)?alarm\\b")
    private val wakeRequest = Regex("(?i)^wake\\s+me(?:\\s+up)?\\b")
    private val remindRequest = Regex("(?i)^(?:remind\\s+me|set\\s+(?:me\\s+)?(?:a\\s+)?reminder|(?:make|create|add)\\s+a\\s+reminder)\\b")
    private val calendarRequest = Regex("(?i)^(?:add|put|schedule|create|make)\\b(?=.*(?:\\b(?:in|to|on|into)\\s+my\\s+calend[ae]r\\b|\\bcalend[ae]r\\s+(?:event|entry)\\b))")
    private val calendarWords = Regex("(?i)\\s*\\b(?:in|to|on|into)\\s+(?:my|the)\\s+calend[ae]r\\b|\\bcalend[ae]r\\s+(?:event|entry)\\b")

    private const val NUMBER = "\\d{1,4}(?:\\.\\d+)?|half\\s+an|an?|one|two|three|four|five|ten|fifteen|twenty|thirty|forty|forty-five"
    private val span = Regex("(?i)\\b($NUMBER)[\\s-]*(seconds?|secs?|minutes?|mins?|hours?|hrs?|days?|weeks?)\\b(\\s+and\\s+a\\s+half\\b)?")
    private val timerRequest = Regex("(?i)^(?:(?:set|start|begin)\\s+)?(?:an?\\s+(?!hour|half)|the\\s+)?(?:${span.pattern.removePrefix("(?i)")}[\\s-]+(?:and\\s+)?){0,3}timer\\b(?=\\s*$|\\s+(?:for|of|called|to)\\b)")
    private val inSpan = Regex("(?i)\\bin\\s+(?:about\\s+)?(?:${span.pattern.removePrefix("(?i)")}(?:\\s*,?\\s*(?:and\\s+)?)?){1,3}")
    private val words = mapOf("a" to 1.0, "an" to 1.0, "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0, "five" to 5.0, "ten" to 10.0, "fifteen" to 15.0, "twenty" to 20.0, "thirty" to 30.0, "forty" to 40.0, "forty-five" to 45.0)

    private const val MONTHS = "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?"
    private const val WEEKDAYS = "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
    private val dayWord = Regex("(?i)\\b(today|tonight|tomorrow|day\\s+after\\s+tomorrow)\\b")
    private val weekday = Regex("(?i)\\b(?:on\\s+|this\\s+|next\\s+|coming\\s+)*($WEEKDAYS)\\b")
    private val dayMonth = Regex("(?i)\\b(?:on\\s+)?(?:the\\s+)?(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?($MONTHS)\\b")
    private val monthDay = Regex("(?i)\\b(?:on\\s+)?($MONTHS)\\s+(\\d{1,2})(?:st|nd|rd|th)?\\b")
    private val partOfDay = Regex("(?i)\\b(?:in\\s+the\\s+|this\\s+|at\\s+)?(morning|afternoon|evening|night)\\b")
    private val clock = Regex(
        "(?i)\\b(?:at|by|for)\\s+(\\d{1,2})(?:[:.](\\d{2}))?(?:\\s*([ap])\\.?m\\b\\.?|\\s+o'?clock\\b)?(?!\\s*(?:$NUMBER\\b|people|times|%|\\w*[./:]))" +
            "|\\b(\\d{1,2})(?:[:.](\\d{2}))?\\s*([ap])\\.?m\\b\\.?" + "|\\b(\\d{1,2}):(\\d{2})\\b",
    )
    private val noon = Regex("(?i)\\bat\\s+(noon|midday|midnight)\\b")

    fun find(message: String, now: LocalDateTime): PhoneAction? {
        val text = message.trim().trimEnd('.', '!', '?', ' ')
        if (text.length > LONGEST || '\n' in text) return null
        val request = text.replace(leadIn, "")
        return sum(request) ?: try {
            when {
                timerRequest.containsMatchIn(request) -> timer(request, timerRequest)
                alarmRequest.containsMatchIn(request) -> dated(request.replace(alarmRequest, ""), now, onlyAlarm = true)
                wakeRequest.containsMatchIn(request) -> dated(request.replace(wakeRequest, ""), now, onlyAlarm = true, morning = true)
                remindRequest.containsMatchIn(request) -> dated(request.replace(remindRequest, ""), now)
                calendarRequest.containsMatchIn(request) -> dated(request.replace(calendarWords, " ").replace(Regex("^\\w+\\s+"), ""), now, onlyEvent = true)
                else -> null
            }
        } catch (_: java.time.DateTimeException) {
            null // the 31st of February
        }
    }

    // --- Sums ---

    private val sumRequest = Regex("(?i)^(?:what(?:'s|\u2019s|s|\\s+is)|calculate|compute|work\\s+out|how\\s+much\\s+is)\\s+")
    private val percentOf = Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*(?:%|per\\s*cent)\\s+of\\s+(\\d+(?:\\.\\d+)?)")
    private val sumText = Regex("[\\d\\s.+\\-*/^()%]+")
    private val numberWithCommas = Regex("(?<![\\d,.])\\d{1,3}(?:,\\d{2,3})*,\\d{3}(?![\\d,])")

    private fun sum(request: String): PhoneAction? {
        val asked = sumRequest.containsMatchIn(request) || request.endsWith("=")
        val shown = request.replace(sumRequest, "").trimEnd('=', ' ')
        // "3,500" and "1,00,000" are numbers. "3,5" may mean three and a half, so it is left to the model.
        val expression = numberWithCommas.replace(shown) { it.value.replace(",", "") }
            .replace(percentOf) { "(${it.groupValues[1]}/100*${it.groupValues[2]})" }
            .replace(Regex("(?i)\\s+(?:divided\\s+by|over)\\s+"), "/").replace(Regex("(?i)\\s+(?:multiplied\\s+by|times)\\s+"), "*")
            .replace(Regex("(?i)\\s+plus\\s+"), "+").replace(Regex("(?i)\\s+minus\\s+"), "-")
            .replace(Regex("(?<=[\\d)\\s])[xX×](?=[\\s\\d(])"), "*").replace('÷', '/').replace('−', '-')
        if (!sumText.matches(expression) || !Regex("[\\d)]\\s*[+\\-*/^%]\\s*[\\d(.+-]").containsMatchIn(expression)) return null
        // "2026-12-28", "24/7" and phone numbers are not sums unless somebody asks for one.
        if (!asked && !Regex("[+*^(]|\\s[-/%]\\s").containsMatchIn(expression)) return null
        val value = (SafeCalculator.evaluate(expression) as? ElvynResult.Ok)?.value ?: return null
        val result = BigDecimal(value).round(MathContext(12)).stripTrailingZeros()
        return PhoneAction.Sum(shown.trim(), if (result.signum() == 0) "0" else if (result.precision() - result.scale() > 15) result.toString() else result.toPlainString())
    }

    // --- Times ---

    private fun seconds(text: String): Double = span.findAll(text).sumOf { m ->
        val number = m.groupValues[1].lowercase().replace(Regex("\\s+"), " ")
        val amount = if (number == "half an") 0.5 else words[number] ?: number.toDouble()
        val unit = when (m.groupValues[2].lowercase().first()) { 's' -> 1.0; 'm' -> 60.0; 'h' -> 3600.0; 'd' -> 86_400.0; else -> 604_800.0 }
        (amount + if (m.groupValues[3].isNotEmpty()) 0.5 else 0.0) * unit
    }

    private fun timer(request: String, words: Regex): PhoneAction? {
        val length = seconds(request)
        if (length < 1 || length > DAY_SECONDS) return null
        val label = request.substring(words.find(request)!!.range.last + 1).replace(span, " ").replace(Regex("(?i)^\\s*(?:(?:for|of|to|called|and)\\b\\s*)+"), "")
        return PhoneAction.Timer(length.toInt(), title(label))
    }

    private fun dated(request: String, now: LocalDateTime, onlyAlarm: Boolean = false, onlyEvent: Boolean = false, morning: Boolean = false): PhoneAction? {
        var rest = " $request "
        fun take(pattern: Regex): MatchResult? = pattern.find(rest)?.also { rest = rest.removeRange(it.range).let { r -> r.substring(0, it.range.first) + " " + r.substring(it.range.first) } }

        take(inSpan)?.let { m ->
            val length = seconds(m.value).toLong()
            if (length < 1) return null
            val label = title(rest)
            if (length <= DAY_SECONDS && !onlyEvent) return PhoneAction.Timer(length.toInt(), label)
            if (onlyAlarm || length > 5L * 366 * DAY_SECONDS) return null
            val at = now.plusSeconds(length)
            return PhoneAction.Event(at.toLocalDate(), at.toLocalTime().withSecond(0).withNano(0), label)
        }

        val spoken = take(dayWord)?.groupValues?.get(1)?.lowercase()
        val today = now.toLocalDate()
        val day: LocalDate? = when {
            spoken == "today" || spoken == "tonight" -> today
            spoken == "tomorrow" -> today.plusDays(1)
            spoken != null -> today.plusDays(2)
            else -> take(dayMonth)?.let { date(it.groupValues[1], it.groupValues[2], today) }
                ?: take(monthDay)?.let { date(it.groupValues[2], it.groupValues[1], today) }
                ?: take(weekday)?.let { m ->
                    val wanted = DayOfWeek.valueOf(m.groupValues[1].uppercase())
                    today.plusDays(((wanted.value - today.dayOfWeek.value + 6) % 7 + 1).toLong())
                }
        }
        val special = take(noon)?.groupValues?.get(1)?.lowercase()
        val said = if (special == null) take(clock) else null
        val part = if (spoken == "tonight") "night" else if (said != null || day != null) take(partOfDay)?.groupValues?.get(1)?.lowercase() else null

        var time: LocalTime? = null
        var either = false // "6" without a word that says which one
        if (special != null) {
            time = if (special == "midnight") LocalTime.MIDNIGHT else LocalTime.NOON
        } else if (said != null) {
            val g = said.groupValues
            val hour = listOf(g[1], g[4], g[7]).first { it.isNotEmpty() }.toInt()
            val minute = listOf(g[2], g[5], g[8]).firstOrNull { it.isNotEmpty() }?.toInt() ?: 0
            val half = listOf(g[3], g[6]).firstOrNull { it.isNotEmpty() }?.lowercase()
                ?: when (part) { "morning" -> "a"; "afternoon", "evening", "night" -> "p"; else -> null }
            if (hour > 23 || minute > 59) return null
            time = LocalTime.of(if (hour > 12) hour else when (half) { "a" -> hour % 12; "p" -> hour % 12 + 12; else -> hour }, minute)
            either = half == null && hour in 1..12 && g[7].length != 2
        }
        if (time == null) {
            // A day alone is enough for the calendar, but a clock needs to know when to ring.
            return if (day == null || onlyAlarm || title(rest).isEmpty()) null else PhoneAction.Event(day, null, title(rest))
        }

        var at = LocalDateTime.of(day ?: today, time)
        if (either) {
            val twelve = time.hour == 12
            val am = LocalDateTime.of(day ?: today, time.withHour(if (twelve) 0 else time.hour))
            val pm = am.plusHours(12)
            at = when {
                morning -> if (twelve) pm else am
                day != null && day != today -> if (twelve || time.hour < 7) pm else am
                else -> listOf(am, pm).firstOrNull { it > now } ?: if (day == null) am.plusDays(1) else return null
            }
        }
        if (at <= now) {
            if (day != null) return null
            at = at.plusDays(1)
        }
        val label = title(rest)
        return when {
            !onlyEvent && Duration.between(now, at) < Duration.ofDays(1) -> PhoneAction.Alarm(at, label)
            onlyAlarm || label.isEmpty() -> null // no clock app takes an alarm for a certain date
            else -> PhoneAction.Event(at.toLocalDate(), at.toLocalTime(), label)
        }
    }

    private fun date(day: String, month: String, today: LocalDate): LocalDate {
        val found = LocalDate.of(today.year, Month.entries.first { it.name.startsWith(month.take(3).uppercase()) }, day.toInt())
        return if (found < today) found.plusYears(1) else found
    }

    private fun title(rest: String): String = rest.replace(Regex("\\s+"), " ").trim(' ', ',', '.', ':', '-')
        .replace(Regex("(?i)^(?:(?:to|that|for|about|called|saying|and)\\s+)+"), "").replace(Regex("(?i)\\s+(?:on|at|for|by|and|to)$"), "")
        .replace(Regex("(?i)^(?:to|that|for|about|on|at|by|and)$"), "").trim()
}

/** What the user reads, and what the model is told so that it does not claim more. */
object ActionWords {
    private fun time(at: LocalTime, hours24: Boolean) = at.format(DateTimeFormatter.ofPattern(if (hours24) "HH:mm" else "h:mm a", Locale.ENGLISH))

    private fun day(day: LocalDate, today: LocalDate) = when (day) {
        today -> "today"
        today.plusDays(1) -> "tomorrow"
        else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "EEEE, d MMMM" else "EEEE, d MMMM yyyy", Locale.ENGLISH))
    }

    private fun length(seconds: Int): String = listOf(seconds / 3600 to "hour", seconds / 60 % 60 to "minute", seconds % 60 to "second")
        .filter { it.first > 0 }.joinToString(" ") { (n, unit) -> if (n == 1) "1 $unit" else "$n ${unit}s" }

    fun title(action: PhoneAction, today: LocalDate, hours24: Boolean): String = when (action) {
        is PhoneAction.Alarm -> "Alarm ${day(action.at.toLocalDate(), today)} at ${time(action.at.toLocalTime(), hours24)}"
        is PhoneAction.Timer -> "Timer for ${length(action.seconds)}"
        is PhoneAction.Event -> "Calendar: ${day(action.day, today)}" + action.time?.let { " at ${time(it, hours24)}" }.orEmpty()
        is PhoneAction.Sum -> "${action.expression} = ${action.result}"
    }

    fun label(action: PhoneAction): String = when (action) {
        is PhoneAction.Alarm -> action.label
        is PhoneAction.Timer -> action.label
        is PhoneAction.Event -> action.title
        is PhoneAction.Sum -> ""
    }

    fun forModel(action: PhoneAction, today: LocalDate): String = when (action) {
        is PhoneAction.Sum -> "Note from the app: its calculator says ${title(action, today, true)}. Use this result."
        else -> "Note from the app: under your answer the user sees a button for \"${title(action, today, true)}\". Nothing is set until they tap it. Say in one short sentence that they can tap it, and never that it is set."
    }
}

/** Opens the phone's own clock or calendar with everything filled in. The app keeps no alarms itself. */
internal fun PhoneAction.intent(zone: ZoneId = ZoneId.systemDefault()): Intent? = when (this) {
    is PhoneAction.Alarm -> Intent(AlarmClock.ACTION_SET_ALARM)
        .putExtra(AlarmClock.EXTRA_HOUR, at.hour).putExtra(AlarmClock.EXTRA_MINUTES, at.minute)
        .putExtra(AlarmClock.EXTRA_MESSAGE, label).putExtra(AlarmClock.EXTRA_SKIP_UI, false)
    is PhoneAction.Timer -> Intent(AlarmClock.ACTION_SET_TIMER)
        .putExtra(AlarmClock.EXTRA_LENGTH, seconds).putExtra(AlarmClock.EXTRA_MESSAGE, label).putExtra(AlarmClock.EXTRA_SKIP_UI, false)
    is PhoneAction.Event -> {
        // The calendar reads whole days in UTC, wherever the phone is.
        val start = if (time == null) day.atStartOfDay(ZoneId.of("UTC")) else day.atTime(time).atZone(zone)
        Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, time == null)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, (if (time == null) start.plusDays(1) else start.plusMinutes(30)).toInstant().toEpochMilli())
    }
    is PhoneAction.Sum -> null
}
