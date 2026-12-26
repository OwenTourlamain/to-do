package io.github.owentourlamain.todo.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

const val MAX_TITLE_LENGTH = 500
const val MAX_NOTES_LENGTH = 20_000

/** The task can't be saved. The message is suitable for showing to the user. */
class InvalidTask(message: String) : Exception(message)

/** What someone fills in to describe a task. Dates and times are local to them. */
data class TaskDetails(
    val title: String,
    val notes: String? = null,
    val behaviour: Behaviour = Behaviour.ONCE,
    val dueDate: LocalDate? = null, // when it is next due, if it repeats
    val dueTime: LocalTime? = null,
    val repeatAfter: Interval? = null, // counted from the last completion
    val repeatRule: String? = null, // or a fixed schedule: an RRULE such as FREQ=WEEKLY;BYDAY=MO
    val targetInterval: Interval? = null, // how often to do a habit
    val showDaysBefore: Int? = null,
    val nextStep: String? = null, // for a project
    val important: Boolean = false,
    val fixedDate: Boolean = false,
) {
    /** Only the details that decide when the task is due. */
    val schedule get() = copy(
        title = "", notes = null, showDaysBefore = null, nextStep = null, important = false, fixedDate = false,
    )
}

/**
 * What can be done with tasks: create, edit, move, complete, skip, undo, put on hold and delete.
 *
 * The same rules as the server's services/tasks.py, for one person on one phone. `zone` is their
 * timezone. The text of an [InvalidTask] is shown as it is.
 */
class Tasks(private val store: Store, val zone: ZoneId) {

    fun all(now: Instant): List<Task> = store.transaction { store.tasks().map { wakeIfTime(it, now) } }

    /** Tasks as they were last left: one whose hold has just run out is still on hold. */
    fun asLeft(): List<Task> = store.tasks()

    fun find(id: UUID, now: Instant): Task? = store.transaction { store.task(id)?.let { wakeIfTime(it, now) } }

    fun history(id: UUID, limit: Int? = null): List<Completion> = store.history(id, limit)

    /** What was done today, of any kind of task, newest first. */
    fun doneToday(now: Instant): List<Pair<Completion, Task>> =
        store.historySince(dueOn(now.dayIn(zone), null, zone).at)
            .filter { it.kind == CompletionKind.DONE || it.kind == CompletionKind.PROGRESS }
            .mapNotNull { entry -> store.task(entry.taskId)?.let { entry to it } }

    /** Is this a habit whose target interval has passed? */
    fun needsDoing(task: Task, now: Instant) =
        task.targetInterval != null && isStale(task.targetInterval, task.lastDoneAt, now, zone)

    /** The details that describe `task` as it is now, as a starting point for editing it. */
    fun detailsOf(task: Task): TaskDetails {
        val (date, time) = task.due?.localParts(zone) ?: (null to null)
        val rule = (task.trigger as? Trigger.Schedule)?.let { splitRuleTime(it.rule) }
        return TaskDetails(
            title = task.title,
            notes = task.notes,
            behaviour = task.behaviour,
            dueDate = date,
            dueTime = if (rule != null) rule.second else time,
            repeatAfter = (task.trigger as? Trigger.AfterCompletion)?.interval,
            repeatRule = rule?.first,
            targetInterval = task.targetInterval,
            showDaysBefore = task.showDaysBefore,
            nextStep = task.nextStep,
            important = task.important,
            fixedDate = task.fixedDate,
        )
    }

    fun create(details: TaskDetails, now: Instant): Task = store.transaction {
        val checked = checked(details, now)
        val task = Task(
            id = Ids.next(),
            title = checked.title,
            behaviour = checked.behaviour,
            createdAt = now,
            updatedAt = now,
        )
        scheduled(task.with(checked), checked, now).also(store::save)
    }

    /** Replace the task's details. Saving them unchanged leaves the task as it was. */
    fun edit(id: UUID, details: TaskDetails, now: Instant): Task = store.transaction {
        val task = get(id, now)
        val before = detailsOf(task)
        val checked = checked(details, now)
        if (checked == before) return@transaction task
        val edited = task.with(checked).copy(updatedAt = now)
        (if (checked.schedule != before.schedule) scheduled(edited, checked, now) else edited).also(store::save)
    }

    /**
     * Put a task off (or bring it forward) to another day, at the same time of day.
     *
     * A recurring task moves this turn only: later ones stay on its schedule. Null takes the date
     * off a one-off task.
     */
    fun move(id: UUID, day: LocalDate?, now: Instant): Task = store.transaction {
        val task = get(id, now)
        ensure(task.status != TaskStatus.DONE) { "This task is already done." }
        ensure(task.behaviour.dated) { "Only tasks with a due date can be moved." }
        ensure(!task.fixedDate) { "This task has a fixed date." }
        checkYear(day)
        if (task.behaviour == Behaviour.ONCE) {
            val details = detailsOf(task)
            return@transaction edit(
                id,
                details.copy(
                    dueDate = day,
                    dueTime = if (day == null) null else details.dueTime,
                    showDaysBefore = if (day == null) null else details.showDaysBefore,
                ),
                now,
            )
        }
        val time = task.due?.localParts(zone)?.second
        task.copy(due = dueOn(day ?: throw InvalidTask("Choose a date."), time, zone), updatedAt = now).also(store::save)
    }

    /** Put a task on hold, until the start of a day or until it is resumed. */
    fun hold(id: UUID, reason: String?, until: LocalDate?, now: Instant): Task = store.transaction {
        val task = get(id, now)
        ensure(task.status != TaskStatus.DONE) { "This task is already done." }
        ensure(until == null || until > now.dayIn(zone)) { "Choose a day after today to wait until." }
        checkYear(until)
        val waiting = Waiting(checkedText(reason), until?.let { dueOn(it, null, zone).at })
        task.copy(status = TaskStatus.WAITING, waiting = waiting, updatedAt = now).also(store::save)
    }

    /** Take a task off hold. Does nothing if it isn't on hold. */
    fun resume(id: UUID, now: Instant): Task = store.transaction {
        val task = get(id, now)
        if (task.status != TaskStatus.WAITING) return@transaction task
        task.copy(status = TaskStatus.ACTIVE, waiting = null, updatedAt = now).also(store::save)
    }

    /** Note some work on a project, which stays open. `nextStep` replaces the project's own. */
    fun logProgress(id: UUID, note: String, nextStep: String?, now: Instant): Task = store.transaction {
        val task = get(id, now)
        ensure(task.behaviour == Behaviour.SOMEDAY && task.status != TaskStatus.DONE) {
            "Only open projects have a progress log."
        }
        val text = checkedText(note) ?: throw InvalidTask("Say what you did.")
        store.add(Completion(Ids.next(), task.id, CompletionKind.PROGRESS, at = now, note = text))
        task.copy(nextStep = checkedStep(nextStep), updatedAt = now).also(store::save)
    }

    /**
     * Log that a task was done, now or at the earlier time `doneAt`.
     *
     * A recurring task moves on to its next due time, a habit stays open, and others close. Does
     * nothing if the task is already closed.
     */
    fun complete(id: UUID, now: Instant, doneAt: Instant? = null, note: String? = null): Task =
        finish(id, CompletionKind.DONE, now, doneAt, note)

    /** Move a recurring task on to its next due time without doing it. */
    fun skip(id: UUID, now: Instant): Task = store.transaction {
        ensure(get(id, now).behaviour == Behaviour.RECURRING) { "Only recurring tasks can be skipped." }
        finish(id, CompletionKind.SKIPPED, now, null, null)
    }

    /** Take back the latest history entry, and put the task back to how it was before it. */
    fun undo(id: UUID, entryId: UUID, now: Instant): Task = store.transaction {
        val task = get(id, now)
        val latest = store.history(id, limit = 1).firstOrNull()
        if (latest?.id != entryId) throw InvalidTask("Only the latest entry can be undone.")
        store.undo(entryId, now)
        val status = if (task.status == TaskStatus.DONE) TaskStatus.ACTIVE else task.status
        task.copy(
            status = status,
            due = if (task.behaviour == Behaviour.RECURRING && latest.due != null) latest.due else task.due,
            lastDoneAt = store.history(id).firstOrNull { it.kind == CompletionKind.DONE }?.at,
            updatedAt = now,
        ).also(store::save)
    }

    /** Make a done task active again. Its history stays as it is. */
    fun reopen(id: UUID, now: Instant): Task = store.transaction {
        val task = get(id, now)
        if (task.status != TaskStatus.DONE) return@transaction task
        task.copy(status = TaskStatus.ACTIVE, updatedAt = now).also(store::save)
    }

    fun delete(id: UUID, now: Instant) = store.deleteTask(id, now)

    private fun finish(id: UUID, kind: CompletionKind, now: Instant, doneAt: Instant?, note: String?): Task =
        store.transaction {
            val task = get(id, now)
            if (task.status == TaskStatus.DONE) return@transaction task
            if (doneAt != null) checkDoneAt(task, doneAt, now)
            val at = doneAt ?: now
            val entry = Completion(Ids.next(), task.id, kind, at, checkedText(note), task.due)
            val open = task.copy(
                status = TaskStatus.ACTIVE,
                waiting = null,
                updatedAt = now,
                lastDoneAt = if (kind == CompletionKind.DONE) at else task.lastDoneAt,
            )
            val after = when (task.behaviour) {
                Behaviour.RECURRING -> {
                    val due = nextDue(task.trigger, at, task.due)
                    // No due time: the schedule has come to its end.
                    open.copy(due = due, status = if (due == null) TaskStatus.DONE else TaskStatus.ACTIVE)
                }
                Behaviour.HABIT -> open
                Behaviour.ONCE, Behaviour.SOMEDAY -> open.copy(status = TaskStatus.DONE)
            }
            store.add(entry)
            after.also(store::save)
        }

    /** Entries are only ever added at the end of the history, so that undo stays simple. */
    private fun checkDoneAt(task: Task, doneAt: Instant, now: Instant) {
        ensure(doneAt <= now) { "That time hasn't come yet." }
        ensure(doneAt.dayIn(zone).year >= 2000) { "Choose a year from 2000 on." }
        val latest = store.history(task.id, limit = 1).firstOrNull()
        ensure(latest == null || doneAt > latest.at) { "The history already has something at or after that time." }
    }

    private fun get(id: UUID, now: Instant): Task =
        find(id, now) ?: throw InvalidTask("That task has been deleted.")

    /** Make a waiting task active again once its time has come. Checked whenever tasks are read. */
    private fun wakeIfTime(task: Task, now: Instant): Task {
        val until = task.waiting?.until ?: return task
        if (now < until) return task
        return task.copy(status = TaskStatus.ACTIVE, waiting = null, updatedAt = now).also(store::save)
    }

    private fun Task.with(details: TaskDetails) = copy(
        title = details.title,
        notes = details.notes,
        behaviour = details.behaviour,
        targetInterval = details.targetInterval,
        showDaysBefore = details.showDaysBefore,
        nextStep = details.nextStep,
        important = details.important,
        fixedDate = details.fixedDate,
    )

    /** The task with the trigger and due time that its details ask for. */
    private fun scheduled(task: Task, details: TaskDetails, now: Instant): Task {
        val date = details.dueDate ?: return task.copy(trigger = null, due = null)
        if (details.repeatRule != null) {
            val rule = addRuleTime(details.repeatRule, details.dueTime)
            return task.copy(trigger = Trigger.Schedule(rule, date, zone), due = firstOccurrence(rule, date, now, zone))
        }
        val trigger = if (details.repeatAfter != null) {
            val timed = details.repeatAfter.unit != IntervalUnit.HOURS
            Trigger.AfterCompletion(details.repeatAfter, details.dueTime.takeIf { timed }, zone)
        } else {
            Trigger.At(date, details.dueTime, zone)
        }
        return task.copy(trigger = trigger, due = dueOn(date, details.dueTime, zone))
    }

    /** Tidy the details, or explain what is wrong with them. */
    private fun checked(given: TaskDetails, now: Instant): TaskDetails {
        val title = given.title.trim().replace(Regex("\\s+"), " ")
        ensure(title.isNotEmpty()) { "Enter a title." }
        ensure(title.length <= MAX_TITLE_LENGTH) { "Titles can be up to $MAX_TITLE_LENGTH characters." }
        ensure(given.dueTime == null || given.dueDate != null) { "Choose a date to go with the time." }
        checkYear(given.dueDate)
        var details = given.copy(
            title = title,
            notes = checkedText(given.notes),
            dueTime = given.dueTime?.truncatedTo(ChronoUnit.MINUTES),
            nextStep = checkedStep(given.nextStep),
        )
        ensure(details.nextStep == null || details.behaviour == Behaviour.SOMEDAY) { "Only projects have a next step." }
        if (details.behaviour == Behaviour.RECURRING) {
            if (details.dueDate == null) details = details.copy(dueDate = now.dayIn(zone))
            ensure((details.repeatRule == null) != (details.repeatAfter == null)) { "Choose how often it repeats." }
            if (details.repeatRule != null) details = checkedRule(details, now)
        } else {
            ensure(details.repeatRule == null && details.repeatAfter == null) { "Only recurring tasks can repeat." }
        }
        ensure((details.targetInterval != null) == (details.behaviour == Behaviour.HABIT)) {
            "Only routines have a target interval, and they need one."
        }
        ensure(details.dueDate == null || details.behaviour.dated) { "Only one-off and recurring tasks can have a due date." }
        ensure(!details.important || details.behaviour != Behaviour.SOMEDAY) { "Projects can't be marked as important." }
        ensure(!details.fixedDate || details.dueDate != null) { "Choose a due date to fix." }
        if (details.showDaysBefore != null) {
            ensure(details.showDaysBefore in 1..365) { "Show it from 1 to 365 days before it's due." }
            ensure(details.dueDate != null) { "Choose a due date, so it can be shown before then." }
        }
        return details
    }

    /** Keep one time of day in `dueTime`, and several in the rule itself. */
    private fun checkedRule(given: TaskDetails, now: Instant): TaskDetails {
        val details: TaskDetails
        val first: Due?
        try {
            val (rule, at) = splitRuleTime(given.repeatRule!!)
            details = given.copy(repeatRule = rule, dueTime = if ("BYHOUR" in rule) null else at ?: given.dueTime)
            first = firstOccurrence(addRuleTime(rule, details.dueTime), given.dueDate!!, now, zone)
        } catch (_: RuntimeException) {
            throw InvalidTask("That repeat schedule isn't one this app understands.")
        }
        ensure(first != null) { "That repeat schedule has no dates left." }
        return details
    }

    private fun checkedStep(text: String?): String? {
        val step = text.orEmpty().trim().replace(Regex("\\s+"), " ")
        ensure(step.length <= MAX_TITLE_LENGTH) { "A next step can be up to $MAX_TITLE_LENGTH characters." }
        return step.ifEmpty { null }
    }

    private fun checkedText(text: String?): String? {
        val tidy = text.orEmpty().replace("\r\n", "\n").trim()
        ensure(tidy.length <= MAX_NOTES_LENGTH) { "Notes can be up to $MAX_NOTES_LENGTH characters." }
        return tidy.ifEmpty { null }
    }

    private fun checkYear(day: LocalDate?) =
        ensure(day == null || day.year in 2000..2999) { "Choose a year between 2000 and 2999." }

    private inline fun ensure(condition: Boolean, problem: () -> String) {
        if (!condition) throw InvalidTask(problem())
    }
}
