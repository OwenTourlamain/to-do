package io.github.owentourlamain.todo.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/*
 * iCalendar recurrence rules (RRULE), in local wall-clock time.
 *
 * This covers daily to yearly rules with the parts below. The server also takes BYWEEKNO and
 * BYYEARDAY; nothing in the app makes those, so here they are an error rather than a wrong date.
 */

private val FREQUENCIES = setOf("DAILY", "WEEKLY", "MONTHLY", "YEARLY")
private val PARTS = setOf(
    "FREQ", "INTERVAL", "COUNT", "UNTIL", "WKST",
    "BYDAY", "BYMONTHDAY", "BYMONTH", "BYSETPOS", "BYHOUR", "BYMINUTE",
)
private const val MAX_RULE_LENGTH = 200
private const val LAST_YEAR = 3000

val WEEKDAY_CODES = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")

/** The parts of a rule, in order. Only checks its shape. */
fun splitRule(rule: String): Map<String, String> {
    val parts = linkedMapOf<String, String>()
    for (part in rule.trim().uppercase().removePrefix("RRULE:").split(";")) {
        val name = part.substringBefore("=")
        val value = part.substringAfter("=", "")
        require(name in PARTS && name !in parts && value.isNotEmpty() && rule.length <= MAX_RULE_LENGTH) {
            "not a supported repeat rule: $rule"
        }
        parts[name] = value
    }
    require(parts["FREQ"] in FREQUENCIES) { "a repeat rule needs FREQ to be daily, weekly, monthly or yearly" }
    return parts
}

fun joinRule(parts: Map<String, String>) = parts.entries.joinToString(";") { "${it.key}=${it.value}" }

/** Take the time of day out of a rule, if it has exactly one. */
fun splitRuleTime(rule: String): Pair<String, LocalTime?> {
    val parts = splitRule(rule)
    val hour = parts["BYHOUR"]?.toIntOrNull()
    val minute = (parts["BYMINUTE"] ?: "0").toIntOrNull()
    if (hour == null || minute == null) return joinRule(parts) to null
    return joinRule(parts - "BYHOUR" - "BYMINUTE") to LocalTime.of(hour, minute)
}

/** The opposite of [splitRuleTime]. */
fun addRuleTime(rule: String, at: LocalTime?): String =
    if (at == null) rule else joinRule(splitRule(rule) + mapOf("BYHOUR" to "${at.hour}", "BYMINUTE" to "${at.minute}"))

/** Every time the rule gives from the day `start` on, in order. Ends if the rule does. */
fun occurrences(rule: String, start: LocalDate): Sequence<LocalDateTime> {
    val parsed = Rule(splitRule(rule))
    val found = parsed.periods(start)
        .flatMap { days -> parsed.pick(days.distinct().sorted().flatMap { day -> parsed.times.map(day::atTime) }) }
        .filter { it.toLocalDate() >= start }
        .takeWhile { parsed.until == null || it <= parsed.until }
    return if (parsed.count == null) found else found.take(parsed.count)
}

private class Rule(parts: Map<String, String>) {
    /** The nth such weekday of the month or year, counted from its end if negative. 0 is every one. */
    private class ByDay(val nth: Int, val day: DayOfWeek)

    private val freq = parts.getValue("FREQ")
    private val interval = positive(parts["INTERVAL"]) ?: 1
    val count = positive(parts["COUNT"])
    val until = parts["UNTIL"]?.let(::readUntil)
    private val weekStart = weekday(parts["WKST"] ?: "MO")
    private val byDay = parts["BYDAY"]?.split(",")?.map {
        val match = requireNotNull(Regex("([+-]?[0-9]{1,2})?([A-Z]{2})").matchEntire(it)) { "not a weekday: $it" }
        ByDay(match.groupValues[1].ifEmpty { "0" }.toInt(), weekday(match.groupValues[2]))
    }
    private val byMonthDay = numbers(parts["BYMONTHDAY"], 1..31, orNegative = true)
    private val byMonth = numbers(parts["BYMONTH"], 1..12)
    private val bySetPos = numbers(parts["BYSETPOS"], 1..366, orNegative = true)
    val times: List<LocalTime>

    init {
        require(count == null || until == null) { "use COUNT or UNTIL, not both" }
        require("BYMINUTE" !in parts || "BYHOUR" in parts) { "BYMINUTE needs BYHOUR" }
        require(byDay == null || freq in setOf("MONTHLY", "YEARLY") || byDay.all { it.nth == 0 }) {
            "only months and years have an nth weekday"
        }
        val minutes = numbers(parts["BYMINUTE"], 0..59) ?: listOf(0)
        val hours = numbers(parts["BYHOUR"], 0..23) ?: listOf(0)
        times = hours.flatMap { hour -> minutes.map { LocalTime.of(hour, it) } }.distinct().sorted()
    }

    /** The days that match in each day, week, month or year that the rule looks at. */
    fun periods(start: LocalDate): Sequence<List<LocalDate>> = when (freq) {
        "DAILY" -> steps(start, ChronoUnit.DAYS).map { listOf(it).filter(::matches) }
        "WEEKLY" -> {
            val first = start.minusDays(Math.floorMod(start.dayOfWeek.value - weekStart.value, 7).toLong())
            steps(first, ChronoUnit.WEEKS).map { week ->
                val days = (0L..6L).map(week::plusDays)
                if (byDay == null && byMonthDay == null) {
                    days.filter { it.dayOfWeek == start.dayOfWeek && inMonth(it) }
                } else {
                    days.filter(::matches)
                }
            }
        }
        "MONTHLY" -> steps(start.withDayOfMonth(1), ChronoUnit.MONTHS).map { monthDays(YearMonth.from(it), start) }
        else -> steps(start.withDayOfYear(1), ChronoUnit.YEARS).map { yearDays(it.year, start) }
    }

    private fun steps(first: LocalDate, unit: ChronoUnit) =
        generateSequence(0L) { it + interval }.map { first.plus(it, unit) }.takeWhile { it.year <= LAST_YEAR }

    private fun monthDays(month: YearMonth, start: LocalDate): List<LocalDate> {
        val days = (1..month.lengthOfMonth()).map(month::atDay)
        if (byDay == null && byMonthDay == null) return days.filter { it.dayOfMonth == start.dayOfMonth && inMonth(it) }
        return days.filter { inMonth(it) && onMonthDay(it) && onWeekday(it, days) }
    }

    private fun yearDays(year: Int, start: LocalDate): List<LocalDate> {
        val months = (1..12).map { YearMonth.of(year, it) }
        if (byDay != null && byMonth == null) {
            val days = months.flatMap { month -> (1..month.lengthOfMonth()).map(month::atDay) }
            return days.filter { onMonthDay(it) && onWeekday(it, days) }
        }
        if (byDay == null && byMonthDay == null && byMonth == null) {
            return monthDays(months[start.monthValue - 1], start)
        }
        return months.flatMap { monthDays(it, start) }
    }

    private fun matches(day: LocalDate) =
        inMonth(day) && onMonthDay(day) && (byDay == null || byDay.any { it.day == day.dayOfWeek })

    private fun inMonth(day: LocalDate) = byMonth == null || day.monthValue in byMonth

    private fun onMonthDay(day: LocalDate) =
        byMonthDay == null || day.dayOfMonth in byMonthDay || day.dayOfMonth - day.lengthOfMonth() - 1 in byMonthDay

    private fun onWeekday(day: LocalDate, period: List<LocalDate>) = byDay == null || byDay.any {
        val fromStart = ChronoUnit.DAYS.between(period.first(), day).toInt() / 7 + 1
        val fromEnd = -(ChronoUnit.DAYS.between(day, period.last()).toInt() / 7 + 1)
        it.day == day.dayOfWeek && (it.nth == 0 || it.nth == fromStart || it.nth == fromEnd)
    }

    fun pick(found: List<LocalDateTime>): List<LocalDateTime> {
        if (bySetPos == null) return found
        return bySetPos.mapNotNull { found.getOrNull(if (it > 0) it - 1 else found.size + it) }.distinct().sorted()
    }

    private fun positive(text: String?): Int? {
        if (text == null) return null
        return requireNotNull(text.toIntOrNull()?.takeIf { it > 0 }) { "INTERVAL and COUNT must be at least 1" }
    }

    private fun numbers(text: String?, range: IntRange, orNegative: Boolean = false): List<Int>? = text?.split(",")?.map {
        val number = requireNotNull(it.toIntOrNull()) { "not a number: $it" }
        require(number in range || (orNegative && -number in range)) { "out of range: $it" }
        number
    }

    private fun weekday(code: String): DayOfWeek {
        require(code in WEEKDAY_CODES) { "not a weekday: $code" }
        return DayOfWeek.of(WEEKDAY_CODES.indexOf(code) + 1)
    }

    private fun readUntil(text: String): LocalDateTime {
        val match = requireNotNull(Regex("([0-9]{4})([0-9]{2})([0-9]{2})(?:T([0-9]{2})([0-9]{2})([0-9]{2}))?").matchEntire(text)) {
            "write UNTIL as a local date, such as 20271231"
        }
        val numbers = match.groupValues.drop(1).map { it.ifEmpty { "0" }.toInt() }
        return LocalDateTime.of(numbers[0], numbers[1], numbers[2], numbers[3], numbers[4], numbers[5])
    }
}
