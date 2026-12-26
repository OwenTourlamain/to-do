package io.github.owentourlamain.todo.core

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/*
 * When to notify. Pure functions, with no clock of their own.
 *
 * - A nudge when a task's time comes, for tasks that have one.
 * - Each morning, everything that is on the list for today, as one group.
 */

/** The next time of `task` after `after`, as it is now, or null if there is none. */
fun nextNudge(task: Task, after: Instant, morning: LocalTime, zone: ZoneId): Instant? {
    val due = task.due
    if (task.status != TaskStatus.ACTIVE || due == null || due.allDay) return null
    val trigger = task.trigger
    if (trigger is Trigger.Schedule && trigger.times.isNotEmpty()) {
        return turnsFrom(trigger, due).map { it.at }.firstOrNull { it > after }
    }
    val hours = trigger is Trigger.AfterCompletion && trigger.interval.unit == IntervalUnit.HOURS
    // One that is counted in hours can come round in the night. It waits until the morning.
    val at = if (hours) maxOf(due.at, due.at.dayIn(zone).atTime(morning).atZone(zone).toInstant()) else due.at
    return at.takeIf { it > after }
}

private fun morningAfter(moment: Instant, morning: LocalTime, zone: ZoneId): Instant {
    val day = moment.dayIn(zone)
    return listOf(day, day.plusDays(1)).map { it.atTime(morning).atZone(zone).toInstant() }.first { it > moment }
}

/**
 * Keeps track of which notifications are to come.
 *
 * `nudges` and `daily` are whether to have each kind, and `morning` is when the daily one comes.
 */
class ReminderPlan(
    private val tasks: List<Task>,
    private val lastChecked: Instant,
    private val morning: LocalTime,
    private val zone: ZoneId,
    nudges: Boolean = true,
    daily: Boolean = true,
) {
    /** A change to a task counts as having seen it, so only what comes up after that is news. */
    private val coming = if (!nudges) emptyList() else tasks.mapNotNull { task ->
        nextNudge(task, maxOf(lastChecked, task.updatedAt), morning, zone)?.let { it to task }
    }.sortedBy { (at, _) -> at }

    private val nextDaily = if (daily) morningAfter(lastChecked, morning, zone) else null

    /** The tasks whose time has come since the last check. */
    fun nudges(now: Instant): List<Task> = coming.filter { (at, _) -> at <= now }.map { (_, task) -> task }

    /** Is it time for today's list? */
    fun daily(now: Instant): Boolean = nextDaily != null && nextDaily <= now

    /** When to check again, if nothing changes. */
    fun next(): Instant? = listOfNotNull(coming.firstOrNull()?.first, nextDaily).minOrNull()
}

/** The line under the title of a notification. */
fun describeReminder(view: TaskView): String {
    val progress = view.progress
    val time = view.dueTime
    return when {
        progress != null -> progress.words
        view.daysLeft < 0 -> view.label!!
        time != null -> "Due at ${time.clock}"
        view.due != null -> "Due ${view.due.replaceFirstChar(Char::lowercase)}"
        view.task.asap -> ASAP
        else -> "Important"
    }
}
