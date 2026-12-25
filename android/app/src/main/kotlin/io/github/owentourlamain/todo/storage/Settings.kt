package io.github.owentourlamain.todo.storage

import android.content.Context
import androidx.core.content.edit
import java.time.ZoneId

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
}
