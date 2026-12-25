package io.github.owentourlamain.todo.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TasksTest {
    private val store = MemoryStore()
    private val tasks = Tasks(store, LONDON)
    private val today = LocalDate.of(2026, 12, 24)

    private fun add(form: TaskForm, now: Instant = NOW) = tasks.create(form.read(now, LONDON), now)
    private fun view(task: Task, now: Instant = NOW) = Overview(tasks, now).view(tasks.find(task.id, now)!!)
    private fun days(count: Long) = NOW + Duration.ofDays(count)

    private val weekly = TaskForm(title = "Food shop", whenText = "tue", repeatUnit = IntervalUnit.WEEKS)
    private val litter = TaskForm(
        title = "Clean litter trays", repeatUnit = IntervalUnit.DAYS, repeatMode = RepeatMode.ROUTINE,
    )

    @Test
    fun `a one-off task closes, and can be put back`() {
        val task = add(TaskForm(title = "  Clean   oven "))
        assertEquals("Clean oven", task.title)
        assertEquals(listOf("Clean oven"), Overview(tasks, NOW).list.undated.map { it.task.title })
        tasks.complete(task.id, NOW)
        val after = Overview(tasks, NOW).list
        assertEquals(1, after.finished.size)
        assertEquals("Done" to "Today, 15:00", after.doneToday.single().first.let { it.what to it.at })
        tasks.undo(task.id, tasks.history(task.id).single().id, NOW)
        assertEquals(task.copy(updatedAt = NOW), tasks.find(task.id, NOW))
        assertTrue(tasks.history(task.id).isEmpty())
    }

    @Test
    fun `a weekly task moves on when it is done, skipped or moved`() {
        val task = add(weekly)
        assertEquals("Every week on Tue", view(task).often)
        assertEquals("Tue 29 Dec", view(task).due)
        assertEquals("Tue 5 Jan 2027", view(task).skipTo)
        assertEquals("5 days late", view(task, days(10)).label)

        tasks.move(task.id, today.plusDays(1), NOW)
        assertEquals("Tomorrow", view(task).due)
        val done = tasks.complete(task.id, NOW)
        assertEquals("Done: Food shop. Next: Tue 29 Dec", describeNotice(Did.DONE, view(done)))
        tasks.skip(task.id, NOW)
        assertEquals("Tue 5 Jan 2027", view(task).due)
        tasks.undo(task.id, tasks.history(task.id).first().id, NOW)
        assertEquals("Tue 29 Dec", view(task).due)
    }

    @Test
    fun `pay bills on the 28th, and it can't be moved`() {
        val bills = TaskForm(
            title = "Pay bills", whenText = "28th", repeatUnit = IntervalUnit.MONTHS, important = true, fixedDate = true,
            showDaysBefore = "5",
        )
        val task = add(bills)
        assertEquals("Every month on the 28th", view(task).often)
        assertEquals(listOf(task.id), Overview(tasks, NOW).list.important.map { it.task.id })
        assertFailsWith<InvalidTask> { tasks.move(task.id, today, NOW) }
        assertEquals("Thu 28 Jan 2027", view(tasks.complete(task.id, NOW)).due)
    }

    @Test
    fun `a routine goes by the calendar day`() {
        val task = add(litter)
        assertEquals("Not done yet", view(task).label)
        tasks.complete(task.id, Instant.parse("2026-12-21T13:00:00Z"))
        val monday = Instant.parse("2026-12-21T23:00:00Z")
        assertEquals(1, Overview(tasks, monday).list.freshRoutines.size)
        val tuesday = Instant.parse("2026-12-22T16:00:00Z")
        assertEquals("Yesterday", view(task, tuesday).label)
        assertEquals(1, Overview(tasks, tuesday).list.staleRoutines.size)
    }

    @Test
    fun `done earlier goes at the end of the history only`() {
        val task = add(litter)
        tasks.complete(task.id, NOW, doneAt = NOW - Duration.ofHours(3), note = "Late")
        assertEquals("3 hours ago", view(task).label)
        assertFailsWith<InvalidTask> { tasks.complete(task.id, NOW, doneAt = NOW - Duration.ofHours(4)) }
        assertFailsWith<InvalidTask> { tasks.complete(task.id, NOW, doneAt = NOW + Duration.ofHours(1)) }
        assertEquals(1, tasks.history(task.id).size)
    }

    @Test
    fun `a project keeps a log and a next step`() {
        val project = add(TaskForm(project = true, title = "To-do app", nextStep = "Try it"))
        val newer = add(TaskForm(project = true, title = "Shelves"), days(1))
        tasks.logProgress(project.id, "Tried it", "Fix it", days(2))
        val open = Overview(tasks, days(2)).projects.open
        assertEquals(listOf(project.id, newer.id), open.map { it.task.id })
        assertEquals("Fix it", open.first().task.nextStep)
        assertFailsWith<InvalidTask> { tasks.logProgress(project.id, " ", null, days(2)) }
        assertTrue(Overview(tasks, NOW).list.undated.isEmpty())
    }

    @Test
    fun `on hold until its day comes`() {
        val task = add(TaskForm(title = "Put up shelf"))
        tasks.hold(task.id, "brackets", today.plusDays(2), NOW)
        assertEquals("Waiting: brackets, until Sat 26 Dec", view(task).waiting)
        assertEquals(1, Overview(tasks, NOW).list.onHold.size)
        assertEquals(1, Overview(tasks, days(2)).list.undated.size)
        assertFailsWith<InvalidTask> { tasks.hold(task.id, null, today, NOW) }
    }

    @Test
    fun `the timeline`() {
        add(litter)
        add(weekly)
        add(TaskForm(title = "Ring vet", whenText = "today 5pm"))
        add(TaskForm(title = "Wrap present", whenText = "today"))
        add(TaskForm(title = "No date"))
        val late = add(TaskForm(title = "Return shoes", whenText = "22 dec 2026"))
        val stops = Overview(tasks, NOW).timeline
        assertEquals(listOf("Late", "Today", "Tue 29 Dec"), stops.map { it.name })
        assertEquals(late.id, stops[0].views.single().task.id)
        assertEquals(
            listOf("Wrap present" to null, "Clean litter trays" to "Not done yet", "Ring vet" to "17:00"),
            stops[1].views.map { it.task.title to it.label },
        )
    }

    @Test
    fun `opening and saving a form changes nothing`() {
        val month = IntervalUnit.MONTHS
        val forms = listOf(
            weekly, litter, TaskForm(title = "Plain"), TaskForm(project = true, title = "Project", nextStep = "Go"),
            weekly.copy(weekdays = setOf("MO", "FR"), repeatCount = "2", whenText = "mon 9am"),
            TaskForm(title = "Month end", whenText = "31 jan", repeatUnit = month),
            TaskForm(title = "Second Tuesday", whenText = "12 jan", repeatUnit = month, sameWeekday = true),
            TaskForm(title = "MOT", whenText = "15 jan", repeatUnit = IntervalUnit.YEARS),
            TaskForm(title = "Beds", whenText = "sat", repeatUnit = IntervalUnit.WEEKS, repeatMode = RepeatMode.AFTER),
            TaskForm(title = "Pills", whenText = "tomorrow", customRule = "FREQ=DAILY;BYHOUR=8,21"),
        )
        for (form in forms) {
            val task = add(form)
            val details = tasks.detailsOf(task)
            assertEquals(task, tasks.edit(task.id, TaskForm.of(details).read(NOW, LONDON, details), days(1)), form.title)
        }
    }

    @Test
    fun `the 31st survives a short month`() {
        val task = add(TaskForm(title = "Month end", whenText = "31 jan", repeatUnit = IntervalUnit.MONTHS))
        tasks.complete(task.id, Instant.parse("2027-01-31T12:00:00Z"))
        val february = Instant.parse("2027-02-20T12:00:00Z")
        val details = tasks.detailsOf(tasks.find(task.id, february)!!)
        assertEquals(LocalDate.of(2027, 2, 28), details.dueDate)
        tasks.edit(task.id, TaskForm.of(details).copy(title = "Close the month").read(february, LONDON, details), february)
        tasks.complete(task.id, Instant.parse("2027-02-28T12:00:00Z"))
        assertEquals("Wed 31 Mar", view(task, february).due)
    }

    @Test
    fun `problems are explained and nothing is saved`() {
        val problems = mapOf(
            TaskForm(title = " ") to "Enter a title.",
            TaskForm(title = "A", whenText = "soon") to UNCLEAR_DATE,
            TaskForm(title = "A", repeatUnit = IntervalUnit.MONTHS) to
                "Choose the first date, so it repeats on the right day.",
            litter.copy(repeatCount = "0") to "Choose how often: a whole number from 1 to 999.",
            TaskForm(title = "A", fixedDate = true) to "Choose a due date to fix.",
            TaskForm(title = "A", whenText = "fri", showDaysBefore = "400") to "Show it from 1 to 365 days before it's due.",
        )
        for ((form, message) in problems) {
            assertEquals(message, assertFailsWith<InvalidTask> { add(form) }.message)
        }
        assertTrue(store.tasks().isEmpty())
    }

    @Test
    fun `hours can't be a fixed schedule`() {
        assertEquals(RepeatMode.AFTER, TaskForm().repeating(IntervalUnit.HOURS).repeatMode)
        assertNull(TaskForm(customRule = "FREQ=DAILY;BYHOUR=8,21").repeating(null).customRule)
    }

    @Test
    fun `how long ago`() {
        fun ago(then: String, inHours: Boolean = false) = describeElapsed(Instant.parse(then), NOW, LONDON, inHours)
        assertEquals("Just now", ago("2026-12-24T14:59:30Z"))
        assertEquals("1 minute ago", ago("2026-12-24T14:59:00Z"))
        assertEquals("Yesterday", ago("2026-12-23T23:30:00Z"))
        assertEquals("16 hours ago", ago("2026-12-23T23:00:00Z", inHours = true))
        assertEquals("2 days 3 hours ago", ago("2026-12-22T12:00:00Z", inHours = true))
        assertEquals("12 days ago", ago("2026-12-12T12:00:00Z"))
    }

    @Test
    fun `ids sort by when they were made`() {
        val ids = List(10_000) { Ids.next() }
        assertEquals(ids, ids.sortedBy { it.toString() })
        assertTrue(ids.all { it.version() == 7 && it.variant() == 2 } && ids.toSet().size == ids.size)
    }
}
