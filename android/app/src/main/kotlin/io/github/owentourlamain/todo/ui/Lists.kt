package io.github.owentourlamain.todo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.owentourlamain.todo.TodoModel
import io.github.owentourlamain.todo.core.HistoryLine
import io.github.owentourlamain.todo.core.Task
import io.github.owentourlamain.todo.core.TaskView
import io.github.owentourlamain.todo.core.writeDate
import java.util.UUID

/** Leaves room for the message at the bottom. */
private val ListPadding = PaddingValues(bottom = 112.dp)
private val AtEdge = Modifier.padding(horizontal = Edge)

/** Task rows have 8 dp of their own at the sides, which their border goes around when they are open. */
private val TaskSide = Modifier.padding(horizontal = Edge - 8.dp)

@Composable
fun TodoScreen(model: TodoModel, go: Go) {
    var open by rememberSaveable { mutableStateOf<UUID?>(null) }
    var swiped by rememberSaveable { mutableStateOf<UUID?>(null) } // its row asks whether to complete it
    var folded by rememberSaveable { mutableStateOf(false) }
    var showDone by rememberSaveable { mutableStateOf(false) }
    val state = rememberLazyListState()
    val list = model.overview.list

    LaunchedEffect(state.isScrollInProgress) { if (state.isScrollInProgress) swiped = null }
    BackHandler(enabled = swiped != null) { swiped = null }

    fun LazyListScope.rows(views: List<TaskView>) = items(views, key = { "${it.task.id}" }) { view ->
        val id = view.task.id
        Box(Modifier.animateItem()) {
            if (swiped == id) {
                CompleteRow(view.task.title, onCancel = { swiped = null }) {
                    swiped = null
                    model.complete(view.task)
                }
            } else {
                SwipeRow(enabled = open != id, onStart = { swiped = null }, onSwiped = { swiped = id }) {
                    Box(TaskSide) {
                        TaskRow(view, open == id, { swiped = null; open = if (it) id else null }) {
                            OpenTask(model, view, go, onDone = { open = null })
                        }
                    }
                }
            }
        }
    }

    // Taps that no row or button wants come through to here.
    val elsewhere = Modifier.pointerInput(Unit) { detectTapGestures { swiped = null } }
    LazyColumn(elsewhere.fillMaxSize(), state, contentPadding = ListPadding) {
        item(key = "today") { Heading("Today", AtEdge, extra = writeDate(model.overview.today, model.overview.today)) }
        if (list.today.isEmpty()) {
            item(key = "empty") {
                Row(AtEdge, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Text("Nothing to do.", color = palette.quiet)
                    LinkButton("New task", color = palette.accent) { go.to(Screen(Place.FORM)) }
                }
            }
        }
        rows(list.today)
        if (list.upcoming.isNotEmpty()) {
            item(key = "upcoming") {
                Fold("Upcoming", !folded, AtEdge.fillMaxWidth(), big = true) {
                    swiped = null
                    folded = !folded
                }
            }
            if (!folded) rows(list.upcoming)
        }
        if (list.doneToday.isNotEmpty()) {
            item(key = "done") {
                Fold("Done (${list.doneToday.size})", showDone, AtEdge.fillMaxWidth(), big = true) {
                    swiped = null
                    showDone = !showDone
                }
            }
            if (showDone) items(list.doneToday, key = { (line, _) -> "${line.entry.id}" }) { (line, task) -> DoneRow(line, task, go) }
        }
    }
}

/** Every task, whatever its date, to look through and to edit or delete. */
@Composable
fun AllTasksScreen(model: TodoModel, go: Go) {
    var open by rememberSaveable { mutableStateOf<UUID?>(null) }
    var showFinished by rememberSaveable { mutableStateOf(false) }
    val tasks = model.overview.everything

    fun LazyListScope.rows(views: List<TaskView>) = items(views, key = { "${it.task.id}" }) { view ->
        val id = view.task.id
        Box(TaskSide.animateItem()) {
            TaskRow(view, open == id, { open = if (it) id else null }, sayToday = true) { ManageTask(model, view, go) }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = ListPadding) {
        val groups = listOf("Due" to tasks.due, "No date" to tasks.undated, "On hold" to tasks.onHold)
        if (groups.all { (_, views) -> views.isEmpty() }) {
            item(key = "empty") {
                Row(AtEdge.padding(top = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Text("No tasks.", color = palette.quiet)
                    LinkButton("New task", color = palette.accent) { go.to(Screen(Place.FORM)) }
                }
            }
        }
        for ((name, views) in groups) {
            if (views.isEmpty()) continue
            item(key = name) { Heading("$name (${views.size})", AtEdge) }
            rows(views)
        }
        if (tasks.finished.isNotEmpty()) {
            item(key = "finished") {
                Fold("Finished (${tasks.finished.size})", showFinished, AtEdge.fillMaxWidth().padding(top = 8.dp), big = true) {
                    showFinished = !showFinished
                }
            }
            if (showFinished) rows(tasks.finished)
        }
    }
}

@Composable
private fun DoneRow(line: HistoryLine, task: Task, go: Go) = Column(
    Modifier
        .fillMaxWidth()
        .heightIn(min = Tap)
        .clickable(role = Role.Button) { go.to(Screen(Place.TASK, task.id)) }
        .padding(horizontal = Edge, vertical = 8.dp),
) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(task.title, Modifier.weight(1f))
        Hint(line.at)
    }
    line.entry.note?.let { Hint(it) }
}

/** Everything with a day, in order. */
@Composable
fun TimelineScreen(model: TodoModel, go: Go) {
    var open by rememberSaveable { mutableStateOf<UUID?>(null) }
    val stops = model.overview.timeline
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Edge, end = Edge - 8.dp, bottom = 112.dp)) {
        if (stops.isEmpty()) item { Text("Nothing with a date.", Modifier.padding(top = 16.dp), color = palette.quiet) }
        items(stops, key = { it.name }) { stop ->
            Row(Modifier.height(IntrinsicSize.Min)) {
                Text(
                    stop.name,
                    Modifier.width(80.dp).padding(top = 18.dp, end = 8.dp).semantics { heading() },
                    color = if (stop.late) palette.late else palette.ink,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                VerticalDivider(Modifier.fillMaxHeight(), 2.dp, if (stop.late) palette.lateFill else palette.line)
                Column(Modifier.weight(1f).padding(start = 8.dp, bottom = 8.dp)) {
                    for (view in stop.views) {
                        TaskRow(view, open == view.task.id, { open = if (it) view.task.id else null }) {
                            OpenTask(model, view, go, onDone = { open = null })
                        }
                    }
                }
            }
        }
    }
}

/** Projects to pick from: the ones worked on last come first, then new ones. */
@Composable
fun ProjectsScreen(model: TodoModel, go: Go) {
    var unfolded by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val projects = model.overview.projects
    LazyColumn(Modifier.fillMaxSize(), contentPadding = ListPadding) {
        if (projects.open.isEmpty()) {
            item(key = "empty") {
                Row(AtEdge.padding(top = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Text("No projects.", color = palette.quiet)
                    LinkButton("New project", color = palette.accent) { go.to(Screen(Place.FORM, project = true)) }
                }
            }
        }
        items(projects.open, key = { "${it.task.id}" }) { ProjectRow(it, go) }
        for ((name, views) in listOf("On hold" to projects.onHold, "Finished" to projects.finished)) {
            if (views.isEmpty()) continue
            val isOpen = name in unfolded
            item(key = name) {
                Fold("$name (${views.size})", isOpen, AtEdge.fillMaxWidth().padding(top = 8.dp)) {
                    unfolded = ArrayList(if (isOpen) unfolded - name else unfolded + name)
                }
            }
            if (isOpen) items(views, key = { "${it.task.id}" }) { ProjectRow(it, go, short = true) }
        }
    }
}

@Composable
private fun ProjectRow(view: TaskView, go: Go, short: Boolean = false) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { go.to(Screen(Place.TASK, view.task.id, project = true)) }
            .padding(horizontal = Edge, vertical = 12.dp),
        Arrangement.spacedBy(4.dp),
    ) {
        Text(view.task.title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        if (short) {
            view.waiting?.let { Hint(it) }
        } else {
            view.task.nextStep?.let { Text(named("Next", it)) }
            val latest = view.latest
            Text(
                if (latest == null) named(null, "Not started yet") else named(latest.at, latest.entry.note ?: latest.what),
                color = palette.quiet,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            view.task.notes?.let { Text(it, color = palette.quiet, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
    HorizontalDivider(AtEdge, color = palette.line)
}

private fun named(name: String?, text: String) = buildAnnotatedString {
    if (name != null) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("$name: ") }
    append(text)
}
