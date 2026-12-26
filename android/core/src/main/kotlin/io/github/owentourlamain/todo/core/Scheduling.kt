package io.github.owentourlamain.todo.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/*
 * When tasks are due: the same rules as the server's scheduling.py, checked against the same
 * cases (server/tests/fixtures/scheduling.json). Pure functions, with no clock of their own.
 */

enum class IntervalUnit(val designator: Char) {
    HOURS('H'),
    DAYS('D'),
    WEEKS('W'),
    MONTHS('M'),
    YEARS('Y'),
    ;

    val plural = name.lowercase()
    val singular = plural.removeSuffix("s")
}

/** A whole number of one unit, written as an ISO 8601 duration: P3D, P2W, P1M, PT6H. */
data class Interval(val count: Int, val unit: IntervalUnit) {
    override fun toString() = "P${if (unit == IntervalUnit.HOURS) "T" else ""}$count${unit.designator}"

    /** The day this long after `day`, or the month's last day if the month is too short. */
    fun afterDay(day: LocalDate): LocalDate = when (unit) {
        IntervalUnit.DAYS -> day.plusDays(count.toLong())
        IntervalUnit.WEEKS -> day.plusWeeks(count.toLong())
        IntervalUnit.MONTHS -> day.plusMonths(count.toLong())
        IntervalUnit.YEARS -> day.plusYears(count.toLong())
        IntervalUnit.HOURS -> throw IllegalArgumentException("hours can't be added to a day")
    }

    companion object {
        private val PATTERN = Regex("P([1-9][0-9]{0,2})([DWMY])|PT([1-9][0-9]{0,2})(H)")

        fun parse(text: String): Interval {
            val match = requireNotNull(PATTERN.matchEntire(text)) { "not a supported interval: $text" }
            val (count, designator) = match.groupValues.drop(1).filter { it.isNotEmpty() }
            return Interval(count.toInt(), IntervalUnit.entries.first { it.designator == designator[0] })
        }
    }
}

/** Due on a day, or at a time on that day. All-day dues are stored as local midnight. */
fun dueOn(day: LocalDate, at: LocalTime?, zone: ZoneId) =
    Due(day.atTime(at ?: LocalTime.MIDNIGHT).atZone(zone).toInstant(), allDay = at == null)

fun Instant.dayIn(zone: ZoneId): LocalDate = atZone(zone).toLocalDate()

/** The day and time of day that [dueOn] would turn back into this. */
fun Due.localParts(zone: ZoneId): Pair<LocalDate, LocalTime?> {
    val local = at.atZone(zone)
    return local.toLocalDate() to if (allDay) null else local.toLocalTime()
}

/** Due an interval after `moment`: at a time of day, or all day unless counted in hours. */
fun dueAfter(interval: Interval, moment: Instant, at: LocalTime?, zone: ZoneId): Due {
    if (interval.unit == IntervalUnit.HOURS) {
        val due = moment.plus(interval.count.toLong(), ChronoUnit.HOURS)
        return Due(due.truncatedTo(ChronoUnit.MINUTES), allDay = false)
    }
    return dueOn(interval.afterDay(moment.dayIn(zone)), at, zone)
}

/** A timed task is overdue once its time passes; an all-day one when its day is over. */
fun isOverdue(due: Due, now: Instant, zone: ZoneId) =
    if (due.allDay) now.dayIn(zone) > due.at.dayIn(zone) else now > due.at

/**
 * The first time the rule asks for later than `after`, or null if it has ended.
 *
 * `start` anchors rules such as "every 2 weeks". Rules without BYHOUR are for whole days.
 */
fun nextOccurrence(rule: String, start: LocalDate, after: Instant, zone: ZoneId): Due? {
    val allDay = "BYHOUR" !in splitRule(rule)
    // Start looking a little early, as local times can repeat or be skipped when clocks change.
    val earliest = after.atZone(zone).toLocalDateTime().minusHours(3)
    return occurrences(rule, start)
        .filter { it >= earliest }
        .map { dueOn(it.toLocalDate(), if (allDay) null else it.toLocalTime(), zone) }
        .firstOrNull { it.at > after }
}

/** When a new schedule is first due: from `start` on, leaving out times already gone. */
fun firstOccurrence(rule: String, start: LocalDate, now: Instant, zone: ZoneId): Due? {
    val gone = if ("BYHOUR" in splitRule(rule)) now else dueOn(now.dayIn(zone), null, zone).at
    val begin = maxOf(dueOn(start, null, zone).at, gone)
    return nextOccurrence(rule, start, begin.minusNanos(1), zone)
}

/** The first few times a new schedule is due. Fewer if it ends. */
fun firstOccurrences(rule: String, start: LocalDate, now: Instant, zone: ZoneId, count: Int): List<Due> =
    generateSequence(firstOccurrence(rule, start, now, zone)) { nextOccurrence(rule, start, it.at, zone) }
        .take(count)
        .toList()

/**
 * When a recurring task is next due, having just been done or skipped.
 *
 * `due` is the turn that this was for, which may still be in the future.
 */
fun nextDue(trigger: Trigger?, doneAt: Instant, due: Due? = null): Due? = when (trigger) {
    is Trigger.Schedule ->
        if (trigger.times.isNotEmpty() && due != null) {
            turnsFrom(trigger, due).elementAtOrNull(1)
        } else {
            nextOccurrence(trigger.rule, trigger.start, if (due == null) doneAt else maxOf(doneAt, due.at), trigger.zone)
        }
    is Trigger.AfterCompletion -> dueAfter(trigger.interval, doneAt, trigger.time, trigger.zone)
    is Trigger.At, null -> null
}

/** `due` and every turn after it, for a task that is done several times a day. */
fun turnsFrom(trigger: Trigger.Schedule, due: Due): Sequence<Due> {
    val (first, at) = due.localParts(trigger.zone)
    val days = occurrences(trigger.rule, trigger.start).map { it.toLocalDate() }.filter { it > first }
    return trigger.times.asSequence().filter { at == null || it >= at }.map { first to it }
        .plus(days.flatMap { day -> trigger.times.map { day to it } })
        .map { (day, time) -> dueOn(day, time, trigger.zone) }
}

/**
 * The task as it is on `today`, if it is done several times a day.
 *
 * Each day starts again, so turns that were missed on an earlier day are left behind.
 */
fun Task.startingAgain(today: LocalDate): Task {
    val schedule = trigger as? Trigger.Schedule ?: return this
    if (schedule.times.isEmpty() || due == null || due.at.dayIn(schedule.zone) >= today) return this
    val day = occurrences(schedule.rule, schedule.start).map { it.toLocalDate() }.firstOrNull { it >= today } ?: return this
    return copy(due = dueOn(day, schedule.times.first(), schedule.zone))
}

/**
 * What a routine became. They were a kind of their own, with no due date, until version 0.3.
 *
 * Now they repeat after they were last done. One that was never done is due from when it was added.
 */
fun routineAsRepeat(interval: Interval, lastDoneAt: Instant?, createdAt: Instant, zone: ZoneId): Pair<Trigger, Due> =
    Trigger.AfterCompletion(interval, null, zone) to
        (lastDoneAt?.let { dueAfter(interval, it, null, zone) } ?: dueOn(createdAt.dayIn(zone), null, zone))
