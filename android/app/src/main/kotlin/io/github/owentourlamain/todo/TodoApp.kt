package io.github.owentourlamain.todo

import android.app.Application
import io.github.owentourlamain.todo.core.Tasks
import io.github.owentourlamain.todo.storage.Settings
import io.github.owentourlamain.todo.storage.SqliteStore

/** Owns what lives as long as the app does. */
class TodoApp : Application() {
    val model: TodoModel by lazy {
        val settings = Settings(this)
        val store = SqliteStore(this)
        TodoModel(Tasks(store, settings.zone), store, settings)
    }
}
