package io.github.owentourlamain.todo.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.owentourlamain.todo.BuildConfig
import io.github.owentourlamain.todo.TodoModel
import io.github.owentourlamain.todo.core.LIST_COMES_BACK
import io.github.owentourlamain.todo.core.clock
import io.github.owentourlamain.todo.storage.Theme
import java.io.IOException

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(model: TodoModel) {
    val files = LocalContext.current.contentResolver
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var restoring by remember { mutableStateOf<String?>(null) } // the text of the file that was picked

    fun say(good: String? = null, bad: String? = null) {
        message = good
        problem = bad
    }

    val save = rememberLauncherForActivityResult(CreateDocument("application/json")) { file ->
        if (file == null) return@rememberLauncherForActivityResult
        try {
            val stream = files.openOutputStream(file, "wt") ?: throw IOException("no such file")
            stream.use { it.write(model.backup().toByteArray()) }
            say("Copy saved.")
        } catch (_: IOException) {
            say(bad = "The copy couldn't be saved there.")
        }
    }
    val open = rememberLauncherForActivityResult(OpenDocument()) { file ->
        if (file == null) return@rememberLauncherForActivityResult
        try {
            val stream = files.openInputStream(file) ?: throw IOException("no such file")
            say()
            restoring = stream.use { it.readBytes().decodeToString() }
        } catch (_: IOException) {
            say(bad = "That file couldn't be opened.")
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Edge).padding(bottom = 32.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        Heading("Appearance")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((theme, name) in listOf(
                Theme.SAME_AS_PHONE to "Same as phone",
                Theme.LIGHT to "Light",
                Theme.DARK to "Dark",
            )) {
                Choice(name, model.theme == theme, padding = 14.dp) { model.pickTheme(theme) }
            }
        }

        Heading("Notifications")
        Notifications(model)

        Heading("Backup")
        Text("Your tasks are only on this phone. Save a copy somewhere else from time to time.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PlainButton("Save a copy") { save.launch("todo-${model.overview.today}.json") }
            PlainButton("Restore a copy") { open.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }
        }
        message?.let { Text(it) }
        Problem(problem)

        Hint("Version ${BuildConfig.VERSION_NAME}", Modifier.padding(top = 32.dp))
    }

    restoring?.let { text ->
        Confirm("Replace everything in the app with this copy?", "Replace", onNo = { restoring = null }) {
            restoring = null
            val answer = model.restore(text)
            say("Copy restored.".takeIf { answer == null }, answer)
        }
    }
}

@Composable
private fun Notifications(model: TodoModel) {
    val context = LocalContext.current
    var picking by rememberSaveable { mutableStateOf(false) }
    var listNote by rememberSaveable { mutableStateOf<String?>(null) }
    val allowed = remember(model.overview) { model.canNotify() } // looks again on coming back here
    val openPhoneSettings = {
        val page = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        context.startActivity(page.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }

    Tick("Today's list", model.daily) { on ->
        listNote = null
        model.pickDaily(on)
    }
    if (model.daily) {
        Hint(
            "Stays in your notifications from ${model.morning.clock} until everything is done. " +
                "If you swipe it away, it comes back after ${LIST_COMES_BACK.toMinutes()} minutes.",
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PlainButton("Change time") { picking = true }
            if (allowed) {
                PlainButton("Put it back now") {
                    listNote = if (model.showListNow()) "It's in your notifications." else "There's nothing to do today."
                }
            }
        }
        listNote?.let { Text(it) }
    }
    Tick("When a task's time comes", model.notify, model::pickNotify)
    if (model.notify) {
        Hint("Reminds you once more if it isn't done after an hour. Important tasks keep reminding you.")
    }
    if (model.daily || model.notify) {
        if (allowed) {
            PlainButton("Sound and more", onClick = openPhoneSettings)
        } else {
            Problem("Notifications are turned off for this app on your phone.")
            PlainButton("Turn on", onClick = openPhoneSettings)
        }
    }
    if (picking) {
        PickTime(model.morning, onClose = { picking = false }) {
            picking = false
            model.pickMorning(it)
        }
    }
}
