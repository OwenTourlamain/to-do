package io.github.owentourlamain.todo.core

import java.time.Instant
import java.time.LocalDate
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
    private fun next(task: Task, after: Instant = NOW) = nextReminder(tasks.asLeft().first { it.id == task.id }, after, morning, LONDON)
    private fun words(task: Task, now: Instant) = describeReminder(Overview(tasks, now).view(tasks.find(task.id, now)!!))

    private val routine = TaskForm(title = "Litter", repeatUnit = IntervalUnit.DAYS, repeatMode = RepeatMode.ROUTINE)

    @Test
    fun `a task with a time notifies once, then`() {
        val task = add(TaskForm(title = "Vet", whenText = "tomorrow 4pm"))
        assertEquals(at("2026-12-25T16:00"), next(task))
        assertNull(next(task, at("2026-12-25T16:00")))
        assertEquals("Due at 16:00", words(task, at("2026-12-25T16:00")))
        assertEquals("Due at 16:00", words(task, at("2026-12-25T16:01")))
        assertEquals("1 day late", words(task, at("2026-12-26T09:00")))
    }

    @Test
    fun `a whole day notifies that morning`() {
        val task = add(TaskForm(title = "Bins", whenText = "sat"))
        assertEquals(at("2026-12-26T09:00"), next(task))
        assertEquals("Due today", words(task, at("2026-12-26T09:00")))
        assertNull(next(task, at("2026-12-26T09:00")))
    }

    @Test
    fun `an important task goes on each morning while it is late`() {
        val task = add(TaskForm(title = "Pay bills", whenText = "28 dec 5pm", important = true))
        assertEquals(at("2026-12-28T17:00"), next(task))
        assertEquals(at("2026-12-29T09:00"), next(task, at("2026-12-28T17:00")))
        assertEquals(at("2026-12-30T09:00"), next(task, at("2026-12-29T09:00")))
        tasks.complete(task.id, at("2026-12-29T10:00"))
        assertNull(next(task))
    }

    @Test
    fun `a routine notifies on the day it comes round, and each morning until it is done`() {
        val task = add(routine)
        assertEquals(at("2026-12-25T09:00"), next(task))
        assertEquals("Not done yet", words(task, at("2026-12-25T09:00")))
        tasks.complete(task.id, at("2026-12-25T13:00"))
        assertEquals(at("2026-12-26T09:00"), next(task, at("2026-12-25T13:00")))
        assertEquals(at("2026-12-27T09:00"), next(task, at("2026-12-26T09:00")))
        assertEquals("Last done yesterday", words(task, at("2026-12-26T09:00")))
    }

    @Test
    fun `a routine counted in hours doesn't notify in the night`() {
        val task = add(routine.copy(repeatUnit = IntervalUnit.HOURS, repeatCount = "6"))
        tasks.complete(task.id, at("2026-12-25T10:00"))
        assertEquals(at("2026-12-25T16:00"), next(task))
        tasks.complete(task.id, at("2026-12-25T21:00"))
        assertEquals(at("2026-12-26T09:00"), next(task))
    }

    @Test
    fun `only what has a day notifies`() {
        assertNull(next(add(TaskForm(title = "Oven", important = true))))
        assertNull(next(add(TaskForm(project = true, title = "App"))))
        val held = add(TaskForm(title = "Shelf", whenText = "tomorrow"))
        tasks.hold(held.id, null, null, NOW)
        assertNull(next(held))
        tasks.hold(held.id, null, LocalDate.of(2026, 12, 27), NOW)
        assertEquals(at("2026-12-27T09:00"), next(held))
    }

    @Test
    fun `mornings follow the clocks`() {
        val task = add(TaskForm(title = "Summer", whenText = "1 jul 2027"))
        assertEquals(at("2027-07-01T08:00"), next(task))
    }

    @Test
    fun `each reminder comes once, and late if the phone was off`() {
        val vet = add(TaskForm(title = "Vet", whenText = "tomorrow 4pm"))
        val bins = add(TaskForm(title = "Bins", whenText = "tomorrow"))
        assertEquals(at("2026-12-25T09:00"), plan().next())
        assertEquals(emptyList(), plan().ready(at("2026-12-25T08:59")))
        assertEquals(listOf(bins.id, vet.id), plan().ready(at("2026-12-25T18:00")).map { it.task.id })
        assertEquals(emptyList(), plan(checked = at("2026-12-25T18:00")).ready(at("2026-12-26T18:00")))
        assertNull(plan(checked = at("2026-12-25T18:00")).next())
    }

    @Test
    fun `adding something for earlier today stays quiet`() {
        add(TaskForm(title = "Today", whenText = "today"))
        assertEquals(emptyList(), plan(checked = at("2026-12-20T00:00")).ready(NOW))
    }
}
