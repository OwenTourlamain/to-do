package io.github.owentourlamain.todo

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import io.github.owentourlamain.todo.reminders.EXTRA_TASK
import io.github.owentourlamain.todo.ui.TodoScreens
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val app get() = application as TodoApp
    private val askToNotify = registerForActivityResult(RequestPermission()) { app.model.refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) openTask(intent)
        setContent { TodoScreens(app.model) }
        askOnce()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openTask(intent)
    }

    override fun onStart() {
        super.onStart()
        app.reminders.check() // in case Android dropped the alarm
    }

    /** Go to the task that a notification was about. */
    private fun openTask(intent: Intent) {
        app.model.asked = intent.getStringExtra(EXTRA_TASK)?.let(UUID::fromString)
    }

    private fun askOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || app.settings.askedToNotify) return
        app.settings.askedToNotify = true
        if (!app.reminders.allowed()) askToNotify.launch(POST_NOTIFICATIONS)
    }
}
