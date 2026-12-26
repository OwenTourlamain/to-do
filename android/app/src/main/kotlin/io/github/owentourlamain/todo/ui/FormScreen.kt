package io.github.owentourlamain.todo.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.owentourlamain.todo.TodoModel
import io.github.owentourlamain.todo.core.ASAP
import io.github.owentourlamain.todo.core.InvalidTask
import io.github.owentourlamain.todo.core.IntervalUnit
import io.github.owentourlamain.todo.core.MAX_NOTES_LENGTH
import io.github.owentourlamain.todo.core.RepeatMode
import io.github.owentourlamain.todo.core.TaskForm
import io.github.owentourlamain.todo.core.WEEKDAY_CODES
import io.github.owentourlamain.todo.core.WEEKDAY_NAMES
import io.github.owentourlamain.todo.core.clock
import io.github.owentourlamain.todo.core.dayIn
import io.github.owentourlamain.todo.core.describeDay
import io.github.owentourlamain.todo.core.firstOccurrences
import io.github.owentourlamain.todo.core.readTypedDate
import io.github.owentourlamain.todo.core.writeDate
import io.github.owentourlamain.todo.core.writeTypedDate
import java.time.LocalTime

private val Sentences = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
private val Digits = KeyboardOptions(keyboardType = KeyboardType.Number)

/** A new task or project, or changing one. */
@Composable
fun FormScreen(model: TodoModel, screen: Screen, go: Go) {
    val id = screen.task
    var form by rememberSaveable {
        mutableStateOf((if (id == null) TaskForm(project = screen.project) else model.formFor(id)) ?: TaskForm())
    }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    var started by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (id == null && !started) first.requestFocus()
        started = true
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Edge).padding(top = 8.dp, bottom = 112.dp),
        Arrangement.spacedBy(20.dp),
    ) {
        Field(
            "Title", form.title, { form = form.copy(title = it) },
            fieldModifier = Modifier.focusRequester(first), options = Sentences,
        )
        if (form.project) {
            Field("Next step", form.nextStep, { form = form.copy(nextStep = it) }, options = Sentences)
        } else {
            if (form.behaviour.dated) DueField(model, form) { form = it }
            RepeatFields(model, form) { form = it }
        }
        Field(
            "Notes", form.notes, { form = form.copy(notes = it) },
            maxLength = MAX_NOTES_LENGTH, lines = if (form.project) 8 else 3, options = Sentences,
        )
        if (!form.project) Extras(form, canChange = id != null) { form = it }
        Problem(problem)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            MainButton(if (id == null) "Add" else "Save") {
                val answer = model.save(form, id)
                problem = answer
                if (answer == null) {
                    val notice = model.notice
                    go.back()
                    model.show(notice)
                }
            }
            PlainButton("Cancel", onClick = go.back)
            Spacer(Modifier.weight(1f))
            if (id != null) LinkButton("Delete", color = palette.late) { deleting = true }
        }
        if (id != null && form.project) PlainButton("Change to a task") { form = form.copy(project = false) }
    }
    if (deleting && id != null) {
        ConfirmDelete(form.title, onNo = { deleting = false }) {
            deleting = false
            model.delete(id)
            go.back()
        }
    }
}

@Composable
private fun DueField(model: TodoModel, form: TaskForm, onChange: (TaskForm) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val now = model.overview.now.atZone(model.zone)
    val typed = remember(form.whenText, now) { readTypedDate(form.whenText, now) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Field("Due", form.whenText, { onChange(form.copy(whenText = it)) }, placeholder = "tomorrow 4pm", maxLength = 100) {
            IconButton("Pick a date") { picking = true }
            if (!form.repeats) {
                Choice(ASAP, form.asap, Modifier.width(64.dp).height(56.dp), Role.Checkbox) {
                    onChange(form.copy(whenText = if (form.asap) "" else ASAP))
                }
            }
        }
        if (typed != null && writeTypedDate(typed.day, typed.time) != form.whenText) {
            Hint(listOfNotNull(writeDate(typed.day, now.toLocalDate()), typed.time?.clock).joinToString())
        }
    }
    if (picking) {
        PickDate(typed?.day, onClose = { picking = false }) {
            picking = false
            onChange(form.copy(whenText = writeTypedDate(it, typed?.time))) // keeps a time already there
        }
    }
}

@Composable
private fun IconButton(name: String, onClick: () -> Unit) =
    OutlinedIconButton(
        onClick = onClick,
        modifier = Modifier.width(56.dp).height(56.dp),
        shape = RoundedCornerShape(Corner),
        border = BorderStroke(1.dp, palette.controlLine),
    ) { Icon(Icons.Calendar, contentDescription = name, tint = palette.ink) }

@Composable
private fun RepeatFields(model: TodoModel, form: TaskForm, onChange: (TaskForm) -> Unit) = Column(
    verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    val unit = form.repeatUnit
    Label("Repeat")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (unit != null) {
            Text("Every")
            Input(
                "How many", form.repeatCount, { onChange(form.copy(repeatCount = it)) },
                Modifier.width(72.dp), maxLength = 3, options = Digits,
            )
        }
        PickUnit(form, onChange)
    }
    if (unit == null) return@Column
    Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
        for ((mode, name) in listOf(
            RepeatMode.SCHEDULE to "Set days",
            RepeatMode.AFTER to "After last done",
        )) {
            if (mode == RepeatMode.SCHEDULE && unit == IntervalUnit.HOURS) continue
            Choice(name, form.repeatMode == mode, Modifier.weight(1f).fillMaxHeight()) { onChange(form.copy(repeatMode = mode)) }
        }
    }
    if (form.repeatMode != RepeatMode.SCHEDULE) return@Column
    if (unit == IntervalUnit.WEEKS) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            WEEKDAY_CODES.forEachIndexed { index, code ->
                val picked = code in form.weekdays
                Choice(WEEKDAY_NAMES[index], picked, Modifier.weight(1f), Role.Checkbox) {
                    onChange(form.copy(weekdays = if (picked) form.weekdays - code else form.weekdays + code))
                }
            }
        }
    }
    if (unit == IntervalUnit.MONTHS) {
        Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
            Choice("Same date, like the 14th", !form.sameWeekday, Modifier.weight(1f).fillMaxHeight()) {
                onChange(form.copy(sameWeekday = false))
            }
            Choice("Same weekday, like the second Tuesday", form.sameWeekday, Modifier.weight(1f).fillMaxHeight()) {
                onChange(form.copy(sameWeekday = true))
            }
        }
    }
    Times(form, onChange)
    val dates = remember(form, model.overview) { firstDates(model, form) }
    if (dates.isNotEmpty()) Hint(dates)
}

/** For a task that is done several times a day. Each time is a button that takes it away. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Times(form: TaskForm, onChange: (TaskForm) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    Label("Several times a day")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (time in form.times) {
            PlainButton("${time.clock}  ✕", Modifier.semantics { contentDescription = "Remove ${time.clock}" }) {
                onChange(form.copy(times = form.times - time))
            }
        }
        PlainButton("Add a time") { picking = true }
    }
    if (picking) {
        PickTime(LocalTime.of(if (form.times.isEmpty()) 8 else 18, 0), onClose = { picking = false }) {
            picking = false
            onChange(form.copy(times = (form.times + it).distinct().sorted()))
        }
    }
}

/** The first few dates of the schedule on the form. Empty while it can't tell. */
private fun firstDates(model: TodoModel, form: TaskForm): String {
    val now = model.overview.now
    val today = model.overview.today
    val details = try {
        form.read(now, model.zone)
    } catch (_: InvalidTask) {
        return ""
    }
    return firstOccurrences(details.repeatRule ?: return "", details.dueDate ?: today, now, model.zone, 3)
        .joinToString { describeDay(it.at.dayIn(model.zone), today) }
}

@Composable
private fun PickUnit(form: TaskForm, onChange: (TaskForm) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    val name = form.repeatUnit?.plural ?: if (form.customRule != null) "Custom schedule" else "Never"
    Row(verticalAlignment = Alignment.CenterVertically) {
        PlainButton("$name  ▾", Modifier.fillMaxWidth().height(56.dp)) { open = true }
    }
    DropdownMenu(open, onDismissRequest = { open = false }) {
        for (unit in listOf(null) + IntervalUnit.entries) {
            DropdownMenuItem(
                text = { Text(unit?.plural?.replaceFirstChar(Char::uppercase) ?: "Never") },
                onClick = {
                    open = false
                    onChange(form.repeating(unit))
                },
            )
        }
    }
}

@Composable
private fun Extras(form: TaskForm, canChange: Boolean, onChange: (TaskForm) -> Unit) {
    val dated = form.behaviour.dated
    var more by rememberSaveable { mutableStateOf(form.fixedDate || form.showDaysBefore.isNotEmpty()) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Tick("Important", form.important) { onChange(form.copy(important = it)) }
            if (dated || canChange) Fold(if (more) "Less" else "More", more) { more = !more }
        }
        if (more && (dated || canChange)) {
            Column(
                Modifier.fillMaxWidth().background(palette.panel, RoundedCornerShape(Corner)).padding(12.dp),
                Arrangement.spacedBy(8.dp),
            ) {
                if (dated) {
                    Tick("Fixed date", form.fixedDate) { onChange(form.copy(fixedDate = it)) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Show")
                        Input(
                            "Days early", form.showDaysBefore, { onChange(form.copy(showDaysBefore = it)) },
                            Modifier.width(72.dp), maxLength = 3, options = Digits,
                        )
                        Text("days early")
                    }
                }
                if (canChange) {
                    PlainButton("Change to a project") {
                        onChange(form.repeating(null).copy(project = true, important = false))
                    }
                }
            }
        }
    }
}
