package io.github.owentourlamain.todo.core

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale

/*
 * Dates as people type them: "tomorrow 4pm", "next Tue", "28 Dec", "in 2 weeks".
 *
 * The same rules as the server's typed_dates.py, checked against the same cases
 * (server/tests/fixtures/typed_dates.json). Numbers are day first, as in the UK.
 */

val WEEKDAY_NAMES = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
val MONTH_NAMES = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
private val NUMBERS = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
private val PARTS_OF_DAY = mapOf(
    "morning" to LocalTime.of(9, 0),
    "afternoon" to LocalTime.of(14, 0),
    "evening" to LocalTime.of(18, 0),
    "night" to LocalTime.of(20, 0),
)

private const val WEEKDAY = "(mon|tues?|wed(?:nes)?|thu(?:rs?)?|fri|sat(?:ur)?|sun)(?:day)?"
private const val MONTH = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?" +
    "|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
private const val DAY = "([0-9]{1,2})(?:st|nd|rd|th)?"
private val COUNT = "([0-9]{1,3}|an?|${NUMBERS.joinToString("|")})"

private val SPACES = Regex("[,\\s]+")
private val IN_HOURS = Regex("in (?:$COUNT|(half an)) (min(?:ute)?|hour|hr)s?")
private val PART_OF_DAY = Regex("(\\bin the |\\bat |\\bthis )?\\b(morning|afternoon|evening|night)\\b")
private val TWELVE_HOUR = Regex("(?:\\bat )?\\b([0-9]{1,2})(?:[:.]([0-9]{2}))? ?([ap])m\\b")
private val NOON = Regex("(?:\\bat )?\\b(?:noon|midday)\\b")
private val CLOCK = Regex("(?:\\bat )?\\b([0-9]{1,2}):([0-9]{2})\\b")
private val BARE_HOUR = Regex("\\bat ([0-9]{1,2})(?: o'?clock)?(?= |$)")
private val A_WEEK_AFTER = Regex("a week (.+)|(.+) week")
private val WEEKDAY_ONLY = Regex(WEEKDAY)
private val NEXT_UNIT = Regex("next (week|month|year)")
private val IN_UNITS = Regex("in $COUNT (day|week|month|year)s?")
private val WEEKEND = Regex("(this |next )?weekend")
private val WHICH_WEEKDAY = Regex("(this |next )?$WEEKDAY( next week)?")
private val WEEKDAY_AND_DATE = Regex("$WEEKDAY (.+)")
private val ISO_DATE = Regex("([0-9]{4})-([0-9]{2})-([0-9]{2})")
private val NUMBER_DATE = Regex("([0-9]{1,2})[/.-]([0-9]{1,2})(?:[/.-]([0-9]{4}|[0-9]{2}))?")
private val DAY_MONTH = Regex("$DAY ?$MONTH(?: ([0-9]{4}))?")
private val MONTH_DAY = Regex("$MONTH $DAY(?: ([0-9]{4}))?")
private val DAY_ONLY = Regex("([0-9]{1,2})(?:st|nd|rd|th)")

data class TypedDate(val day: LocalDate, val time: LocalTime?)

/**
 * The day, and the time if there is one, or null if it isn't clear.
 *
 * A date without a year is the next one, counting today; a weekday is always after today.
 * A time on its own is the next time the clock says so.
 */
fun readTypedDate(text: String, now: ZonedDateTime): TypedDate? = try {
    read(text, now)
} catch (_: IllegalArgumentException) {
    null
} catch (_: DateTimeException) {
    null
}

/** Text that [readTypedDate] reads back as the same date, on any day. */
fun writeTypedDate(day: LocalDate, at: LocalTime?): String {
    val text = "${day.weekdayName} ${day.dayOfMonth} ${day.monthName} ${"%04d".format(Locale.ROOT, day.year)}"
    return if (at == null) text else "$text, ${at.clock}"
}

/** The date in words, with the year only if it isn't this one. */
fun writeDate(day: LocalDate, today: LocalDate): String {
    val text = "${day.weekdayName} ${day.dayOfMonth} ${day.monthName}"
    return if (day.year == today.year) text else "$text ${day.year}"
}

val LocalDate.weekdayName get() = WEEKDAY_NAMES[dayOfWeek.value - 1]
val LocalDate.monthName get() = MONTH_NAMES[monthValue - 1]
val LocalTime.clock: String get() = "%02d:%02d".format(Locale.ROOT, hour, minute)

private fun read(text: String, now: ZonedDateTime): TypedDate {
    val all = text.lowercase(Locale.ROOT).replace(SPACES, " ").trim()
    IN_HOURS.matchEntire(all)?.let { match ->
        val minutes = if (match[2] != null) 30 else count(match[1]!!) * if (match[3]!![0] == 'm') 1 else 60
        val then = now.plusMinutes(minutes.toLong()).truncatedTo(ChronoUnit.MINUTES)
        return TypedDate(then.toLocalDate(), then.toLocalTime())
    }
    val today = now.toLocalDate()
    val (part, afterPart) = takePartOfDay(all)
    val (at, words) = takeTime(afterPart, part)
    if (words.isNotEmpty()) return TypedDate(readDay(words, today), at)
    requireNotNull(at) { "no date" }
    return TypedDate(if (at <= now.toLocalTime()) today.plusDays(1) else today, at)
}

private operator fun MatchResult.get(group: Int): String? = groups[group]?.value

private fun String.without(match: MatchResult, instead: String = " ") =
    replaceRange(match.range, instead).replace(SPACES, " ").trim()

private fun takePartOfDay(text: String): Pair<String?, String> {
    val words = text.replace(Regex("\\btonight\\b"), "this night")
    val match = PART_OF_DAY.find(words) ?: return null to words
    return match[2] to words.without(match, if (match[1] == "this ") " today " else " ")
}

private fun takeTime(words: String, part: String?): Pair<LocalTime?, String> {
    TWELVE_HOUR.find(words)?.let { match ->
        val hour = match[1]!!.toInt()
        require(hour in 1..12) { "not a 12-hour time" }
        val time = LocalTime.of(hour % 12 + if (match[3] == "p") 12 else 0, match[2]?.toInt() ?: 0)
        return time to words.without(match)
    }
    NOON.find(words)?.let { return LocalTime.NOON to words.without(it) }
    val clock = CLOCK.find(words)
    val found = clock ?: BARE_HOUR.find(words) ?: return PARTS_OF_DAY[part] to words
    var hour = found[1]!!.toInt()
    require(part != "night" || (hour >= 6 && hour != 12)) { "not clear which day that is" }
    if (part in setOf("afternoon", "evening", "night")) {
        if (hour < 12) hour += 12
    } else if (clock == null && part == null && hour in 1..7) {
        hour += 12 // Without am or pm, "at 4" is in the afternoon but "at 9" is in the morning.
    }
    return LocalTime.of(hour, if (clock != null) found[2]!!.toInt() else 0) to words.without(found)
}

private fun readDay(text: String, today: LocalDate): LocalDate {
    val words = text.replace(Regex("\\b(on|the|of) "), "")
    A_WEEK_AFTER.matchEntire(words)?.let { match ->
        val base = match[1] ?: match[2]!!
        if (base == "today" || base == "tomorrow" || WEEKDAY_ONLY.matches(base)) return readDay(base, today).plusWeeks(1)
    }
    when (words) {
        "today" -> return today
        "tomorrow" -> return today.plusDays(1)
        "day after tomorrow" -> return today.plusDays(2)
        "end month", "month end" -> return today.withDayOfMonth(today.lengthOfMonth())
    }
    NEXT_UNIT.matchEntire(words)?.let { return Interval(1, unit(it[1]!!)).afterDay(today) }
    IN_UNITS.matchEntire(words)?.let { return Interval(count(it[1]!!), unit(it[2]!!)).afterDay(today) }
    WEEKEND.matchEntire(words)?.let {
        return if (it[1] == "next ") inNextWeek(5, today) else today.plusDays(Math.floorMod(6 - today.dayOfWeek.value, 7).toLong())
    }
    WHICH_WEEKDAY.matchEntire(words)?.let { match ->
        val weekday = position(match[2]!!, WEEKDAY_NAMES)
        if (match[1] == "next " || match[3] != null) return inNextWeek(weekday, today)
        return today.plusDays(Math.floorMod(weekday - today.dayOfWeek.value, 7).toLong() + 1)
    }
    WEEKDAY_AND_DATE.matchEntire(words)?.let { match ->
        val day = readDate(match[2]!!, today)
        require(day.dayOfWeek.value - 1 == position(match[1]!!, WEEKDAY_NAMES)) { "that date is another day of the week" }
        return day
    }
    return readDate(words, today)
}

private fun readDate(words: String, today: LocalDate): LocalDate {
    ISO_DATE.matchEntire(words)?.let { return LocalDate.of(it[1]!!.toInt(), it[2]!!.toInt(), it[3]!!.toInt()) }
    NUMBER_DATE.matchEntire(words)?.let { return dated(it[1]!!.toInt(), it[2]!!.toInt(), it[3], today) }
    DAY_MONTH.matchEntire(words)?.let { return dated(it[1]!!.toInt(), position(it[2]!!, MONTH_NAMES) + 1, it[3], today) }
    MONTH_DAY.matchEntire(words)?.let { return dated(it[2]!!.toInt(), position(it[1]!!, MONTH_NAMES) + 1, it[3], today) }
    val match = requireNotNull(DAY_ONLY.matchEntire(words)) { "not a date" }
    val first = today.withDayOfMonth(1)
    return soonest(match[1]!!.toInt(), (0L..2L).map(first::plusMonths), today)
}

private fun dated(day: Int, month: Int, year: String?, today: LocalDate): LocalDate {
    if (year != null) return LocalDate.of(year.toInt() + if (year.length == 2) 2000 else 0, month, day)
    val first = LocalDate.of(today.year, month, 1)
    return soonest(day, (0L..8L).map(first::plusYears), today) // up to 8 years on, for 29 February
}

/** The first of these months that has the day, leaving out days already gone. */
private fun soonest(day: Int, months: List<LocalDate>, today: LocalDate): LocalDate {
    require(day >= 1) { "no such date" }
    val found = months.filter { day <= it.lengthOfMonth() }.map { it.withDayOfMonth(day) }.firstOrNull { it >= today }
    return requireNotNull(found) { "no such date" }
}

/** That day in the week that starts next Monday. */
private fun inNextWeek(weekday: Int, today: LocalDate) = today.plusDays(8L - today.dayOfWeek.value + weekday)

private fun position(name: String, names: List<String>) = names.indexOfFirst { it.lowercase(Locale.ROOT) == name.take(3) }

private fun unit(singular: String) = IntervalUnit.entries.first { it.singular == singular }

private fun count(text: String) = text.toIntOrNull() ?: (NUMBERS.indexOf(text) + 1).coerceAtLeast(1)
