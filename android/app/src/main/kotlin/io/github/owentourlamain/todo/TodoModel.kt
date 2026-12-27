package io.github.owentourlamain.todo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.owentourlamain.todo.core.Behaviour
import io.github.owentourlamain.todo.core.Completion
import io.github.owentourlamain.todo.core.Did
import io.github.owentourlamain.todo.core.InvalidTask
import io.github.owentourlamain.todo.core.Overview
import io.github.owentourlamain.todo.core.Task
import io.github.owentourlamain.todo.core.TaskForm
import io.github.owentourlamain.todo.core.TaskView
import io.github.owentourlamain.todo.core.Tasks
import io.github.owentourlamain.todo.core.dayIn
import io.github.owentourlamain.todo.core.describeNotice
import io.github.owentourlamain.todo.reminders.Reminders
import io.github.owentourlamain.todo.storage.Settings
import io.github.owentourlamain.todo.storage.SqliteStore
import io.github.owentourlamain.todo.storage.Theme
import io.github.owentourlamain.todo.storage.readBackup
import io.github.owentourlamain.todo.storage.toJson
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.UUID

/** What was just done, with a way back if there is one. */
class Notice(val text: String, val undo: (() -> Unit)? = null, val edit: Task? = null)

/** What the screens show, and everything that can be done from them. */
class TodoModel(
    private val tasks: Tasks,
    private val store: SqliteStore,
    private val settings: Settings,
    private val reminders: Reminders,
) {
    val zone = tasks.zone

    var overview by mutableStateOf(Overview(tasks, now()))
        private set

    var notice by mutableStateOf<Notice?>(null)
        private set

    var theme by mutableStateOf(settings.theme)
        private set

    var notify by mutableStateOf(settings.notify)
        private set

    var daily by mutableStateOf(settings.daily)
        private set

    var morning by mutableStateOf(settings.morning)
        private set

    /** A task to open, from a notification. */
    var asked by mutableStateOf<UUID?>(null)

    fun now(): Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS)

    fun today(): LocalDate = now().dayIn(zone)

    /** Bring the words up to date: "2 hours ago", and what is late. */
    fun refresh() {
        overview = Overview(tasks, now())
    }

    fun view(id: UUID): TaskView? = tasks.find(id, now())?.let { overview.view(it) }

    fun formFor(id: UUID): TaskForm? = tasks.find(id, now())?.let { TaskForm.of(tasks.detailsOf(it)) }

    fun clearNotice() {
        notice = null
    }

    /** Keep a message when going to another screen. */
    fun show(kept: Notice?) {
        notice = kept
    }

    fun pickTheme(picked: Theme) {
        settings.theme = picked
        theme = picked
    }

    fun pickNotify(on: Boolean) {
        settings.daily = daily // it follows this one until it is set
        settings.notify = on
        notify = on
        reminders.restart()
    }

    fun pickDaily(on: Boolean) {
        settings.daily = on
        daily = on
        reminders.restart()
    }

    fun pickMorning(time: LocalTime) {
        settings.morning = time
        morning = time
        reminders.restart()
    }

    /** Put today's list back in the notifications. False if there is nothing on it. */
    fun showListNow() = reminders.showListNow()

    fun canNotify() = reminders.allowed()

    fun find(id: UUID): Task? = tasks.find(id, now())

    fun complete(task: Task, note: String? = null, ago: Duration? = null, at: LocalDateTime? = null) = act {
        val now = now()
        if (alreadyMovedOn(task, now, timed = ago != null || at != null)) return@act
        val doneAt = ago?.let(now::minus) ?: at?.atZone(zone)?.toInstant()
        tell(Did.DONE, tasks.complete(task.id, now, doneAt, note), undoLatest = true)
    }

    fun skip(task: Task) = act {
        if (!alreadyMovedOn(task, now())) tell(Did.SKIPPED, tasks.skip(task.id, now()), undoLatest = true)
    }

    fun move(task: Task, day: LocalDate) = act {
        val before = tasks.detailsOf(task)
        val moved = tasks.move(task.id, day, now())
        tell(Did.MOVED, moved, undo = {
            if (task.behaviour == Behaviour.ONCE) {
                tasks.edit(task.id, before, now())
            } else {
                tasks.move(task.id, before.dueDate, now())
            }
            tell(Did.UNDONE, moved)
        })
    }

    fun reopen(task: Task) = act { tasks.reopen(task.id, now()) }

    fun undo(entry: Completion) = act { tell(Did.UNDONE, tasks.undo(entry.taskId, entry.id, now())) }

    fun hold(task: Task, reason: String, until: LocalDate?) = act { tasks.hold(task.id, reason, until, now()) }

    fun resume(task: Task) = act { tasks.resume(task.id, now()) }

    fun logProgress(task: Task, note: String, nextStep: String) = act {
        tell(Did.LOGGED, tasks.logProgress(task.id, note, nextStep, now()), undoLatest = true)
    }

    fun delete(id: UUID) = act { tasks.delete(id, now()) }

    /** Add a task, or change the one with this id. */
    fun save(form: TaskForm, id: UUID?) = act {
        val now = now()
        if (id == null) {
            tell(Did.ADDED, tasks.create(form.read(now, zone), now))
        } else {
            val current = tasks.find(id, now)?.let(tasks::detailsOf)
            tell(Did.SAVED, tasks.edit(id, form.read(now, zone, current), now))
        }
    }

    fun backup(): String = store.backup().toJson(now())

    /** Null if all went well, or what was wrong. Nothing changes if anything was. */
    fun restore(text: String): String? {
        try {
            store.restore(readBackup(text, zone))
        } catch (_: Exception) { // whatever is wrong with the file, the answer is the same
            return "That file isn't a copy saved by this app."
        }
        notice = null
        refresh()
        reminders.restart()
        return null
    }

    /** Do something and show the result. Gives back the problem, if there was one. */
    private fun act(action: () -> Unit): String? {
        notice = null
        return try {
            action()
            null
        } catch (problem: InvalidTask) {
            problem.message
        } finally {
            refresh()
            reminders.update()
        }
    }

    private fun tell(did: Did, task: Task, undoLatest: Boolean = false, undo: (() -> Unit)? = null) {
        refresh()
        val latest = if (undoLatest) tasks.history(task.id, limit = 1).firstOrNull() else null
        notice = Notice(
            text = describeNotice(did, overview.view(task)),
            undo = if (latest != null) ({ undo(latest) }) else undo?.let { { act(it) } },
            edit = task.takeIf { did == Did.ADDED || did == Did.SAVED },
        )
    }

    /** Was this a second tap, for a turn of the task that the first one already dealt with? */
    private fun alreadyMovedOn(shown: Task, now: Instant, timed: Boolean = false): Boolean {
        val task = tasks.find(shown.id, now) ?: return true
        val justDone = task.lastDoneAt != null && Duration.between(task.lastDoneAt, now) < Duration.ofSeconds(1)
        return task.due != shown.due || (justDone && !timed && task.lastDoneAt != shown.lastDoneAt)
    }
}
