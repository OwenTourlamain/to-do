package io.github.owentourlamain.todo.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** A task plus the words that describe it at the moment. The same wording as the web app. */
data class TaskView(
    val task: Task,
    val label: String?, // the few words at the end of its row: how late, when due, or last done
    val due: String?,
    val dueDay: LocalDate?,
    val dueTime: LocalTime?,
    val overdue: Boolean,
    val daysLate: Long, // 0 if it is due today, or in the future
    val today: Boolean, // due today, or before
    val later: Boolean, // not due yet, nor soon enough to show early
    val often: String?, // how it repeats, or how often a routine should be done
    val skipTo: String?, // for repeating tasks: the day of the turn after this one
    val movable: Boolean, // to another day
    val stale: Boolean, // a routine that needs doing
    val waiting: String?,
    val latest: HistoryLine? = null, // the last entry in a project's log
)

/** A line of a task's history. */
data class HistoryLine(val entry: Completion, val what: String, val at: String)

/** A day that a task can be moved to, and whether anything is due then. */
data class DayChoice(val day: LocalDate, val tasks: Int)

/** A day on the timeline, or everything that is late. */
data class Stop(val name: String, val views: List<TaskView>, val late: Boolean = false)

/** The to-do list, in the order its groups are shown. */
data class TaskList(
    val important: List<TaskView>,
    val today: List<TaskView>,
    val staleRoutines: List<TaskView>,
    val upcoming: List<TaskView>,
    val undated: List<TaskView>,
    val freshRoutines: List<TaskView>,
    val later: List<TaskView>,
    val onHold: List<TaskView>,
    val doneToday: List<Pair<HistoryLine, Task>>,
    val finished: List<TaskView>,
)

data class ProjectList(val open: List<TaskView>, val onHold: List<TaskView>, val finished: List<TaskView>)

/** Everything as it looks at one moment, `now`. */
class Overview(private val tasks: Tasks, val now: Instant) {
    private val zone: ZoneId = tasks.zone
    val today: LocalDate = now.dayIn(zone)
    private val all: List<Task> = tasks.all(now)
    private val active = all.filter { it.status == TaskStatus.ACTIVE }

    /** The week from tomorrow on. */
    val nextDays: List<DayChoice> = run {
        val busy = active.mapNotNull { it.due?.at?.dayIn(zone) }.groupingBy { it }.eachCount()
        (1L..7L).map { today.plusDays(it) }.map { DayChoice(it, busy[it] ?: 0) }
    }

    fun view(task: Task, latest: Completion? = null): TaskView {
        val dueDay = task.due?.at?.dayIn(zone)
        val daysLeft = if (dueDay == null) 0 else ChronoUnit.DAYS.between(today, dueDay)
        val due = task.due?.let(::describeDue)
        val overdue = task.due != null && isOverdue(task.due, now, zone)
        return TaskView(
            task = task,
            label = if (overdue) describeLateness(-daysLeft, task.due) else due ?: describeLastDone(task),
            due = due,
            dueDay = dueDay,
            dueTime = task.due?.localParts(zone)?.second,
            overdue = overdue,
            daysLate = (-daysLeft).coerceAtLeast(0),
            today = task.due != null && daysLeft <= 0,
            later = daysLeft > (task.showDaysBefore ?: 0),
            often = task.targetInterval?.let(::describeEvery) ?: describeRepeat(task),
            skipTo = if (task.behaviour != Behaviour.RECURRING) null else nextDue(task.trigger, now, task.due)?.let(::describeDue),
            movable = task.behaviour.dated && !task.fixedDate,
            stale = tasks.needsDoing(task, now),
            waiting = describeWaiting(task),
            latest = latest?.let(::line),
        )
    }

    fun history(task: Task): List<HistoryLine> = tasks.history(task.id).map(::line)

    val list: TaskList by lazy {
        val views = all.filter { it.behaviour != Behaviour.SOMEDAY }.map(::view)
        val current = views.filter { it.task.status == TaskStatus.ACTIVE }
        val routines = current.filter { it.task.behaviour == Behaviour.HABIT }.sortedBy { it.task.lastDoneAt ?: it.task.createdAt }
        val dated = current.filter { it.task.behaviour.dated }
        val shown = dated.filter { !it.later } + routines.filter { it.stale }
        val (important, rest) = shown.partition { it.task.important }
        TaskList(
            important = important,
            today = rest.filter { it.today },
            staleRoutines = rest.filter { it.stale },
            upcoming = rest.filter { it.task.due != null && !it.today },
            undated = rest.filter { it.task.due == null && !it.stale },
            freshRoutines = routines.filter { !it.stale },
            later = dated.filter { it.later },
            onHold = views.filter { it.waiting != null },
            doneToday = tasks.doneToday(now).map { (entry, task) -> line(entry) to task },
            finished = views.filter { it.task.status == TaskStatus.DONE }
                .sortedWith(compareByDescending<TaskView> { it.task.updatedAt }.thenByDescending { it.task.id }),
        )
    }

    /** The projects worked on last come first, then new ones. */
    val projects: ProjectList by lazy {
        val views = all.filter { it.behaviour == Behaviour.SOMEDAY }
            .map { view(it, tasks.history(it.id, limit = 1).firstOrNull()) }
            .sortedWith(
                compareBy<TaskView> { it.latest == null }.thenByDescending { it.latest?.entry?.at ?: it.task.createdAt },
            )
        ProjectList(
            open = views.filter { it.task.status == TaskStatus.ACTIVE },
            onHold = views.filter { it.waiting != null },
            finished = views.filter { it.task.status == TaskStatus.DONE },
        )
    }

    /**
     * Late tasks, then day by day: whole-day ones first, then by time.
     *
     * A routine goes on the day it comes round again, or today if that has passed. Tasks with no
     * day at all are left out.
     */
    val timeline: List<Stop> by lazy {
        val dated = active.map(::view).mapNotNull { view -> (view.task.due ?: nextTime(view))?.let { it to view } }
        val (late, coming) = dated.partition { (_, view) -> view.overdue }
        val days = coming.groupBy { (due, _) -> due.at.dayIn(zone) }.toSortedMap().map { (day, found) ->
            val sorted = found.sortedWith(compareBy({ (due, _) -> !due.allDay }, { (due, _) -> due.at }))
            Stop(describeDay(day, today), sorted.map { (due, view) -> if (view.stale) view else view.copy(label = clock(due)) })
        }
        val lateStop = Stop("Late", late.sortedBy { (due, _) -> due.at }.map { it.second }, late = true)
        if (late.isEmpty()) days else listOf(lateStop) + days
    }

    private fun nextTime(view: TaskView): Due? {
        val target = view.task.targetInterval ?: return null
        val last = view.task.lastDoneAt
        return if (view.stale || last == null) dueOn(today, null, zone) else dueAfter(target, last, null, zone)
    }

    private fun clock(due: Due) = due.localParts(zone).second?.clock

    private fun line(entry: Completion) = HistoryLine(
        entry,
        what = when (entry.kind) {
            CompletionKind.DONE -> "Done"
            CompletionKind.SKIPPED -> "Skipped"
            CompletionKind.MISSED -> "Missed"
            CompletionKind.PROGRESS -> "Progress"
        },
        at = describeDue(Due(entry.at, allDay = false)),
    )

    private fun describeDue(due: Due): String {
        val day = describeDay(due.at.dayIn(zone), today)
        return clock(due)?.let { "$day, $it" } ?: day
    }

    private fun describeLateness(days: Long, due: Due) = if (days > 0) "${count(days, "day")} late" else "Late, ${clock(due)}"

    private fun describeRepeat(task: Task) = when (val trigger = task.trigger) {
        is Trigger.Schedule -> describeRule(splitRuleTime(trigger.rule).first)
        is Trigger.AfterCompletion -> "${describeInterval(trigger.interval)} after last done"
        is Trigger.At, null -> null
    }

    private fun describeWaiting(task: Task): String? {
        val waiting = task.waiting ?: return null
        val text = waiting.reason?.let { "Waiting: $it" } ?: "On hold"
        return waiting.until?.let { "$text, until ${describeDay(it.dayIn(zone), today)}" } ?: text
    }

    private fun describeLastDone(task: Task): String? {
        val target = task.targetInterval ?: return null
        val last = task.lastDoneAt ?: return "Not done yet"
        return describeElapsed(last, now, zone, inHours = target.unit == IntervalUnit.HOURS)
    }
}

/**
 * How long ago. Days go by the calendar, so late last night is "Yesterday".
 *
 * With `inHours` it counts real hours instead, as in "26 hours ago" or "2 days 3 hours ago".
 */
fun describeElapsed(then: Instant, now: Instant, zone: ZoneId, inHours: Boolean): String {
    val minutes = Duration.between(then, now).toMinutes().coerceAtLeast(0)
    val hours = minutes / 60
    if (minutes < 1) return "Just now"
    if (hours < 1) return "${count(minutes, "minute")} ago"
    val days = ChronoUnit.DAYS.between(then.dayIn(zone), now.dayIn(zone))
    if (hours < 48 && (inHours || days < 1)) return "${count(hours, "hour")} ago"
    if (inHours) {
        val rest = if (hours % 24 > 0) " ${count(hours % 24, "hour")}" else ""
        return "${count(hours / 24, "day")}$rest ago"
    }
    return if (days == 1L) "Yesterday" else "$days days ago"
}

fun describeDay(day: LocalDate, today: LocalDate): String {
    when (ChronoUnit.DAYS.between(today, day)) {
        -1L -> return "Yesterday"
        0L -> return "Today"
        1L -> return "Tomorrow"
    }
    val text = "${day.weekdayName} ${day.dayOfMonth} ${day.monthName}"
    return if (day.year == today.year) text else "$text ${day.year}"
}

private fun count(number: Long, unit: String) = if (number == 1L) "1 $unit" else "$number ${unit}s"

/** What was just done to a task, for the message at the bottom of the screen. */
enum class Did { DONE, SKIPPED, SAVED, ADDED, MOVED, LOGGED, UNDONE }

fun describeNotice(did: Did, view: TaskView): String {
    val title = view.task.title
    val dated = view.task.behaviour.dated
    return when (did) {
        Did.DONE, Did.SKIPPED -> {
            val text = "${if (did == Did.DONE) "Done" else "Skipped"}: $title"
            val due = view.due.takeIf { view.task.behaviour == Behaviour.RECURRING } ?: return text
            "$text. Next: ${if (view.today) due.replaceFirstChar(Char::lowercase) else due}"
        }
        Did.SAVED -> "Saved: $title"
        Did.ADDED -> if (dated) "Added: $title. ${view.due ?: "No due date"}" else "Added: $title"
        Did.MOVED -> "Moved: $title. ${view.due ?: "No date"}"
        Did.LOGGED -> "Progress saved"
        Did.UNDONE -> "Put back: $title"
    }
}
