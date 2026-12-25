package io.github.owentourlamain.todo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import java.util.UUID

/** Leaves room for the message at the bottom. Rows have 8 dp of their own at the sides. */
private val ListPadding = PaddingValues(start = Edge - 8.dp, end = Edge - 8.dp, bottom = 112.dp)
private val RowSide = Modifier.padding(horizontal = 8.dp)

@Composable
fun TodoScreen(model: TodoModel, go: Go) {
    var open by rememberSaveable { mutableStateOf<UUID?>(null) }
    var unfolded by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val list = model.overview.list
    val groups = listOf(
        "Important" to list.important,
        "Today" to list.today,
        "Routines" to list.staleRoutines,
        "Upcoming" to list.upcoming,
        "No date" to list.undated,
    ).filter { (_, views) -> views.isNotEmpty() }

    fun LazyListScope.rows(group: String, views: List<TaskView>, quiet: Boolean) =
        itemsIndexed(views, key = { _, view -> "$group ${view.task.id}" }) { index, view ->
            TaskRow(
                model, view, open == view.task.id, go,
                big = group == "Important",
                quietLabel = quiet,
                line = index < views.lastIndex,
            ) { open = if (it) view.task.id else null }
        }

    fun LazyListScope.folded(name: String, count: Int, content: LazyListScope.() -> Unit) {
        if (count == 0) return
        val isOpen = name in unfolded
        item(key = name) {
            Fold("$name ($count)", isOpen, RowSide.fillMaxWidth()) {
                unfolded = ArrayList(if (isOpen) unfolded - name else unfolded + name)
            }
        }
        if (isOpen) content()
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = ListPadding) {
        if (groups.isEmpty()) {
            item(key = "empty") {
                Row(RowSide.padding(top = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Text("Nothing to do.", color = palette.quiet)
                    LinkButton("New task", color = palette.accent) { go.to(Screen(Place.FORM)) }
                }
            }
        }
        for ((name, views) in groups) {
            item(key = name) { Heading(name, RowSide) }
            rows(name, views, quiet = name == "Upcoming")
        }
        item(key = "gap") { Column(Modifier.height(28.dp)) {} }
        for ((name, views) in listOf(
            "Routines, up to date" to list.freshRoutines,
            "Later" to list.later,
            "On hold" to list.onHold,
        )) {
            folded(name, views.size) { rows(name, views, quiet = true) }
        }
        folded("Done today", list.doneToday.size) {
            items(list.doneToday, key = { (line, _) -> "today ${line.entry.id}" }) { (line, task) -> DoneRow(line, task, go) }
        }
        folded("Finished", list.finished.size) { rows("Finished", list.finished, quiet = true) }
    }
}

@Composable
private fun DoneRow(line: HistoryLine, task: Task, go: Go) = Column(
    Modifier
        .fillMaxWidth()
        .heightIn(min = Tap)
        .clickable(role = Role.Button) { go.to(Screen(Place.TASK, task.id)) }
        .padding(8.dp),
) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(task.title, Modifier.weight(1f))
        Hint(line.at)
    }
    line.entry.note?.let { Hint(it) }
}

/** Everything with a day, in order, and routines on the day they come round again. */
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
                    stop.views.forEachIndexed { index, view ->
                        TaskRow(model, view, open == view.task.id, go, line = index < stop.views.lastIndex) {
                            open = if (it) view.task.id else null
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
                Row(RowSide.padding(top = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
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
                Fold("$name (${views.size})", isOpen, RowSide.fillMaxWidth().padding(top = 8.dp)) {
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
            .padding(horizontal = 8.dp, vertical = 12.dp),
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
    HorizontalDivider(RowSide, color = palette.line)
}

private fun named(name: String?, text: String) = buildAnnotatedString {
    if (name != null) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("$name: ") }
    append(text)
}
