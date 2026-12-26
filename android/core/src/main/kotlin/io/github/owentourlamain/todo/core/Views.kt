package io.github.owentourlamain.todo.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** The icon beside the line under a title. */
enum class Mark { REPEAT, DATE, WEEKDAY, ASAP }

/** How much of today is done, for a task with several times a day. */
data class Progress(val done: Int, val total: Int) {
    val words get() = "$done of $total done"
}

/** A task plus the words that describe it at the moment. */
data class TaskView(
    val task: Task,
    val label: String?, // the few words at the end of its row: how late, or when due if that isn't just today
    val due: String?,
    val dueDay: LocalDate?,
    val dueTime: LocalTime?,
    val overdue: Boolean,
    val daysLeft: Long, // 0 if it is due today or has no date, and less if it is late
    val mark: Mark?,
    val markDay: Int?, // the day of the month in a DATE mark
    val often: String?, // how it repeats
    val under: String?, // the line under its title
    val progress: Progress?,
    val skipTo: String?, // for repeating tasks: the day of the turn after this one
    val movable: Boolean, // to another day
    val waiting: String?,
    val latest: HistoryLine? = null, // the last entry in a project's log
)

/** A line of a task's history. */
data class HistoryLine(val entry: Completion, val what: String, val at: String)

/** A day that a task can be moved to, and whether anything is due then. */
data class DayChoice(val day: LocalDate, val tasks: Int)

/** A day on the timeline, or everything that is late. */
data class Stop(val name: String, val views: List<TaskView>, val late: Boolean = false)

/** The to-do list: what to do today, and what is coming up. */
data class TaskList(
    val today: List<TaskView>,
    val upcoming: List<TaskView>,
    val doneToday: List<Pair<HistoryLine, Task>>,
)

/** Every task that isn't a project. */
data class AllTasks(
    val due: List<TaskView>, // ASAP first, then the soonest
    val undated: List<TaskView>,
    val onHold: List<TaskView>,
    val finished: List<TaskView>,
)

/** How far ahead to look. A week would bring back a weekly task as soon as it was done. */
private const val UPCOMING_DAYS = 6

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
        val dueTime = task.due?.localParts(zone)?.second
        val daysLeft = if (dueDay == null) 0 else ChronoUnit.DAYS.between(today, dueDay)
        // Several times a day is a count, not a time to be late for.
        val overdue = task.due != null && task.times.isEmpty() && isOverdue(task.due, now, zone)
        val often = describeRepeat(task)
        val mark = markOf(task)
        return TaskView(
            task = task,
            label = when {
                dueDay == null -> null
                overdue -> describeLateness(task, -daysLeft, dueTime)
                task.times.isNotEmpty() -> if (daysLeft > 0) describeSoon(dueDay) else null
                daysLeft > 0 -> listOfNotNull(describeSoon(dueDay), dueTime?.clock).joinToString()
                else -> dueTime?.clock
            },
            due = task.due?.let(::describeDue),
            dueDay = dueDay,
            dueTime = dueTime,
            overdue = overdue,
            daysLeft = daysLeft,
            mark = mark,
            markDay = if (mark == Mark.DATE) dayOfMonth(task) else null,
            often = often,
            under = describeWaiting(task) ?: when {
                task.asap -> ASAP
                often != null -> listOfNotNull(often, describeLastDone(task)).joinToString(" - ")
                else -> dueDay?.let { writeDate(it, today) }
            },
            progress = if (task.times.isEmpty() || dueDay != today) {
                null
            } else {
                Progress(task.times.count { it < dueTime }, task.times.size)
            },
            skipTo = if (task.behaviour != Behaviour.RECURRING) null else nextDue(task.trigger, now, task.due)?.let(::describeDue),
            movable = task.behaviour.dated && !task.fixedDate,
            waiting = describeWaiting(task),
            latest = latest?.let(::line),
        )
    }

    fun history(task: Task): List<HistoryLine> = tasks.history(task.id).map(::line)

    val list: TaskList by lazy {
        val views = active.filter { it.behaviour != Behaviour.SOMEDAY }.map(::view)
        TaskList(
            // The sort keeps the order of the rest: soonest due first.
            today = views.filter(::isForToday).sortedWith(
                compareByDescending<TaskView> { it.task.important }
                    .thenByDescending { it.overdue }
                    .thenBy { it.daysLeft }
                    .thenByDescending { it.task.asap },
            ),
            upcoming = views.filter { it.dueDay != null && !isForToday(it) && isSoon(it.task, it.dueDay) },
            doneToday = tasks.doneToday(now).map { (entry, task) -> line(entry) to task },
        )
    }

    /** An important task stays in sight even if it has no date. */
    private fun isForToday(view: TaskView) =
        if (view.dueDay == null) view.task.asap || view.task.important else view.dueDay <= today

    /** Daily tasks would only fill the list: they always come back tomorrow. */
    private fun isSoon(task: Task, day: LocalDate) =
        !isDaily(task) && day <= today.plusDays(maxOf(UPCOMING_DAYS, task.showDaysBefore ?: 0).toLong())

    val everything: AllTasks by lazy {
        val views = all.filter { it.behaviour != Behaviour.SOMEDAY }.map(::view)
        val open = views.filter { it.task.status == TaskStatus.ACTIVE }
        AllTasks(
            due = open.filter { it.task.asap } + open.filter { it.task.due != null },
            undated = open.filter { it.task.due == null && !it.task.asap },
            onHold = views.filter { it.waiting != null },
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

    /** Late tasks, then day by day: whole-day ones first, then by time. Undated ones are left out. */
    val timeline: List<Stop> by lazy {
        val dated = active.map(::view).mapNotNull { view ->
            (view.task.due ?: if (view.task.asap) dueOn(today, null, zone) else null)?.let { it to view }
        }
        val (late, coming) = dated.partition { (_, view) -> view.overdue }
        val days = coming.groupBy { (due, _) -> due.at.dayIn(zone) }.toSortedMap().map { (day, found) ->
            val sorted = found.sortedWith(compareBy({ (due, _) -> !due.allDay }, { (due, _) -> due.at }))
            Stop(describeDay(day, today), sorted.map { (due, view) -> view.copy(label = clock(due).takeIf { view.progress == null }) })
        }
        val lateStop = Stop("Late", late.sortedBy { (due, _) -> due.at }.map { it.second }, late = true)
        if (late.isEmpty()) days else listOf(lateStop) + days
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

    /** For a daily task, how long ago it was done says more than how late it is. */
    private fun describeLateness(task: Task, days: Long, time: LocalTime?) = when {
        task.lastDoneAt != null && (inHours(task) || (days > 0 && isDaily(task))) -> describeLast(task.lastDoneAt, inHours(task))
        days > 0 -> "${count(days, "day")} late"
        else -> "Late, ${time?.clock}"
    }

    /** "Tomorrow", then "Wed" while that can only be one day. */
    private fun describeSoon(day: LocalDate) =
        if (ChronoUnit.DAYS.between(today, day) in 2..6) day.weekdayName else describeDay(day, today)

    private fun describeRepeat(task: Task) = when (val trigger = task.trigger) {
        is Trigger.Schedule -> {
            val rule = describeRule(splitRuleTime(trigger.rule).first)
            when {
                trigger.times.isEmpty() -> rule
                isDaily(task) -> describeTimes(trigger.times)
                else -> "$rule, ${describeTimes(trigger.times).replaceFirstChar(Char::lowercase)}"
            }
        }
        is Trigger.AfterCompletion -> describeEvery(trigger.interval)
        is Trigger.At, null -> null
    }

    /** When it was last done, where the days aren't set. A daily task says so once it is late. */
    private fun describeLastDone(task: Task): String? {
        if (task.trigger !is Trigger.AfterCompletion || isDaily(task) && !inHours(task)) return null
        val last = task.lastDoneAt ?: return null
        val hours = inHours(task)
        return describeLast(last, hours).takeIf { !hours || !isOverdue(task.due ?: return null, now, zone) }
    }

    private fun describeLast(last: Instant, inHours: Boolean) =
        "Last done ${describeElapsed(last, now, zone, inHours).replaceFirstChar(Char::lowercase)}"

    private fun describeWaiting(task: Task): String? {
        val waiting = task.waiting ?: return null
        val text = waiting.reason?.let { "Waiting: $it" } ?: "On hold"
        return waiting.until?.let { "$text, until ${describeDay(it.dayIn(zone), today)}" } ?: text
    }
}

private fun inHours(task: Task) = (task.trigger as? Trigger.AfterCompletion)?.interval?.unit == IntervalUnit.HOURS

/** Is it done every day, or more often? */
private fun isDaily(task: Task) = when (val trigger = task.trigger) {
    is Trigger.AfterCompletion -> inHours(task) || trigger.interval == EVERY_DAY
    is Trigger.Schedule -> readRule(splitRuleTime(trigger.rule).first)?.every == EVERY_DAY
    is Trigger.At, null -> false
}

private val EVERY_DAY = Interval(1, IntervalUnit.DAYS)

/** Set dates have a calendar with the day on it, set weekdays one without, and the rest have arrows. */
private fun markOf(task: Task): Mark? = when (val trigger = task.trigger) {
    is Trigger.At -> Mark.DATE
    is Trigger.AfterCompletion -> Mark.REPEAT
    is Trigger.Schedule -> {
        val fields = readRule(splitRuleTime(trigger.rule).first)
        when (fields?.every?.unit) {
            IntervalUnit.WEEKS -> Mark.WEEKDAY
            IntervalUnit.MONTHS, IntervalUnit.YEARS -> if (fields.sameWeekday) Mark.WEEKDAY else Mark.DATE
            else -> Mark.REPEAT
        }
    }
    null -> if (task.asap) Mark.ASAP else null
}

/** The day that a monthly or yearly task repeats on, even if this turn has been moved. */
private fun dayOfMonth(task: Task): Int? = when (val trigger = task.trigger) {
    is Trigger.At -> trigger.date.dayOfMonth
    is Trigger.Schedule -> splitRule(trigger.rule)["BYMONTHDAY"]?.substringAfterLast(",")?.toInt()
    is Trigger.AfterCompletion, null -> null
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
    return writeDate(day, today)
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
            "$text. Next: ${if (due.startsWith("Today")) due.replaceFirstChar(Char::lowercase) else due}"
        }
        Did.SAVED -> "Saved: $title"
        Did.ADDED -> if (dated) "Added: $title. ${view.due ?: "No due date"}" else "Added: $title"
        Did.MOVED -> "Moved: $title. ${view.due ?: "No date"}"
        Did.LOGGED -> "Progress saved"
        Did.UNDONE -> "Put back: $title"
    }
}
