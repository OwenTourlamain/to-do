package io.github.owentourlamain.todo.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TypedDatesTest {
    private val cases = fixture("typed_dates.json")
    private val now = LocalDateTime.parse(cases.getString("now")).atZone(LONDON)

    @Test
    fun `reads the same dates as the server`() = cases.cases("read").forEach { case ->
        val expected = TypedDate(LocalDate.parse(case.getString("date")), case.text("time")?.let(LocalTime::parse))
        assertEquals(expected, readTypedDate(case.getString("text"), now), case.getString("text"))
    }

    @Test
    fun `leaves alone what is not clear`() = cases.getJSONArray("unclear").forEach {
        assertNull(readTypedDate(it as String, now), it)
    }

    @Test
    fun `what is written reads back the same`() {
        for (days in -800L..800L step 7) {
            val day = now.toLocalDate().plusDays(days)
            for (at in listOf(null, LocalTime.of(0, 5), LocalTime.of(16, 30))) {
                assertEquals(TypedDate(day, at), readTypedDate(writeTypedDate(day, at), now))
            }
        }
    }

    @Test
    fun `hours are real hours when the clocks change`() {
        val before = LocalDateTime.of(2027, 3, 28, 0, 30).atZone(LONDON)
        assertEquals(TypedDate(LocalDate.of(2027, 3, 28), LocalTime.of(3, 30)), readTypedDate("in 2 hours", before))
    }
}
