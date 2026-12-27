package io.github.owentourlamain.todo.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.owentourlamain.todo.TodoApp
import java.util.UUID

/**
 * Wakes the app for a reminder, or for a button on a notification.
 *
 * Android forgets alarms when the phone restarts and when the app is updated, so it is also woken
 * then to set the next one again.
 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as TodoApp
        val model = app.model
        val task = intent.getStringExtra(EXTRA_TASK)?.let { model.find(UUID.fromString(it)) }
        // The buttons are for the turn that the notification was about, and not for a later one.
        val same = task != null && (task.due?.at?.toEpochMilli() ?: 0) == intent.getLongExtra(EXTRA_DUE, 0)
        when (intent.action) {
            ACTION_DONE -> if (same) model.complete(task)
            ACTION_TOMORROW -> if (same) model.move(task, model.today().plusDays(1))
            ACTION_SWIPED -> app.reminders.swiped()
        }
        app.reminders.check()
        model.refresh()
    }
}
