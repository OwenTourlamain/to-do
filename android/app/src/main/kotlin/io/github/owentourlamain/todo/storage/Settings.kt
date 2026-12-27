package io.github.owentourlamain.todo.storage

import android.content.Context
import androidx.core.content.edit
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

enum class Theme { SAME_AS_PHONE, LIGHT, DARK }

/** The few things that are remembered besides tasks. */
class Settings(context: Context) {
    private val saved = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var theme: Theme
        get() = Theme.entries.firstOrNull { it.name == saved.getString("theme", null) } ?: Theme.SAME_AS_PHONE
        set(value) = saved.edit { putString("theme", value.name) }

    /**
     * The home timezone: the phone's when the app was first opened.
     *
     * It stays the same on a trip abroad, as days are stored as local midnights, and tasks would
     * otherwise move to the day before.
     */
    val zone: ZoneId by lazy {
        saved.getString("timezone", null)?.let(ZoneId::of)
            ?: ZoneId.systemDefault().also { saved.edit { putString("timezone", it.id) } }
    }

    /** Notify when a task's time comes. */
    var notify: Boolean
        get() = saved.getBoolean("notify", true)
        set(value) = saved.edit { putBoolean("notify", value) }

    /** Keep today's list in the notifications. */
    var daily: Boolean
        get() = saved.getBoolean("daily", notify)
        set(value) = saved.edit { putBoolean("daily", value) }

    /** When today's list comes. */
    var morning: LocalTime
        get() = saved.getString("morning", null)?.let(LocalTime::parse) ?: LocalTime.of(9, 0)
        set(value) = saved.edit { putString("morning", "$value") }

    /** Up to when reminders have been dealt with. Starts at the first use, so old ones stay quiet. */
    var remindersChecked: Instant
        get() {
            val millis = saved.getLong("reminders_checked", 0)
            if (millis != 0L) return Instant.ofEpochMilli(millis)
            return Instant.now().truncatedTo(ChronoUnit.MILLIS).also { remindersChecked = it }
        }
        set(value) = saved.edit { putLong("reminders_checked", value.toEpochMilli()) }

    /** When today's list was last swiped away. */
    var listSwiped: Instant? by moment("list_swiped")

    /** When today's list was last asked for. */
    var listAsked: Instant? by moment("list_asked")

    /** When a nudge last made a sound. */
    var lastRang: Instant? by moment("last_rang")

    /** Has Android asked whether this app may notify? It should only be asked for once. */
    var askedToNotify: Boolean
        get() = saved.getBoolean("asked_to_notify", false)
        set(value) = saved.edit { putBoolean("asked_to_notify", value) }

    private fun moment(name: String) = object : ReadWriteProperty<Settings, Instant?> {
        override fun getValue(thisRef: Settings, property: KProperty<*>): Instant? =
            saved.getLong(name, 0).takeIf { it != 0L }?.let(Instant::ofEpochMilli)

        override fun setValue(thisRef: Settings, property: KProperty<*>, value: Instant?) =
            saved.edit { putLong(name, value?.toEpochMilli() ?: 0) }
    }
}
