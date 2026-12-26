package io.github.owentourlamain.todo

import android.app.Application
import io.github.owentourlamain.todo.core.Tasks
import io.github.owentourlamain.todo.reminders.Reminders
import io.github.owentourlamain.todo.storage.Settings
import io.github.owentourlamain.todo.storage.SqliteStore

/** Owns what lives as long as the app does. */
class TodoApp : Application() {
    val settings by lazy { Settings(this) }
    private val store by lazy { SqliteStore(this, settings.zone) }
    private val tasks by lazy { Tasks(store, settings.zone) }
    val reminders by lazy { Reminders(this, tasks, settings) }
    val model by lazy { TodoModel(tasks, store, settings, reminders) }
}
