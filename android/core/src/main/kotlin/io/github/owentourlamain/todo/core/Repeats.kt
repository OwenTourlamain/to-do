package io.github.owentourlamain.todo.core

import java.time.LocalDate
import java.time.LocalTime

/*
 * The task form's fixed schedules: from form fields to a repeat rule, and into words.
 *
 * Rules that the form can't express are "custom": the form keeps them as they are.
 */

private val NTH = mapOf("1" to "first", "2" to "second", "3" to "third", "4" to "fourth", "-1" to "last")
private val FREQUENCIES = mapOf(
    "DAILY" to IntervalUnit.DAYS,
    "WEEKLY" to IntervalUnit.WEEKS,
    "MONTHLY" to IntervalUnit.MONTHS,
    "YEARLY" to IntervalUnit.YEARS,
)
private val MONTH_ENDS = setOf("28,29", "28,29,30", "28,29,30,31")

/** What the form has to say about a rule, apart from its time of day and first date. */
data class RuleFields(
    val every: Interval,
    val weekdays: Set<String> = emptySet(), // MO, TU and so on, for weeks
    val sameWeekday: Boolean = false, // for months: "the second Tuesday", not "the 14th"
)

/** Monthly and yearly rules follow the start date. */
fun buildRule(fields: RuleFields, start: LocalDate): String {
    val parts = linkedMapOf("FREQ" to FREQUENCIES.entries.first { it.value == fields.every.unit }.key)
    if (fields.every.count > 1) parts["INTERVAL"] = "${fields.every.count}"
    val weekday = WEEKDAY_CODES[start.dayOfWeek.value - 1]
    when (fields.every.unit) {
        IntervalUnit.WEEKS ->
            parts["BYDAY"] = WEEKDAY_CODES.filter { it in fields.weekdays }.ifEmpty { listOf(weekday) }.joinToString(",")
        IntervalUnit.MONTHS -> if (fields.sameWeekday) {
            val nth = (start.dayOfMonth - 1) / 7 + 1
            parts["BYDAY"] = "${if (nth < 5) nth else -1}$weekday"
        } else {
            parts += dayOfMonth(start)
        }
        IntervalUnit.YEARS -> {
            parts["BYMONTH"] = "${start.monthValue}"
            parts += dayOfMonth(start)
        }
        IntervalUnit.DAYS, IntervalUnit.HOURS -> Unit
    }
    return joinRule(parts)
}

/** That day, or the last day of months that don't have it. */
private fun dayOfMonth(day: LocalDate): Map<String, String> {
    if (day.dayOfMonth <= 28) return mapOf("BYMONTHDAY" to "${day.dayOfMonth}")
    return linkedMapOf("BYMONTHDAY" to (28..day.dayOfMonth).joinToString(","), "BYSETPOS" to "-1")
}

/** The form fields that would make this rule, or null if they can't. */
fun readRule(rule: String): RuleFields? {
    val all = splitRule(rule)
    val every = Interval(all["INTERVAL"]?.toIntOrNull() ?: 1, FREQUENCIES.getValue(all.getValue("FREQ")))
    val parts = all - "FREQ" - "INTERVAL"
    val byDay = parts["BYDAY"].orEmpty()
    val monthDay = parts["BYMONTHDAY"].orEmpty()
    val isMonthDay = (monthDay.toIntOrNull() != null && "BYSETPOS" !in parts) ||
        (monthDay in MONTH_ENDS && parts["BYSETPOS"] == "-1")
    val fields = RuleFields(every)
    return when (every.unit) {
        IntervalUnit.DAYS -> fields.takeIf { parts.isEmpty() }
        IntervalUnit.WEEKS -> {
            val days = byDay.split(",").toSet()
            fields.copy(weekdays = days).takeIf { parts.keys == setOf("BYDAY") && WEEKDAY_CODES.containsAll(days) }
        }
        IntervalUnit.MONTHS -> when {
            parts.keys == setOf("BYDAY") && byDay.dropLast(2) in NTH && byDay.takeLast(2) in WEEKDAY_CODES ->
                fields.copy(sameWeekday = true)
            isMonthDay && (parts.keys - "BYMONTHDAY" - "BYSETPOS").isEmpty() -> fields
            else -> null
        }
        IntervalUnit.YEARS -> fields.takeIf {
            isMonthDay && parts["BYMONTH"]?.toIntOrNull() != null &&
                (parts.keys - "BYMONTHDAY" - "BYSETPOS" - "BYMONTH").isEmpty()
        }
        IntervalUnit.HOURS -> null
    }
}

fun describeInterval(interval: Interval) =
    if (interval.count == 1) "1 ${interval.unit.singular}" else "${interval.count} ${interval.unit.plural}"

fun describeEvery(interval: Interval) = if (interval.count > 1) {
    "Every ${describeInterval(interval)}"
} else {
    when (interval.unit) {
        IntervalUnit.HOURS -> "Hourly"
        IntervalUnit.DAYS -> "Daily"
        IntervalUnit.WEEKS -> "Weekly"
        IntervalUnit.MONTHS -> "Monthly"
        IntervalUnit.YEARS -> "Yearly"
    }
}

/** "Morning and evening" if that says it all, or else "4 times a day". */
fun describeTimes(times: List<LocalTime>): String {
    val parts = times.map {
        when (it.hour) {
            in 4..11 -> "morning"
            in 12..16 -> "afternoon"
            in 17..20 -> "evening"
            else -> "night"
        }
    }
    if (parts.size > 3 || parts.distinct().size < parts.size) return "${times.size} times a day"
    return "${parts.dropLast(1).joinToString()} and ${parts.last()}".replaceFirstChar(Char::uppercase)
}

fun describeRule(rule: String): String {
    val fields = readRule(rule) ?: return "Custom schedule"
    val parts = splitRule(rule)
    val every = describeEvery(fields.every)
    val byDay = parts["BYDAY"].orEmpty()
    val monthDay = parts["BYMONTHDAY"].orEmpty().substringAfterLast(",")
    return when (fields.every.unit) {
        IntervalUnit.WEEKS -> "$every on ${byDay.split(",").joinToString { weekdayName(it) }}"
        IntervalUnit.MONTHS ->
            if (fields.sameWeekday) {
                "$every on the ${NTH[byDay.dropLast(2)]} ${weekdayName(byDay.takeLast(2))}"
            } else {
                "$every on the ${ordinal(monthDay.toInt())}"
            }
        IntervalUnit.YEARS -> "$every on $monthDay ${MONTH_NAMES[parts.getValue("BYMONTH").toInt() - 1]}"
        IntervalUnit.DAYS, IntervalUnit.HOURS -> every
    }
}

private fun weekdayName(code: String) = WEEKDAY_NAMES[WEEKDAY_CODES.indexOf(code)]

private fun ordinal(day: Int): String {
    val ending = if (day in 11..13) "th" else mapOf(1 to "st", 2 to "nd", 3 to "rd")[day % 10] ?: "th"
    return "$day$ending"
}
