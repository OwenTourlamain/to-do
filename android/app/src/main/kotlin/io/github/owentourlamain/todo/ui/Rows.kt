package io.github.owentourlamain.todo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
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
import io.github.owentourlamain.todo.core.TaskStatus
import io.github.owentourlamain.todo.core.TaskView
import io.github.owentourlamain.todo.core.weekdayName
import java.time.LocalDate

/**
 * A task in a list. It opens to show what can be done with it, so nothing is marked done by a
 * stray tap.
 */
@Composable
fun TaskRow(
    model: TodoModel,
    view: TaskView,
    open: Boolean,
    go: Go,
    big: Boolean = false,
    quietLabel: Boolean = false,
    line: Boolean = true,
    onOpen: (Boolean) -> Unit,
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
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    view.task.title,
                    color = if (view.task.status == TaskStatus.DONE) palette.quiet else palette.ink,
                    fontSize = if (big) 18.sp else 16.sp,
                    fontWeight = if (big) FontWeight.SemiBold else FontWeight.Normal,
                )
                Under(view)
            }
            if (view.label != null && view.task.status != TaskStatus.DONE) DueLabel(view, quietLabel)
        }
        if (open) {
            Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp), Arrangement.spacedBy(12.dp)) {
                OpenTask(model, view, go, onDone = { onOpen(false) })
            }
        }
    }
    if (line && !open) HorizontalDivider(Modifier.padding(horizontal = 8.dp), color = palette.line)
}

/** The small line under a title: what it waits for, or how it repeats. */
@Composable
private fun Under(view: TaskView) {
    val often = view.often
    val waiting = view.waiting
    if (waiting != null) {
        Hint(waiting)
    } else if (often != null || view.task.fixedDate) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (view.task.fixedDate) LineIcon(Icons.Fixed, 14.dp, palette.fixed)
            if (often != null) {
                val routine = view.task.behaviour == Behaviour.HABIT
                LineIcon(if (routine) Icons.Routine else Icons.Repeat, 14.dp, if (routine) palette.accent else palette.quiet)
            }
            val text = often ?: "Fixed date"
            Hint(text, Modifier.semantics { if (view.task.fixedDate && often != null) contentDescription = "Fixed date, $often" })
        }
    }
}

/** How late, when it is due, or when it was last done. */
@Composable
fun DueLabel(view: TaskView, quiet: Boolean = false) {
    val shape = RoundedCornerShape(6.dp)
    val fixed = view.task.fixedDate
    val (box, color) = when {
        view.overdue -> Modifier.background(palette.lateFill, shape).padding(horizontal = 8.dp, vertical = 3.dp) to palette.onLate
        fixed -> Modifier.border(1.5.dp, palette.fixed, shape).padding(horizontal = 8.dp, vertical = 3.dp) to palette.fixed
        else -> Modifier to if (quiet) palette.quiet else palette.ink
    }
    Text(
        view.label.orEmpty(),
        Modifier.widthIn(max = 160.dp).then(box),
        color = color,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.End,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpenTask(model: TodoModel, view: TaskView, go: Go, onDone: () -> Unit) {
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
