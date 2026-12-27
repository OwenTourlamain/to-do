package io.github.owentourlamain.todo.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/*
 * When to notify. Pure functions, with no clock of their own.
 *
 * There are two kinds: nudges, which ask for something to be done now, and today's list, which
 * stays in sight from the morning until all of it is done.
 *
 * When a task nudges:
 * - A one-off with a time: an hour before, when it is due, and an hour after.
 * - A repeating task with a time, or one counted in hours: when it is due, and an hour after.
 * - Several times a day: at each of its times, and an hour after if the next isn't due by then.
 * - An important task with a time: every hour after it is due, and then each evening.
 * - An important task for a whole day, or ASAP: in the evening, each day until it is done.
 * - Anything else is only on today's list.
 *
 * Reminding again waits for the day: it is never before the morning or late in the evening.
 */

enum class NudgeKind { SOON, DUE, AGAIN }

data class Nudge(val at: Instant, val kind: NudgeKind)

private val HOUR: Duration = Duration.ofHours(1)
private val EVENING: LocalTime = LocalTime.of(18, 0)
private val LATE: LocalTime = LocalTime.of(21, 0)

/** How long today's list stays away after it is swiped away. */
val LIST_COMES_BACK: Duration = Duration.ofMinutes(5)

private fun LocalDate.at(time: LocalTime, zone: ZoneId): Instant = atTime(time).atZone(zone).toInstant()

/** Every nudge of `task` after `after`, in order, if nothing is done about it. */
fun nudgesOf(task: Task, after: Instant, morning: LocalTime, zone: ZoneId): Sequence<Nudge> {
    if (task.status != TaskStatus.ACTIVE) return emptySequence()
    val due = task.due
    val trigger = task.trigger
    val all = when {
        due == null -> if (task.asap && task.important) evenings(after.dayIn(zone), morning, zone) else emptySequence()
        trigger is Trigger.Schedule && trigger.times.isNotEmpty() -> turnNudges(trigger, due, task.important, morning)
        due.allDay -> if (task.important) evenings(due.at.dayIn(zone), morning, zone) else emptySequence()
        else -> timedNudges(task, due, morning, zone)
    }
    return all.dropWhile { it.at <= after }
}

private fun evenings(from: LocalDate, morning: LocalTime, zone: ZoneId) =
    generateSequence(from) { it.plusDays(1) }.map { Nudge(it.at(maxOf(EVENING, morning), zone), NudgeKind.AGAIN) }

private fun turnNudges(trigger: Trigger.Schedule, due: Due, important: Boolean, morning: LocalTime): Sequence<Nudge> {
    val zone = trigger.zone
    val turns = turnsFrom(trigger, due).map { it.at }
    // A rule can end, and its last turn has none after it.
    return (turns.map<Instant, Instant?> { it } + null).zipWithNext().flatMap { (turn, next) ->
        val again = hoursAfter(turn!!, important, morning, zone).takeWhile { next == null || it.at < next }
        sequenceOf(Nudge(turn, NudgeKind.DUE)) + again
    }
}

private fun timedNudges(task: Task, due: Due, morning: LocalTime, zone: ZoneId): Sequence<Nudge> {
    val trigger = task.trigger
    val hours = trigger is Trigger.AfterCompletion && trigger.interval.unit == IntervalUnit.HOURS
    // One that is counted in hours can come round in the night. It waits until the morning.
    val at = if (hours) maxOf(due.at, due.at.dayIn(zone).at(morning, zone)) else due.at
    val before = if (task.behaviour == Behaviour.ONCE) sequenceOf(Nudge(at - HOUR, NudgeKind.SOON)) else emptySequence()
    val later = if (task.important) evenings(at.dayIn(zone).plusDays(1), morning, zone) else emptySequence()
    return before + Nudge(at, NudgeKind.DUE) + hoursAfter(at, task.important, morning, zone) + later
}

/** An hour after `at`, or every hour of the rest of that day. */
private fun hoursAfter(at: Instant, every: Boolean, morning: LocalTime, zone: ZoneId): Sequence<Nudge> {
    val day = at.dayIn(zone)
    return generateSequence(at + HOUR) { it + HOUR }
        .take(if (every) 24 else 1)
        .filter { it >= day.at(morning, zone) && it <= day.at(LATE, zone) }
        .map { Nudge(it, NudgeKind.AGAIN) }
}

/** When today's list is in sight. */
data class ListTimes(
    val morning: LocalTime,
    val swiped: Instant? = null, // when it was last swiped away
    val asked: Instant? = null, // when it was last asked for, which brings it back whatever the time
) {
    /** From when to show it on the day of `now`. It goes at midnight, and comes back in the morning. */
    private fun from(now: Instant, zone: ZoneId): Instant {
        val start = now.dayIn(zone).at(morning, zone)
        val askedToday = asked?.takeIf { it <= now && it.dayIn(zone) == now.dayIn(zone) }
        val back = swiped?.takeIf { it <= now && (askedToday == null || it > askedToday) }?.plus(LIST_COMES_BACK)
        return maxOf(askedToday?.let { minOf(it, start) } ?: start, back ?: Instant.MIN)
    }

    fun showing(now: Instant, zone: ZoneId) = from(now, zone) <= now

    /** When it next comes or goes. */
    fun next(now: Instant, zone: ZoneId): Instant {
        val midnight = dueOn(now.dayIn(zone).plusDays(1), null, zone).at
        return from(now, zone).takeIf { it > now && it < midnight } ?: midnight
    }
}

/**
 * Keeps track of which notifications are to come.
 *
 * `nudging` is whether to nudge at all, and `list` is null for no list.
 */
class ReminderPlan(
    private val tasks: List<Task>,
    private val lastChecked: Instant,
    private val morning: LocalTime,
    private val zone: ZoneId,
    private val nudging: Boolean = true,
    private val list: ListTimes? = ListTimes(morning),
) {
    /** A change to a task counts as having seen it, so only what comes up after that is news. */
    private fun coming(task: Task) = nudgesOf(task, maxOf(lastChecked, task.updatedAt), morning, zone)

    /** The tasks that have come up since the last check, each with its latest nudge. */
    fun nudges(now: Instant): List<Pair<Task, Nudge>> =
        if (!nudging) {
            emptyList()
        } else {
            tasks.mapNotNull { task -> coming(task).takeWhile { it.at <= now }.lastOrNull()?.let { task to it } }
                .sortedBy { (_, nudge) -> nudge.at }
        }

    /** Is today's list new since the last check? That is worth a sound, and coming back isn't. */
    fun morningCame(now: Instant): Boolean {
        val start = now.dayIn(zone).at(morning, zone)
        return list != null && start > lastChecked && start <= now
    }

    /** When to check again, if nothing changes. */
    fun next(now: Instant): Instant? {
        val nudge = if (nudging) tasks.mapNotNull { coming(it).firstOrNull()?.at }.minOrNull() else null
        return listOfNotNull(nudge, list?.next(now, zone)).minOrNull()
    }
}

/** The line under the title of a notification. A nudge at the very time is for something due, not late. */
fun describeReminder(view: TaskView, kind: NudgeKind = NudgeKind.AGAIN): String {
    val progress = view.progress
    val time = view.dueTime
    return when {
        progress != null -> progress.words
        view.daysLeft < 0 || (view.overdue && kind == NudgeKind.AGAIN) -> view.label!!
        time != null -> "Due at ${time.clock}"
        view.due != null -> "Due ${view.due.replaceFirstChar(Char::lowercase)}"
        view.task.asap -> ASAP
        else -> "Important"
    }
}

/** Sorts notifications as the to-do list is sorted. It only changes when the task does, or the day. */
fun reminderOrder(view: TaskView): String = listOf(
    if (view.task.important) 0 else 1,
    if (view.overdue) 0 else 1,
    "%06d".format(Locale.ROOT, view.daysLeft + 500_000),
    if (view.task.asap) 0 else 1,
    "%016d".format(Locale.ROOT, view.task.due?.at?.toEpochMilli() ?: 0),
).joinToString("")
