package dev.elvyn.persona

/**
 * Elvyn's moods. The first four are the firmware's own (components/elvyn_ui/include/ui_elgotchi.h),
 * so the mascot on the phone and on the Cardputer feel the same way about the same things. The
 * phone adds two it needs and the device never shows: [FOCUSED] while it works for you, and
 * [WORRIED] when something needs your attention.
 */
enum class Mood { IDLE, CONTENT, CURIOUS, SLEEPY, FOCUSED, WORRIED }

/** Where the phone stands with the Cardputer, as Elvyn sees it. */
enum class Link {
    /** No Cardputer has been paired with this phone yet. */
    UNPAIRED,

    /** Paired before, not connected now. */
    AWAY,
    CONNECTING,

    /** The Cardputer is showing "Pair this phone?" and waits for its user. */
    PAIRING,
    CONNECTED,
    FAILED,
}

/**
 * Everything Elvyn may talk about. Only facts the app already holds: Elvyn has no network
 * behaviour, no memory beyond this and nothing leaves the phone.
 */
data class Situation(
    val link: Link,
    val deviceName: String? = null,
    val failure: String? = null,
    val batteryMv: Int? = null,
    val wifiRssi: Int? = null,
    val cardPresent: Boolean? = null,
    val cardFree: Long? = null,
    val cardTotal: Long? = null,
    val foregroundApp: String? = null,
    /** What the app is doing for you right now, like "Sending notes.txt", or null. */
    val busy: String? = null,
    /** A question waiting on the Cardputer's screen, like "Save this Wi-Fi?", or null. */
    val askOnDevice: String? = null,
    /** The phone's local hour, 0–23. */
    val hour: Int = 12,
)

/** How a line should be shown: plain, or as something that wants your attention. */
enum class Tone { INFO, ATTENTION }

/** One thing Elvyn says, how it feels saying it, and what tapping its suggestion would do. */
data class Line(val text: String, val mood: Mood, val tone: Tone = Tone.INFO, val suggestion: Command? = null)

/** A rough LiPo curve: the Cardputer measures its cell, it has no fuel gauge, so this is an estimate. */
fun batteryPercent(mv: Int): Int = ((mv - 3300).coerceIn(0, 900) * 100) / 900

object Persona {
    const val LOW_BATTERY_PERCENT = 15
    const val WEAK_WIFI_DBM = -78
    const val CARD_NEARLY_FULL_PERCENT = 5

    /**
     * What Elvyn has to say, most important first. The first line is the one shown; a tap on
     * Elvyn moves to the next. Problems come before greetings, so a glance is enough.
     */
    fun lines(s: Situation): List<Line> {
        val name = s.deviceName?.takeIf { it.isNotBlank() } ?: "your Cardputer"
        val out = mutableListOf<Line>()
        when (s.link) {
            Link.UNPAIRED -> {
                out += Line("Hi, I'm Elvyn. Let's pair your Cardputer.", Mood.CONTENT, suggestion = Command.Go(Place.PAIR))
                out += Line("Open Phone Link on the Cardputer and it shows a pairing code for me to scan.", Mood.CURIOUS)
                out += Line("Everything stays between this phone and the Cardputer. No account, no cloud.", Mood.IDLE)
            }
            Link.AWAY -> {
                out += Line("$name is out of reach. Open Phone Link on it and I'll find it.", Mood.SLEEPY)
                out += Line("Both need to be on the same Wi-Fi for me to see it.", Mood.IDLE)
            }
            Link.CONNECTING -> out += Line("Reaching $name…", Mood.CURIOUS)
            Link.PAIRING -> out += Line("Press y on the Cardputer to let this phone in.", Mood.CURIOUS, Tone.ATTENTION)
            Link.FAILED -> {
                out += Line(
                    s.failure?.let { "I lost $name: ${it.trimEnd('.')}." } ?: "I lost $name.",
                    Mood.WORRIED,
                    Tone.ATTENTION,
                    Command.Go(Place.DEVICES),
                )
            }
            Link.CONNECTED -> connected(s, name, out)
        }
        return out
    }

    /** How Elvyn feels right now: the mood of what it would say first. */
    fun mood(s: Situation): Mood = lines(s).first().mood

    private fun connected(s: Situation, name: String, out: MutableList<Line>) {
        s.askOnDevice?.let { out += Line("$name is asking: $it Answer with y or n on its keyboard.", Mood.CURIOUS, Tone.ATTENTION) }
        s.busy?.let { out += Line("$it…", Mood.FOCUSED) }

        val pct = s.batteryMv?.let(::batteryPercent)
        if (pct != null && pct <= LOW_BATTERY_PERCENT) {
            out += Line("Battery is low, about $pct%. Time to plug $name in.", Mood.WORRIED, Tone.ATTENTION)
        }
        if (s.cardPresent == false) {
            out += Line("There's no SD card in $name. Files and settings need one.", Mood.WORRIED, Tone.ATTENTION)
        } else {
            val free = s.cardFree
            val total = s.cardTotal
            if (free != null && total != null && total > 0 && free * 100 / total < CARD_NEARLY_FULL_PERCENT) {
                out += Line("The SD card is nearly full: ${bytes(free)} left.", Mood.WORRIED, Tone.ATTENTION, Command.Go(Place.FILES))
            }
        }
        val rssi = s.wifiRssi
        if (rssi != null && rssi < WEAK_WIFI_DBM) {
            out += Line("Wi-Fi is weak where $name is ($rssi dBm), so things may feel slow.", Mood.CURIOUS)
        }

        val late = s.hour < 5 || s.hour >= 23
        out += Line("${greeting(s.hour)}. $name is connected.", if (late) Mood.SLEEPY else Mood.CONTENT)
        if (pct != null && pct > LOW_BATTERY_PERCENT) out += Line("Battery is at about $pct%.", Mood.CONTENT)
        s.foregroundApp?.takeIf { it.isNotBlank() }?.let { out += Line("It has $it open.", Mood.IDLE) }
        val free = s.cardFree
        if (s.cardPresent != false && free != null) {
            out += Line("${bytes(free)} free on the SD card.", Mood.IDLE, suggestion = Command.Go(Place.FILES))
        }
        out += Line("Tell me what to do: try \"files\", \"remote\" or \"type hello\".", Mood.CURIOUS, suggestion = Command.Help)
    }

    internal fun greeting(hour: Int) = when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..22 -> "Good evening"
        else -> "Up late"
    }

    internal fun bytes(n: Long): String = when {
        n >= 1L shl 30 -> String.format(java.util.Locale.ROOT, "%.1f GB", n / (1L shl 30).toDouble())
        n >= 1L shl 20 -> String.format(java.util.Locale.ROOT, "%.1f MB", n / (1L shl 20).toDouble())
        n >= 1L shl 10 -> "${n shr 10} KB"
        else -> "$n B"
    }
}
