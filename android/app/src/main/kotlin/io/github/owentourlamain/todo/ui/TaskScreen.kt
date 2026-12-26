package io.github.owentourlamain.todo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.owentourlamain.todo.TodoModel
import io.github.owentourlamain.todo.core.ASAP
import io.github.owentourlamain.todo.core.Behaviour
import io.github.owentourlamain.todo.core.HistoryLine
import io.github.owentourlamain.todo.core.MAX_NOTES_LENGTH
import io.github.owentourlamain.todo.core.TaskStatus
import io.github.owentourlamain.todo.core.TaskView
import io.github.owentourlamain.todo.core.dayIn
import io.github.owentourlamain.todo.core.describeDay
import java.time.Duration
import java.time.LocalDate
import java.util.UUID

private const val HISTORY_SHOWN = 8 // the rest is folded away

/** One task or project, with its notes, its history and everything that can be done with it. */
@Composable
fun TaskScreen(model: TodoModel, id: UUID, doneEarlier: Boolean, go: Go) {
    // Reading `overview` here is what brings this up to date after each change.
    val overview = model.overview
    val view = model.view(id)
    if (view == null) {
        LaunchedEffect(id) { go.back() }
        return
    }
    val task = view.task
    val project = task.behaviour == Behaviour.SOMEDAY
    val done = task.status == TaskStatus.DONE
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    val edit = { go.to(Screen(Place.FORM, id, project = project)) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Edge).padding(bottom = 112.dp),
        Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                task.title,
                Modifier.weight(1f).semantics { heading() },
                fontSize = 24.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.Bold,
            )
            if (view.overdue && !done) DueLabel(view.label!!, late = true)
        }
        val facts = if (done) emptyList() else listOfNotNull(
            ASAP.takeIf { task.asap },
            view.often,
            view.due?.let { "Due: $it" },
            view.progress?.words,
            "Important".takeIf { task.important },
            "Fixed date".takeIf { task.fixedDate },
        )
        for (fact in facts) Hint(fact)
        view.waiting?.let {
            Text(it)
            PlainButton("Take off hold") { problem = model.resume(task) }
        }
        Problem(problem)
        if (done) {
            Text("Done")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PlainButton("Reopen") { problem = model.reopen(task) }
                PlainButton("Edit", onClick = edit)
            }
        } else if (project) {
            PlainButton("Edit", onClick = edit)
        } else {
            Actions(model, view, edit) { problem = it }
        }

        if (project) task.nextStep?.let { Section("Next step", it) }
        task.notes?.let { Section("Notes", it) }
        if (project && !done) LogProgress(model, view) { problem = it }
        if (!project && !done) DoneEarlier(model, view, doneEarlier) { problem = it }
        if (!done) Hold(model, view) { problem = it }
        val undoable = !done && task.behaviour != Behaviour.ONCE
        History(overview.history(task), onUndo = if (undoable) ({ problem = model.undo(it.entry) }) else null)
    }
}

@Composable
private fun Section(name: String, text: String) {
    Heading(name)
    SelectionContainer { Text(text) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(model: TodoModel, view: TaskView, edit: () -> Unit, onAnswer: (String?) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MainButton("Mark done") { onAnswer(model.complete(view.task)) }
        view.skipTo?.let { PlainButton("Skip to $it") { onAnswer(model.skip(view.task)) } }
        PlainButton("Edit", onClick = edit)
    }
    if (view.movable) {
        Heading("Move to")
        MoveTo(model, view) { onAnswer(model.move(view.task, it)) }
    }
}

@Composable
private fun LogProgress(model: TodoModel, view: TaskView, onAnswer: (String?) -> Unit) {
    var note by rememberSaveable { mutableStateOf("") }
    var next by rememberSaveable(view.task.nextStep) { mutableStateOf(view.task.nextStep.orEmpty()) }
    Heading("Progress")
    Field("What got done", note, { note = it }, maxLength = MAX_NOTES_LENGTH, lines = 3)
    Field("Next step", next, { next = it })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MainButton("Log progress") {
            val problem = model.logProgress(view.task, note, next)
            if (problem == null) note = ""
            onAnswer(problem)
        }
        PlainButton("Finish") {
            val problem = model.complete(view.task, note)
            if (problem == null) note = ""
            onAnswer(problem)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DoneEarlier(model: TodoModel, view: TaskView, startOpen: Boolean, onAnswer: (String?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(startOpen) }
    var note by rememberSaveable { mutableStateOf("") }
    var picking by rememberSaveable { mutableStateOf(false) }
    var day by rememberSaveable { mutableStateOf<LocalDate?>(null) }

    fun finish(answer: String?) {
        if (answer == null) {
            open = false
            note = ""
        }
        onAnswer(answer)
    }

    Fold("Done earlier", open, Modifier.fillMaxWidth()) { open = !open }
    if (!open) return
    Field("Note (optional)", note, { note = it }, maxLength = MAX_NOTES_LENGTH)
    Label("When")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (hours in listOf(1L, 3L, 12L, 24L)) {
            PlainButton(if (hours == 1L) "1 hour ago" else "$hours hours ago") {
                finish(model.complete(view.task, note, ago = Duration.ofHours(hours)))
            }
        }
        PlainButton("Other time") { picking = true }
    }
    val picked = day
    if (picking) {
        PickDate(model.overview.today, { it <= model.overview.today }, onClose = { picking = false }) {
            picking = false
            day = it
        }
    } else if (picked != null) {
        PickTime(model.now().atZone(model.zone).toLocalTime(), onClose = { day = null }) { time ->
            day = null
            finish(model.complete(view.task, note, at = picked.atTime(time)))
        }
    }
}

@Composable
private fun Hold(model: TodoModel, view: TaskView, onAnswer: (String?) -> Unit) {
    val waiting = view.task.waiting
    var open by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var reason by rememberSaveable(waiting?.reason) { mutableStateOf(waiting?.reason.orEmpty()) }
    var until by rememberSaveable(waiting?.until) { mutableStateOf(waiting?.until?.dayIn(model.zone)) }

    Fold(if (waiting == null) "Put on hold" else "Change hold", open, Modifier.fillMaxWidth()) { open = !open }
    if (!open) return
    Field("Waiting for (optional)", reason, { reason = it })
    Label("Until (optional)")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PlainButton(until?.let { describeDay(it, model.overview.today) } ?: "Pick a date") { picking = true }
        if (until != null) PlainButton("Clear") { until = null }
    }
    PlainButton(if (waiting == null) "Put on hold" else "Save") {
        val problem = model.hold(view.task, reason, until)
        if (problem == null) open = false
        onAnswer(problem)
    }
    if (picking) {
        PickDate(until, { it > model.overview.today }, onClose = { picking = false }) {
            picking = false
            until = it
        }
    }
}

/** Only the latest entry can be undone. */
@Composable
private fun History(lines: List<HistoryLine>, onUndo: ((HistoryLine) -> Unit)?) {
    if (lines.isEmpty()) return
    var all by rememberSaveable { mutableStateOf(false) }
    Heading("History")
    lines.take(if (all) lines.size else HISTORY_SHOWN).forEachIndexed { index, line ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(line.what, fontWeight = FontWeight.SemiBold)
                    Text(line.at, color = palette.quiet)
                }
                line.entry.note?.let { Text(it) }
            }
            if (index == 0 && onUndo != null) PlainButton("Undo") { onUndo(line) }
        }
        HorizontalDivider(color = palette.line)
    }
    if (lines.size > HISTORY_SHOWN) Fold("Earlier (${lines.size - HISTORY_SHOWN})", all) { all = !all }
}
