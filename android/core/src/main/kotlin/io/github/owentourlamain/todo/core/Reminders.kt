package io.github.owentourlamain.todo.core

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/*
 * When to notify about a task. Pure functions, with no clock of their own.
 *
 * - A task with a time: at that time.
 * - A task for a whole day: on the morning of that day.
 * - A routine: on the morning it comes round again, and each morning after until it is done.
 * - An important task that is late: again each morning.
 * - A task on hold until a day: on that morning.
 *
 * Anything else is only in the list: no date, on hold with no end, projects.
 */

/** The first time after `after` to notify about `task` as it is now, or null if there is none. */
fun nextReminder(task: Task, after: Instant, morning: LocalTime, zone: ZoneId): Instant? {
    val first = firstReminder(task, morning, zone) ?: return null
    if (first > after) return first
    val again = task.status == TaskStatus.ACTIVE && (task.important || task.behaviour == Behaviour.HABIT)
    return if (again) morningAfter(after, morning, zone) else null
}

private fun firstReminder(task: Task, morning: LocalTime, zone: ZoneId): Instant? {
    fun morningOf(moment: Instant) = moment.dayIn(zone).atTime(morning).atZone(zone).toInstant()

    if (task.status == TaskStatus.WAITING) return task.waiting?.until?.let(::morningOf)
    if (task.status != TaskStatus.ACTIVE) return null
    if (task.targetInterval != null) {
        val last = task.lastDoneAt ?: return morningAfter(task.createdAt, morning, zone)
        // One that is counted in hours can come round in the night. It waits until the morning.
        val round = dueAfter(task.targetInterval, last, null, zone).at
        return maxOf(round, morningOf(round))
    }
    val due = task.due ?: return null
    return if (due.allDay) morningOf(due.at) else due.at
}

private fun morningAfter(moment: Instant, morning: LocalTime, zone: ZoneId): Instant {
    val day = moment.dayIn(zone)
    return listOf(day, day.plusDays(1)).map { it.atTime(morning).atZone(zone).toInstant() }.first { it > moment }
}

/** A task to notify about, and since when. */
data class Reminder(val task: Task, val at: Instant)

/** Keeps track of which reminders are to come. `morning` is when to remind of whole-day tasks. */
class ReminderPlan(
    private val tasks: List<Task>,
    private val lastChecked: Instant,
    private val morning: LocalTime,
    private val zone: ZoneId,
) {

    /** What to notify about at `now`: what has come up since the last check. */
    fun ready(now: Instant): List<Reminder> = coming().filter { it.at <= now }

    /** When to check again, if nothing changes. */
    fun next(): Instant? = coming().minOfOrNull { it.at }

    /** A change to a task counts as having seen it, so only what comes up after that is news. */
    private fun coming() = tasks.mapNotNull { task ->
        nextReminder(task, maxOf(lastChecked, task.updatedAt), morning, zone)?.let { Reminder(task, it) }
    }.sortedBy { it.at }
}

/** The line under the title of a notification. */
fun describeReminder(view: TaskView): String {
    val task = view.task
    val time = view.dueTime
    return when {
        task.behaviour == Behaviour.HABIT ->
            if (task.lastDoneAt == null) "Not done yet" else "Last done ${view.label?.replaceFirstChar(Char::lowercase)}"
        view.due == null -> "Off hold"
        view.daysLate > 0 -> view.label!!
        time != null -> "Due at ${time.clock}"
        else -> "Due ${view.due.replaceFirstChar(Char::lowercase)}"
    }
}
