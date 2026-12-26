package io.github.owentourlamain.todo.core

import java.time.Instant
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** It is Thursday 24 December, 15:00, and mornings are at 09:00. */
class RemindersTest {
    private val store = MemoryStore()
    private val tasks = Tasks(store, LONDON)
    private val morning = LocalTime.of(9, 0)

    private fun at(text: String) = Instant.parse("${text}:00Z")
    private fun add(form: TaskForm) = tasks.create(form.read(NOW, LONDON), NOW)
    private fun plan(checked: Instant = NOW) = ReminderPlan(store.tasks(), checked, morning, LONDON)
    private fun next(task: Task, after: Instant = NOW) = nextNudge(tasks.asLeft().first { it.id == task.id }, after, morning, LONDON)
    private fun words(task: Task, now: Instant) = describeReminder(Overview(tasks, now).view(tasks.find(task.id, now)!!))

    @Test
    fun `a task with a time nudges once, then`() {
        val task = add(TaskForm(title = "Vet", whenText = "tomorrow 4pm"))
        assertEquals(at("2026-12-25T16:00"), next(task))
        assertNull(next(task, at("2026-12-25T16:00")))
        assertEquals("Due at 16:00", words(task, at("2026-12-25T16:01")))
        assertEquals("1 day late", words(task, at("2026-12-26T09:00")))
    }

    @Test
    fun `several times a day nudges at each, until the day is done`() {
        val task = add(TaskForm(title = "Cats", repeatUnit = IntervalUnit.DAYS, times = listOf(LocalTime.of(8, 0), LocalTime.of(18, 0))))
        assertEquals(at("2026-12-24T18:00"), next(task))
        assertEquals("0 of 2 done", words(task, at("2026-12-24T18:00")))
        assertEquals(at("2026-12-25T08:00"), next(task, at("2026-12-24T18:00")))
        assertEquals(at("2027-02-01T18:00"), next(task, at("2027-02-01T08:00")))
        repeat(2) { tasks.complete(task.id, NOW) }
        assertEquals(at("2026-12-25T08:00"), next(task))
    }

    @Test
    fun `a task counted in hours doesn't nudge in the night`() {
        val task = add(TaskForm(title = "Pills", repeatUnit = IntervalUnit.HOURS, repeatCount = "6", repeatMode = RepeatMode.AFTER))
        tasks.complete(task.id, at("2026-12-25T10:00"))
        assertEquals(at("2026-12-25T16:00"), next(task))
        tasks.complete(task.id, at("2026-12-25T21:00"))
        assertEquals(at("2026-12-26T09:00"), next(task))
    }

    @Test
    fun `whole days, undated tasks and those on hold have no nudge`() {
        assertNull(next(add(TaskForm(title = "Bins", whenText = "sat"))))
        assertNull(next(add(TaskForm(title = "Oven", important = true))))
        assertNull(next(add(TaskForm(title = "Landlord", whenText = "asap"))))
        val held = add(TaskForm(title = "Shelf", whenText = "tomorrow 4pm"))
        tasks.hold(held.id, null, null, NOW)
        assertNull(next(held))
    }

    @Test
    fun `today's list comes each morning, by the clocks, and late if the phone was off`() {
        assertEquals(at("2026-12-25T09:00"), plan().next())
        assertEquals(false, plan().daily(at("2026-12-25T08:59")))
        assertEquals(true, plan().daily(at("2026-12-25T18:00")))
        assertEquals(at("2026-12-26T09:00"), plan(checked = at("2026-12-25T18:00")).next())
        assertEquals(at("2027-07-01T08:00"), plan(checked = at("2027-06-30T18:00")).next())
    }

    @Test
    fun `each nudge comes once, and either kind can be off`() {
        val vet = add(TaskForm(title = "Vet", whenText = "today 4pm"))
        val evening = at("2026-12-24T16:00")
        assertEquals(evening, plan().next())
        assertEquals(listOf(vet.id), plan().nudges(at("2026-12-24T18:00")).map { it.id })
        assertEquals(emptyList(), plan(checked = evening).nudges(at("2026-12-26T18:00")))
        assertEquals(at("2026-12-25T09:00"), ReminderPlan(store.tasks(), NOW, morning, LONDON, nudges = false).next())
        assertNull(ReminderPlan(store.tasks(), evening, morning, LONDON, daily = false).next())
    }

    @Test
    fun `adding something for earlier today stays quiet`() {
        add(TaskForm(title = "Today", whenText = "today 9am"))
        assertEquals(emptyList(), plan(checked = at("2026-12-20T00:00")).nudges(NOW))
    }
}
