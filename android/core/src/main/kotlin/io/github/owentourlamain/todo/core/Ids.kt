package io.github.owentourlamain.todo.core

import java.security.SecureRandom
import java.util.UUID

/** UUIDv7 identifiers, as on the server: they sort by creation time and need no coordination. */
object Ids {
    private val random = SecureRandom()
    private var lastMillis = -1L
    private var counter = 0

    /** Strictly increasing within one run: the 12 bits after the time count up within a millisecond. */
    @Synchronized
    fun next(clockMillis: Long = System.currentTimeMillis()): UUID {
        if (clockMillis > lastMillis) {
            lastMillis = clockMillis
            counter = random.nextInt(0x800)
        } else if (++counter > 0xFFF) {
            lastMillis++
            counter = 0
        }
        val high = (lastMillis shl 16) or 0x7000L or counter.toLong()
        val low = (random.nextLong() ushr 2) or Long.MIN_VALUE
        return UUID(high, low)
    }
}
