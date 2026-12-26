package io.github.owentourlamain.todo.core

import java.io.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

const val UNCLEAR_DATE = "Enter a due date like \"tomorrow 4pm\", \"Fri\" or \"28 Dec\"."
const val ASAP = "ASAP"

enum class RepeatMode { SCHEDULE, AFTER }

/**
 * What is typed and picked on the form for a task or a project, before it is understood.
 *
 * Serializable so that Android can keep a half-filled form.
 */
data class TaskForm(
    val project: Boolean = false,
    val title: String = "",
    val notes: String = "",
    val whenText: String = "",
    val repeatUnit: IntervalUnit? = null,
    val repeatCount: String = "1",
    val repeatMode: RepeatMode = RepeatMode.SCHEDULE,
    val weekdays: Set<String> = emptySet(),
    val sameWeekday: Boolean = false,
    val times: List<LocalTime> = emptyList(), // several times a day, on set days
    val customRule: String? = null, // a schedule that the form can't show, kept as it is
    val important: Boolean = false,
    val fixedDate: Boolean = false,
    val showDaysBefore: String = "",
    val nextStep: String = "",
) : Serializable {
    val repeats get() = repeatUnit != null || customRule != null

    /** ASAP goes where the date would, as a task has one or the other. */
    val asap get() = behaviour == Behaviour.ONCE && whenText.trim().equals(ASAP, ignoreCase = true)

    /** Can it have several times a day? */
    val severalTimes get() = repeatUnit != null && repeatMode == RepeatMode.SCHEDULE

    /** The kind of task follows from how it repeats, except for projects. */
    val behaviour get() = when {
        project -> Behaviour.SOMEDAY
        !repeats -> Behaviour.ONCE
        else -> Behaviour.RECURRING
    }

    /** Pick how often it repeats. A fixed schedule can't count in hours, and nothing ASAP repeats. */
    fun repeating(unit: IntervalUnit?): TaskForm {
        val mode = if (unit == IntervalUnit.HOURS && repeatMode == RepeatMode.SCHEDULE) RepeatMode.AFTER else repeatMode
        return copy(repeatUnit = unit, repeatMode = mode, customRule = null, whenText = if (asap && unit != null) "" else whenText)
    }

    /**
     * The task it describes. Fields that its kind doesn't use are hidden, so they are ignored.
     *
     * `current` is what the form was filled in from, when editing.
     */
    fun read(now: Instant, zone: ZoneId, current: TaskDetails? = null): TaskDetails {
        val dated = behaviour.dated
        if (dated && !asap && whenText.trim().equals(ASAP, ignoreCase = true)) {
            throw InvalidTask("A task that repeats can't be ASAP. Choose a date, or leave it empty.")
        }
        val typed = if (!dated || asap || whenText.isBlank()) {
            null
        } else {
            readTypedDate(whenText, now.atZone(zone)) ?: throw InvalidTask(UNCLEAR_DATE)
        }
        val recurring = behaviour == Behaviour.RECURRING
        val after = recurring && customRule == null && repeatMode == RepeatMode.AFTER
        return TaskDetails(
            title = title,
            notes = notes,
            behaviour = behaviour,
            dueDate = typed?.day,
            dueTime = typed?.time.takeIf { !severalTimes || times.isEmpty() },
            dueTimes = if (severalTimes) times else emptyList(),
            repeatAfter = if (after) interval() else null,
            repeatRule = if (recurring && !after) rule(typed?.day, now.dayIn(zone), current) else null,
            showDaysBefore = if (dated) days() else null,
            nextStep = if (project) nextStep else null,
            important = important && !project,
            asap = asap,
            fixedDate = fixedDate && dated,
        )
    }

    private fun interval(): Interval {
        val count = repeatCount.trim().toIntOrNull()?.takeIf { it in 1..999 }
            ?: throw InvalidTask("Choose how often: a whole number from 1 to 999.")
        return Interval(count, repeatUnit!!)
    }

    private fun days(): Int? {
        if (showDaysBefore.isBlank()) return null
        return showDaysBefore.trim().toIntOrNull()
            ?: throw InvalidTask("Enter how many days before it's due as a number.")
    }

    private fun rule(date: LocalDate?, today: LocalDate, current: TaskDetails?): String {
        if (customRule != null) return customRule
        val every = interval()
        if (date == null && every.unit in setOf(IntervalUnit.MONTHS, IntervalUnit.YEARS)) {
            throw InvalidTask("Choose the first date, so it repeats on the right day.")
        }
        // A rule for the 31st shows its next date, which may be the 30th, so making the rule
        // again from an untouched form could change it.
        if (current?.repeatRule != null && date == current.dueDate) {
            val shown = of(current)
            if (listOf(repeatMode, repeatCount, repeatUnit, sameWeekday, weekdays) ==
                listOf(shown.repeatMode, shown.repeatCount, shown.repeatUnit, shown.sameWeekday, shown.weekdays)
            ) {
                return current.repeatRule
            }
        }
        return buildRule(RuleFields(every, weekdays, sameWeekday), date ?: today)
    }

    companion object {
        private const val serialVersionUID = 1L

        fun of(details: TaskDetails): TaskForm {
            val form = TaskForm(
                project = details.behaviour == Behaviour.SOMEDAY,
                title = details.title,
                notes = details.notes.orEmpty(),
                whenText = if (details.asap) ASAP else details.dueDate?.let { writeTypedDate(it, details.dueTime) }.orEmpty(),
                important = details.important,
                fixedDate = details.fixedDate,
                showDaysBefore = details.showDaysBefore?.toString().orEmpty(),
                nextStep = details.nextStep.orEmpty(),
            )
            val interval = details.repeatAfter
            if (interval != null) {
                return form.copy(
                    repeatMode = RepeatMode.AFTER,
                    repeatCount = "${interval.count}",
                    repeatUnit = interval.unit,
                )
            }
            val rule = details.repeatRule ?: return form
            val fields = readRule(rule) ?: return form.copy(customRule = rule)
            return form.copy(
                repeatCount = "${fields.every.count}",
                repeatUnit = fields.every.unit,
                weekdays = LinkedHashSet(fields.weekdays), // a serializable kind of set
                sameWeekday = fields.sameWeekday,
                times = details.dueTimes,
            )
        }
    }
}
