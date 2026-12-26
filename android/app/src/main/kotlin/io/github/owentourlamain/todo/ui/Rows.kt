package io.github.owentourlamain.todo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.owentourlamain.todo.TodoModel
import io.github.owentourlamain.todo.core.Behaviour
import io.github.owentourlamain.todo.core.Mark
import io.github.owentourlamain.todo.core.Progress
import io.github.owentourlamain.todo.core.TaskStatus
import io.github.owentourlamain.todo.core.TaskView
import io.github.owentourlamain.todo.core.weekdayName
import java.time.LocalDate

/**
 * A task in a list. It opens to show what can be done with it, so nothing is marked done by a
 * stray tap.
 *
 * `sayToday` is for lists that aren't in days. `content` is what is under it when it is open.
 */
@Composable
fun TaskRow(
    view: TaskView,
    open: Boolean,
    onOpen: (Boolean) -> Unit,
    sayToday: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val box = if (open) {
        Modifier.padding(vertical = 4.dp).clip(shape).background(palette.panel).border(1.5.dp, palette.accent, shape)
    } else {
        Modifier
    }
    Column(box) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(role = Role.Button) { onOpen(!open) }
                .semantics { stateDescription = if (open) "Open" else "Closed" }
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    view.task.title,
                    color = if (view.task.status == TaskStatus.DONE) palette.quiet else palette.ink,
                    fontSize = 18.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                view.under?.let { UnderTitle(view, it) }
            }
            if (view.task.status == TaskStatus.ACTIVE) Corner(view, sayToday)
        }
        if (open) Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp), Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun UnderTitle(view: TaskView, text: String) = Row(
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    if (view.waiting == null) {
        when (view.mark) {
            Mark.REPEAT -> LineIcon(Icons.Repeat, 14.dp, palette.accent)
            Mark.ASAP -> LineIcon(Icons.Asap, 16.dp, palette.accent)
            Mark.DATE -> CalendarIcon(view.markDay)
            Mark.WEEKDAY -> CalendarIcon(null)
            null -> Unit
        }
    }
    Hint(text)
}

/** What matters most about the task, at the end of its row. */
@Composable
private fun RowScope.Corner(view: TaskView, sayToday: Boolean) {
    val progress = view.progress
    val label = view.label ?: "Today".takeIf { sayToday && view.due == "Today" }
    if (label != null || view.task.important) {
        Row(Modifier.align(Alignment.Top), Arrangement.spacedBy(6.dp)) {
            if (view.task.important) FlagBadge(view.overdue)
            if (label != null) DueLabel(label, view.overdue, quiet = view.daysLeft > 0)
        }
    }
    if (progress != null) ProgressBar(progress)
}

/** Round, as square corners are for text. Purple, or red when it is late. */
@Composable
private fun FlagBadge(late: Boolean) = Box(
    Modifier.size(24.dp).background(if (late) palette.lateFill else palette.accent, CircleShape).semantics { contentDescription = "Important" },
    Alignment.Center,
) { LineIcon(Icons.Flag, 14.dp, if (late) palette.onLate else palette.onAccent) }

@Composable
fun DueLabel(text: String, late: Boolean, quiet: Boolean = false) {
    val box = if (late) {
        Modifier.background(palette.lateFill, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)
    } else {
        Modifier.padding(vertical = 3.dp)
    }
    Text(
        text,
        Modifier.widthIn(max = 160.dp).then(box),
        color = if (late) palette.onLate else if (quiet) palette.quiet else palette.ink,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.End,
    )
}

private const val PARTS_ON_A_LINE = 6

/** A bar in as many parts as there are times in the day. */
@Composable
private fun ProgressBar(progress: Progress) = Column(
    Modifier.width(100.dp).semantics(mergeDescendants = true) {},
    Arrangement.spacedBy(6.dp),
) {
    Text(
        progress.words,
        Modifier.fillMaxWidth(),
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.End,
    )
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        val onALine = minOf(progress.total, PARTS_ON_A_LINE)
        for (line in (0 until progress.total).chunked(onALine)) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for (part in line) {
                    val color = if (part < progress.done) palette.accent else palette.line
                    Box(Modifier.weight(1f).height(6.dp).background(color, CircleShape))
                }
                repeat(onALine - line.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** What can be done with a task, under its row. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OpenTask(model: TodoModel, view: TaskView, go: Go, onDone: () -> Unit) {
    val task = view.task
    val done = task.status == TaskStatus.DONE
    var moving by rememberSaveable(task.id) { mutableStateOf(false) }
    var problem by rememberSaveable(task.id) { mutableStateOf<String?>(null) }

    /** Close the row if that worked, or say why not. */
    fun finish(answer: String?) {
        problem = answer
        if (answer == null) onDone()
    }

    task.notes?.let { Text(it, color = palette.quiet, fontSize = 15.sp, maxLines = 6, overflow = TextOverflow.Ellipsis) }
    if (task.fixedDate) Hint("Fixed date")
    Problem(problem)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (done) {
            MainButton("Reopen", Modifier.weight(1f)) { finish(model.reopen(task)) }
        } else {
            MainButton("Mark done", Modifier.weight(1f)) { finish(model.complete(task)) }
            if (view.movable) {
                PlainButton("Move", Modifier.weight(1f)) { moving = !moving }
            } else if (view.skipTo != null) {
                PlainButton("Skip to ${view.skipTo}", Modifier.weight(1f)) { finish(model.skip(task)) }
            }
        }
    }
    if (moving && view.movable) {
        MoveTo(model, view) { finish(model.move(task, it)) }
        view.skipTo?.let { PlainButton("Skip to $it", Modifier.fillMaxWidth()) { finish(model.skip(task)) } }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        LinkButton("Edit") { go.to(Screen(Place.FORM, task.id)) }
        LinkButton("Details") { go.to(Screen(Place.TASK, task.id)) }
        if (!done && task.behaviour != Behaviour.ONCE) {
            LinkButton("Done earlier") { go.to(Screen(Place.TASK, task.id, doneEarlier = true)) }
        }
    }
}

/** Edit and delete, under a row on the page of all tasks. */
@Composable
fun ManageTask(model: TodoModel, view: TaskView, go: Go) {
    val id = view.task.id
    var deleting by rememberSaveable(id) { mutableStateOf(false) }
    if (view.task.fixedDate) Hint("Fixed date")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PlainButton("Edit", Modifier.weight(1f)) { go.to(Screen(Place.FORM, id)) }
        PlainButton("Delete", Modifier.weight(1f), palette.late) { deleting = true }
    }
    LinkButton("Details") { go.to(Screen(Place.TASK, id)) }
    if (deleting) {
        ConfirmDelete(view.task.title, onNo = { deleting = false }) {
            deleting = false
            model.delete(id)
        }
    }
}

/** The week to move a task to, with a dot on days that have something due, and any other date. */
@Composable
fun MoveTo(model: TodoModel, view: TaskView, onPick: (LocalDate) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val shape = RoundedCornerShape(Corner)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (choice in model.overview.nextDays) {
            Column(
                Modifier
                    .weight(1f)
                    .clip(shape)
                    .background(palette.paper)
                    .border(1.dp, palette.line, shape)
                    .clickable(role = Role.Button) { onPick(choice.day) }
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(choice.day.weekdayName, fontSize = 13.sp, lineHeight = 16.sp)
                Text("${choice.day.dayOfMonth}", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Box(
                    Modifier
                        .size(6.dp)
                        .background(if (choice.tasks > 0) palette.ink else Color.Transparent, CircleShape)
                        .semantics { contentDescription = "${choice.tasks} due" },
                )
            }
        }
    }
    PlainButton("Other date", Modifier.fillMaxWidth()) { picking = true }
    if (picking) {
        val today = model.overview.today
        PickDate(
            start = view.dueDay?.takeIf { it >= today },
            allowed = { it >= today },
            onClose = { picking = false },
        ) {
            picking = false
            onPick(it)
        }
    }
}
