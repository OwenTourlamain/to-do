package io.github.owentourlamain.todo.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** What happens when a task is completed. `code` is the stored form, the same as on the server. */
enum class Behaviour(val code: String) {
    ONCE("once"),
    RECURRING("recurring"),
    SOMEDAY("someday"),
    ;

    /** Can it have a due date? */
    val dated get() = this == ONCE || this == RECURRING
}

enum class TaskStatus(val code: String) { ACTIVE("active"), WAITING("waiting"), DONE("done"), ARCHIVED("archived") }

enum class CompletionKind(val code: String) { DONE("done"), SKIPPED("skipped"), MISSED("missed"), PROGRESS("progress") }

/** When something is due: a moment, or a whole day (`at` is then that day's local midnight). */
data class Due(val at: Instant, val allDay: Boolean)

/** What a waiting task waits for. When `until` passes, it goes back to being active. */
data class Waiting(val reason: String? = null, val until: Instant? = null)

/** What makes a task due. Dates and times are local to `zone`. */
sealed interface Trigger {
    val zone: ZoneId

    data class At(val date: LocalDate, val time: LocalTime?, override val zone: ZoneId) : Trigger

    /** Counted from the last time it was done or skipped. */
    data class AfterCompletion(val interval: Interval, val time: LocalTime?, override val zone: ZoneId) : Trigger

    /**
     * `rule` is an iCalendar RRULE, counted from `start`.
     *
     * `times` is for a task that is done several times on each of its days. They are in order, and
     * `rule` then has no time of its own.
     */
    data class Schedule(
        val rule: String,
        val start: LocalDate,
        override val zone: ZoneId,
        val times: List<LocalTime> = emptyList(),
    ) : Trigger
}

data class Task(
    val id: UUID,
    val title: String,
    val notes: String? = null,
    val behaviour: Behaviour,
    val status: TaskStatus = TaskStatus.ACTIVE,
    val createdAt: Instant,
    val updatedAt: Instant,
    val trigger: Trigger? = null,
    val due: Due? = null,
    val lastDoneAt: Instant? = null,
    val showDaysBefore: Int? = null, // bring it to attention this long before it is due
    val important: Boolean = false,
    val asap: Boolean = false, // to do now, but with no date that it could be late for
    val fixedDate: Boolean = false, // its date can't be moved, as with a bill or a bin day
    val nextStep: String? = null, // what to do next on a project
    val waiting: Waiting? = null, // set while the status is waiting
) {
    /** When it is done on each of its days, if that is several times. */
    val times get() = (trigger as? Trigger.Schedule)?.times.orEmpty()
}

data class Completion(
    val id: UUID,
    val taskId: UUID,
    val kind: CompletionKind,
    val at: Instant,
    val note: String? = null,
    val due: Due? = null, // the due time this was for
)
