package io.github.owentourlamain.todo.core

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.json.JSONObject

/** The server's own cases, so that both give the same dates. */
class SchedulingTest {
    private val cases = fixture("scheduling.json")

    private fun JSONObject.zone() = ZoneId.of(getString("timezone"))

    @Test
    fun `due and overdue`() = cases.cases("overdue").forEach { case ->
        val day = LocalDate.parse(case.getString("date"))
        val at = case.text("time")?.let(LocalTime::parse)
        val due = dueOn(day, at, case.zone())
        assertEquals(Due(case.instant("due_at")!!, at == null), due, case.getString("name"))
        assertEquals(day to at, due.localParts(case.zone()))
        assertEquals(case.getBoolean("overdue"), isOverdue(due, case.instant("now")!!, case.zone()), case.getString("name"))
    }

    @Test
    fun `next due after completion`() = cases.cases("after_completion").forEach { case ->
        val interval = Interval.parse(case.getString("interval"))
        val time = case.text("time")?.let(LocalTime::parse)
        val due = nextDue(Trigger.AfterCompletion(interval, time, case.zone()), case.instant("done_at")!!)
        val allDay = time == null && interval.unit != IntervalUnit.HOURS
        assertEquals(Due(case.instant("due_at")!!, allDay), due, case.getString("name"))
    }

    @Test
    fun `what were routines come round when they did before`() = cases.cases("stale").forEach { case ->
        val now = case.instant("now")!!
        val (_, due) = routineAsRepeat(
            Interval.parse(case.getString("interval")), case.instant("last_done_at"), createdAt = now, case.zone(),
        )
        assertEquals(case.getBoolean("stale"), now >= due.at, case.getString("name"))
    }

    @Test
    fun `next due on a schedule`() = cases.cases("schedule").forEach { case ->
        val rule = case.getString("rrule")
        val allDay = "BYHOUR" !in rule
        val due = nextDue(
            Trigger.Schedule(rule, LocalDate.parse(case.getString("start")), case.zone()),
            case.instant("done_at")!!,
            Due(case.instant("due_at")!!, allDay),
        )
        assertEquals(case.instant("next_due_at")?.let { Due(it, allDay) }, due, case.getString("name"))
    }

    @Test
    fun `intervals are written as they are read`() {
        for (text in listOf("P1D", "P2W", "P12M", "P1Y", "PT6H")) assertEquals(text, "${Interval.parse(text)}")
        for (text in listOf("", "P", "P0D", "P1000D", "P1M2D", "PT5M", "P-1D", "3 days", "P1H")) {
            assertFailsWith<IllegalArgumentException>(text) { Interval.parse(text) }
        }
    }

    @Test
    fun `rules that are not supported`() {
        val rules = listOf(
            "", "DAILY", "FREQ=HOURLY", "FREQ=DAILY;FREQ=DAILY", "FREQ=DAILY;BYSECOND=1", "BYDAY=MO",
            "FREQ=YEARLY;BYWEEKNO=1", "FREQ=DAILY;INTERVAL=0", "FREQ=DAILY;COUNT=1;UNTIL=20270101",
            "FREQ=WEEKLY;BYDAY=1MO", "FREQ=WEEKLY;BYDAY=XX", "FREQ=DAILY;BYHOUR=24",
        )
        for (rule in rules) {
            assertFailsWith<IllegalArgumentException>(rule) { occurrences(rule, LocalDate.of(2026, 12, 1)).first() }
        }
    }

    @Test
    fun `an impossible date ends rather than searching for ever`() {
        assertEquals(null, occurrences("FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=30", LocalDate.of(2026, 1, 1)).firstOrNull())
    }
}
