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
    private fun plan(checked: Instant = NOW, list: ListTimes? = ListTimes(morning)) =
        ReminderPlan(store.tasks(), checked, morning, LONDON, list = list)
    private fun nudges(task: Task, after: Instant = NOW, count: Int = 9) =
        nudgesOf(tasks.asLeft().first { it.id == task.id }, after, morning, LONDON).take(count).map { it.at to it.kind }.toList()
    private fun soon(text: String) = at(text) to NudgeKind.SOON
    private fun due(text: String) = at(text) to NudgeKind.DUE
    private fun again(text: String) = at(text) to NudgeKind.AGAIN
    private fun words(task: Task, now: Instant, kind: NudgeKind = NudgeKind.AGAIN) =
        describeReminder(Overview(tasks, now).view(tasks.find(task.id, now)!!), kind)

    @Test
    fun `a one-off with a time nudges before, then, and after`() {
        val task = add(TaskForm(title = "Vet", whenText = "tomorrow 4pm"))
        assertEquals(listOf(soon("2026-12-25T15:00"), due("2026-12-25T16:00"), again("2026-12-25T17:00")), nudges(task))
        assertEquals("Due at 16:00", words(task, at("2026-12-25T15:00"), NudgeKind.SOON))
        assertEquals("Due at 16:00", words(task, at("2026-12-25T16:01"), NudgeKind.DUE))
        assertEquals("Late, 16:00", words(task, at("2026-12-25T17:00")))
        assertEquals("1 day late", words(task, at("2026-12-26T09:00")))
    }

    @Test
    fun `an important one keeps on, but not late at night`() {
        val task = add(TaskForm(title = "Vet", whenText = "tomorrow 6:30pm", important = true))
        assertEquals(
            listOf(due("2026-12-25T18:30"), again("2026-12-25T19:30"), again("2026-12-25T20:30"), again("2026-12-26T18:00"), again("2026-12-27T18:00")),
            nudges(task, after = at("2026-12-25T18:00"), count = 5),
        )
    }

    @Test
    fun `important tasks without a time nudge each evening from their day`() {
        val bill = add(TaskForm(title = "Bill", whenText = "sat", important = true))
        assertEquals(listOf(again("2026-12-26T18:00"), again("2026-12-27T18:00")), nudges(bill, count = 2))
        val call = add(TaskForm(title = "Landlord", whenText = "asap", important = true))
        assertEquals(listOf(again("2026-12-24T18:00"), again("2026-12-25T18:00")), nudges(call, count = 2))
    }

    @Test
    fun `several times a day nudges at each, until the day is done`() {
        val times = listOf(LocalTime.of(8, 0), LocalTime.of(8, 30), LocalTime.of(18, 0))
        val task = add(TaskForm(title = "Cats", repeatUnit = IntervalUnit.DAYS, times = times))
        assertEquals("0 of 3 done", words(task, at("2026-12-24T18:00")))
        val day = listOf(due("2026-12-25T08:00"), due("2026-12-25T08:30"), again("2026-12-25T09:30"), due("2026-12-25T18:00"))
        assertEquals(listOf(due("2026-12-24T18:00"), again("2026-12-24T19:00")) + day, nudges(task, count = 6))
        assertEquals(due("2027-02-01T18:00"), nudges(task, after = at("2027-02-01T10:00")).first())
        repeat(3) { tasks.complete(task.id, NOW) }
        assertEquals(day, nudges(task, count = 4))
    }

    @Test
    fun `a task counted in hours doesn't nudge in the night`() {
        val task = add(TaskForm(title = "Pills", repeatUnit = IntervalUnit.HOURS, repeatCount = "6", repeatMode = RepeatMode.AFTER))
        tasks.complete(task.id, at("2026-12-25T10:00"))
        assertEquals(listOf(due("2026-12-25T16:00"), again("2026-12-25T17:00")), nudges(task))
        tasks.complete(task.id, at("2026-12-25T21:00"))
        assertEquals(listOf(due("2026-12-26T09:00"), again("2026-12-26T10:00")), nudges(task))
    }

    @Test
    fun `whole days, undated tasks and those on hold have no nudge`() {
        assertEquals(emptyList(), nudges(add(TaskForm(title = "Bins", whenText = "sat"))))
        assertEquals(emptyList(), nudges(add(TaskForm(title = "Oven", important = true))))
        assertEquals(emptyList(), nudges(add(TaskForm(title = "Landlord", whenText = "asap"))))
        val held = add(TaskForm(title = "Shelf", whenText = "tomorrow 4pm"))
        tasks.hold(held.id, null, null, NOW)
        assertEquals(emptyList(), nudges(held))
    }

    @Test
    fun `the list shows from the morning until midnight, by the clocks`() {
        val list = ListTimes(morning)
        assertEquals(false, list.showing(at("2026-12-25T08:59"), LONDON))
        assertEquals(at("2026-12-25T09:00"), list.next(at("2026-12-25T08:59"), LONDON))
        assertEquals(true, list.showing(at("2026-12-25T09:00"), LONDON))
        assertEquals(at("2026-12-26T00:00"), list.next(at("2026-12-25T09:00"), LONDON))
        assertEquals(false, list.showing(at("2026-12-26T00:00"), LONDON))
        assertEquals(at("2027-07-01T08:00"), list.next(at("2027-07-01T01:00"), LONDON))
    }

    @Test
    fun `a list that is swiped away comes back, or sooner if asked`() {
        val swiped = at("2026-12-25T12:00")
        val away = ListTimes(morning, swiped)
        assertEquals(false, away.showing(at("2026-12-25T12:04"), LONDON))
        assertEquals(at("2026-12-25T12:05"), away.next(at("2026-12-25T12:04"), LONDON))
        assertEquals(true, away.showing(at("2026-12-25T12:05"), LONDON))
        assertEquals(true, ListTimes(morning, swiped, asked = at("2026-12-25T12:01")).showing(at("2026-12-25T12:02"), LONDON))
        assertEquals(false, ListTimes(morning, swiped, asked = at("2026-12-25T11:00")).showing(at("2026-12-25T12:02"), LONDON))
        // Just before midnight, it stays away until the morning.
        assertEquals(at("2026-12-26T00:00"), ListTimes(morning, at("2026-12-25T23:58")).next(at("2026-12-25T23:59"), LONDON))
        // Asked for before the morning, it comes for that day.
        val early = ListTimes(morning, asked = at("2026-12-25T07:00"))
        assertEquals(true, early.showing(at("2026-12-25T07:00"), LONDON))
        assertEquals(false, early.showing(at("2026-12-26T07:00"), LONDON))
    }

    @Test
    fun `the morning is news once`() {
        assertEquals(false, plan().morningCame(at("2026-12-25T08:59")))
        assertEquals(true, plan().morningCame(at("2026-12-25T10:00")))
        assertEquals(false, plan(checked = at("2026-12-25T09:00")).morningCame(at("2026-12-25T10:00")))
    }

    @Test
    fun `each nudge comes once, and either kind can be off`() {
        val vet = add(TaskForm(title = "Vet", whenText = "today 5pm"))
        val five = at("2026-12-24T17:00")
        assertEquals(at("2026-12-24T16:00"), plan().next(NOW))
        // With the phone off for both, only the later one comes.
        assertEquals(listOf(vet.id to NudgeKind.DUE), plan().nudges(five).map { (task, nudge) -> task.id to nudge.kind })
        assertEquals(emptyList(), plan(checked = five).nudges(five))
        assertEquals(at("2026-12-25T00:00"), ReminderPlan(store.tasks(), NOW, morning, LONDON, nudging = false).next(NOW))
        assertNull(plan(checked = at("2026-12-24T18:00"), list = null).next(at("2026-12-24T18:00")))
    }

    @Test
    fun `adding something for earlier today stays quiet`() {
        add(TaskForm(title = "Today", whenText = "today 9am"))
        assertEquals(emptyList(), plan(checked = at("2026-12-20T00:00")).nudges(NOW))
    }

    @Test
    fun `notifications sort as the list does`() {
        add(TaskForm(title = "Later", whenText = "today 5pm"))
        add(TaskForm(title = "Late", whenText = "today 9am"))
        add(TaskForm(title = "ASAP", whenText = "asap"))
        add(TaskForm(title = "Flagged", whenText = "today", important = true))
        val today = Overview(tasks, NOW).list.today
        assertEquals(today.map { it.task.title }, today.sortedBy(::reminderOrder).map { it.task.title })
    }
}
