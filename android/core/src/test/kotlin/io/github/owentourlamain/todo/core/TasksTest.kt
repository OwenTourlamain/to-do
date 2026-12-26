package io.github.owentourlamain.todo.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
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
        title = "Clean litter trays", repeatUnit = IntervalUnit.DAYS, repeatMode = RepeatMode.AFTER,
    )

    private fun titles(views: List<TaskView>) = views.map { it.task.title }
    private fun at(text: String) = Instant.parse("${text}:00Z")

    private val cats = TaskForm(
        title = "Feed cats", repeatUnit = IntervalUnit.DAYS, times = listOf(LocalTime.of(18, 0), LocalTime.of(8, 0)),
    )

    @Test
    fun `a one-off task closes, and can be put back`() {
        val task = add(TaskForm(title = "  Clean   oven "))
        assertEquals("Clean oven", task.title)
        assertEquals(listOf("Clean oven"), titles(Overview(tasks, NOW).everything.undated))
        tasks.complete(task.id, NOW)
        val after = Overview(tasks, NOW)
        assertEquals(1, after.everything.finished.size)
        assertEquals("Done" to "Today, 15:00", after.list.doneToday.single().first.let { it.what to it.at })
        tasks.undo(task.id, tasks.history(task.id).single().id, NOW)
        assertEquals(task.copy(updatedAt = NOW), tasks.find(task.id, NOW))
        assertTrue(tasks.history(task.id).isEmpty())
    }

    @Test
    fun `a weekly task moves on when it is done, skipped or moved`() {
        val task = add(weekly)
        assertEquals("Weekly on Tue", view(task).often)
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
        )
        val task = add(bills)
        assertEquals("Monthly on the 28th", view(task).under)
        assertEquals(Mark.DATE to 28, view(task).let { it.mark to it.markDay })
        assertFailsWith<InvalidTask> { tasks.move(task.id, today, NOW) }
        assertEquals("Thu 28 Jan 2027", view(tasks.complete(task.id, NOW)).due)
    }

    @Test
    fun `today is flagged first, then late, then ASAP`() {
        add(TaskForm(title = "Post", whenText = "today"))
        add(TaskForm(title = "Shoes", whenText = "22 dec 2026"))
        add(TaskForm(title = "Fridge", whenText = "20 dec 2026", repeatUnit = IntervalUnit.WEEKS, repeatMode = RepeatMode.AFTER))
        add(TaskForm(title = "Landlord", whenText = "asap"))
        add(TaskForm(title = "Card bill", whenText = "today", important = true))
        add(TaskForm(title = "Passport", important = true))
        add(TaskForm(title = "Vet", whenText = "today 2pm"))
        add(TaskForm(title = "Oven"))
        val list = Overview(tasks, NOW).list
        assertEquals(listOf("Card bill", "Passport", "Fridge", "Shoes", "Vet", "Landlord", "Post"), titles(list.today))
        assertEquals(listOf(null, null, "4 days late", "2 days late", "Late, 14:00", null, null), list.today.map { it.label })
        assertTrue(list.upcoming.isEmpty())
    }

    @Test
    fun `upcoming is the next 6 days, or what is shown early, without daily tasks`() {
        add(litter.copy(whenText = "tomorrow"))
        add(cats.copy(whenText = "tomorrow"))
        add(TaskForm(title = "Too far", whenText = "31 dec"))
        add(TaskForm(title = "Party", whenText = "10 jan", showDaysBefore = "20"))
        add(TaskForm(title = "Bins", whenText = "30 dec"))
        add(TaskForm(title = "Vet", whenText = "tomorrow 4pm"))
        val list = Overview(tasks, NOW).list
        assertTrue(list.today.isEmpty())
        assertEquals(
            listOf("Vet" to "Tomorrow, 16:00", "Bins" to "Wed", "Party" to "Sun 10 Jan 2027"),
            list.upcoming.map { it.task.title to it.label },
        )
        assertEquals(6, Overview(tasks, NOW).everything.due.size)
    }

    @Test
    fun `a task just done doesn't come straight back`() {
        val task = add(weekly.copy(whenText = "today"))
        tasks.complete(task.id, NOW)
        assertTrue(Overview(tasks, NOW).list.run { today.isEmpty() && upcoming.isEmpty() })
        assertEquals(listOf("Food shop"), titles(Overview(tasks, days(1)).list.upcoming))
    }

    @Test
    fun `a daily task done yesterday isn't late, and after that says when it was last done`() {
        val task = add(litter)
        tasks.complete(task.id, at("2026-12-21T13:00"))
        val yesterday = view(task, at("2026-12-22T16:00"))
        assertEquals(listOf(null, "Daily"), listOf(yesterday.label, yesterday.under))
        val late = view(task, at("2026-12-23T09:00"))
        assertEquals(listOf("Last done 2 days ago", "Daily"), listOf(late.label, late.under))
    }

    @Test
    fun `other repeats say when they were last done in grey`() {
        val fridge = add(TaskForm(title = "Fridge", repeatUnit = IntervalUnit.WEEKS, repeatMode = RepeatMode.AFTER))
        assertEquals("Weekly", view(fridge).under)
        tasks.complete(fridge.id, NOW)
        val late = view(fridge, days(11))
        assertEquals(listOf("4 days late", "Weekly - Last done 11 days ago"), listOf(late.label, late.under))
        val pills = add(TaskForm(title = "Pills", repeatUnit = IntervalUnit.HOURS, repeatCount = "6", repeatMode = RepeatMode.AFTER))
        tasks.complete(pills.id, NOW)
        val soon = view(pills, NOW + Duration.ofHours(2))
        assertEquals(listOf("21:00", "Every 6 hours - Last done 2 hours ago"), listOf(soon.label, soon.under))
        val over = view(pills, NOW + Duration.ofHours(7))
        assertEquals(listOf("Last done 7 hours ago", "Every 6 hours"), listOf(over.label, over.under))
    }

    @Test
    fun `several times a day counts up, and starts again the next day`() {
        val task = add(cats)
        fun words(now: Instant) = view(task, now).progress?.words
        assertEquals("Morning and evening", view(task).under)
        assertEquals("0 of 2 done", words(NOW))
        assertEquals(false, view(task).overdue)
        val once = tasks.complete(task.id, NOW)
        assertEquals("Done: Feed cats. Next: today, 18:00", describeNotice(Did.DONE, view(once)))
        assertEquals("1 of 2 done", words(NOW))
        assertEquals("0 of 2 done", words(days(1))) // the evening was missed
        tasks.complete(task.id, NOW)
        assertNull(words(NOW))
        assertTrue(Overview(tasks, NOW).list.run { today.isEmpty() && upcoming.isEmpty() && doneToday.size == 2 })
        tasks.undo(task.id, tasks.history(task.id).first().id, NOW)
        assertEquals("1 of 2 done", words(NOW))
        tasks.complete(task.id, days(3), doneAt = days(2))
        assertEquals("0 of 2 done", words(days(3))) // that was for the day before
    }

    @Test
    fun `several times on some days`() {
        val task = add(cats.copy(title = "Physio", repeatUnit = IntervalUnit.WEEKS, weekdays = setOf("TH", "SA")))
        assertEquals("Weekly on Thu, Sat, morning and evening", view(task).under)
        repeat(2) { tasks.complete(task.id, NOW) }
        assertEquals("Sat", view(task).label)
        assertEquals("Thu", view(task, days(3)).label) // nothing was done on Saturday
        val five = List(5) { LocalTime.of(8 + 2 * it, 0) }
        assertEquals("5 times a day", view(add(cats.copy(times = five))).under)
        assertEquals(LocalTime.of(8, 0), view(add(cats.copy(times = five.take(1)))).dueTime)
    }

    @Test
    fun `ASAP is never late, and goes when it gets a date`() {
        val task = add(TaskForm(title = "Landlord", whenText = " asap "))
        assertEquals(listOf(null, "ASAP"), view(task, days(30)).let { listOf(it.label, it.under) })
        assertEquals("Today", Overview(tasks, NOW).timeline.single().name)
        val moved = tasks.move(task.id, today.plusDays(1), NOW)
        assertEquals(false, moved.asap)
        assertEquals("Fri 25 Dec", view(moved).under)
        assertEquals("", TaskForm(whenText = "ASAP").repeating(IntervalUnit.DAYS).whenText)
    }

    @Test
    fun `undoing the last time a routine was done`() {
        val interval = Interval(5, IntervalUnit.DAYS)
        val (trigger, due) = routineAsRepeat(interval, NOW, days(-20), LONDON)
        val plants = add(litter).copy(trigger = trigger, due = due, lastDoneAt = NOW)
        store.save(plants)
        for (ago in listOf(-6L, 0L)) store.add(Completion(Ids.next(), plants.id, CompletionKind.DONE, days(ago)))
        assertEquals("Tue 29 Dec", view(plants).due)
        tasks.undo(plants.id, tasks.history(plants.id).first().id, NOW)
        assertEquals("1 day late", view(plants).label)
    }

    @Test
    fun `done earlier goes at the end of the history only`() {
        val task = add(litter)
        tasks.complete(task.id, NOW, doneAt = NOW - Duration.ofHours(3), note = "Late")
        assertEquals("Tomorrow", view(task).label)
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
        assertTrue(Overview(tasks, NOW).everything.undated.isEmpty())
    }

    @Test
    fun `on hold until its day comes`() {
        val task = add(TaskForm(title = "Put up shelf"))
        tasks.hold(task.id, "brackets", today.plusDays(2), NOW)
        assertEquals("Waiting: brackets, until Sat 26 Dec", view(task).waiting)
        assertEquals(1, Overview(tasks, NOW).everything.onHold.size)
        assertEquals(listOf("Put up shelf"), titles(Overview(tasks, days(2)).list.today))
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
            listOf("Clean litter trays" to null, "Wrap present" to null, "Ring vet" to "17:00"),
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
            TaskForm(title = "Landlord", whenText = "ASAP"), cats,
            TaskForm(title = "Pills", whenText = "tomorrow", customRule = "FREQ=DAILY;BYHOUR=8,21"),
        )
        val later = NOW + Duration.ofHours(1)
        for (form in forms) {
            val task = add(form)
            val details = tasks.detailsOf(task)
            assertEquals(task, tasks.edit(task.id, TaskForm.of(details).read(NOW, LONDON, details), later), form.title)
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
            litter.copy(whenText = "asap") to "A task that repeats can't be ASAP. Choose a date, or leave it empty.",
            cats.copy(times = List(24) { LocalTime.of(it, 0) }) to
                "Choose up to 23 times a day. For more, repeat it every hour.",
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
