package io.github.owentourlamain.todo.ui

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.owentourlamain.todo.Notice
import io.github.owentourlamain.todo.TodoModel
import io.github.owentourlamain.todo.core.Behaviour
import java.io.Serializable
import java.util.UUID
import kotlinx.coroutines.delay

enum class Place { TODO, ALL, TIMELINE, PROJECTS, SETTINGS, TASK, FORM }

/** A place in the app, and the task it is about. Serializable, so that Android can bring it back. */
data class Screen(
    val place: Place,
    val task: UUID? = null, // none on the form for a new one
    val project: Boolean = false,
    val doneEarlier: Boolean = false, // open those fields
) : Serializable {
    companion object {
        private const val serialVersionUID = 1L
    }
}

/** Where to go from a screen. */
class Go(val to: (Screen) -> Unit, val back: () -> Unit)

private const val MINUTE = 60_000L

@Composable
fun TodoScreens(model: TodoModel) {
    val dark = isDark(model.theme)
    MatchSystemBars(dark)
    KeepUpToDate(model)
    Look(dark) {
        CompositionLocalProvider(
            LocalContentColor provides palette.ink,
            LocalTextStyle provides LocalTextStyle.current.copy(fontSize = 16.sp, lineHeight = 22.sp),
        ) {
            // The to-do list is always at the bottom of the pile.
            var pile by rememberSaveable { mutableStateOf(arrayListOf(Screen(Place.TODO))) }
            var menu by rememberSaveable { mutableStateOf(false) }
            val shown = pile.last()
            val states = rememberSaveableStateHolder() // where each screen was scrolled to, and what was typed
            fun key(level: Int, screen: Screen) = "$level $screen"
            fun change(to: List<Screen>) {
                model.clearNotice()
                // Forget the screens that are left for good, so that a new form starts empty.
                pile.forEachIndexed { level, screen ->
                    if (to.getOrNull(level) != screen) states.removeState(key(level, screen))
                }
                pile = ArrayList(to)
            }
            val go = Go(
                to = { change(pile + it) },
                back = { if (pile.size > 1) change(pile.dropLast(1)) },
            )
            BackHandler(enabled = pile.size > 1, onBack = go.back)
            LaunchedEffect(model.asked) {
                val asked = Screen(Place.TASK, model.asked ?: return@LaunchedEffect)
                model.asked = null
                menu = false
                if (asked != pile.last()) change(pile + asked)
            }
            Box(Modifier.fillMaxSize().background(palette.paper)) {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), Alignment.TopCenter) {
                    Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                        TopBar(title(shown), onBack = go.back.takeIf { shown.place == Place.TASK }, onMenu = { menu = true })
                        states.SaveableStateProvider(key(pile.lastIndex, shown)) {
                            Content(model, shown, go)
                        }
                    }
                    model.notice?.let { NoticeBar(it, Modifier.align(Alignment.BottomCenter), go) }
                }
                Menu(menu, shown, onClose = { menu = false }) { screen ->
                    menu = false
                    val under = if (screen.place == Place.FORM) pile.drop(1).filter { it.place in LISTS } else emptyList()
                    change((listOf(Screen(Place.TODO)) + under + screen).distinct())
                }
            }
        }
    }
}

private val LISTS = setOf(Place.ALL, Place.TIMELINE, Place.PROJECTS)

@Composable
private fun Content(model: TodoModel, screen: Screen, go: Go) = when (screen.place) {
    Place.TODO -> TodoScreen(model, go)
    Place.ALL -> AllTasksScreen(model, go)
    Place.TIMELINE -> TimelineScreen(model, go)
    Place.PROJECTS -> ProjectsScreen(model, go)
    Place.SETTINGS -> SettingsScreen(model)
    Place.TASK -> TaskScreen(model, screen.task!!, screen.doneEarlier, go)
    Place.FORM -> FormScreen(model, screen, go)
}

private fun title(screen: Screen) = when (screen.place) {
    Place.TODO -> "To do"
    Place.ALL -> "All tasks"
    Place.TIMELINE -> "Timeline"
    Place.PROJECTS -> "Projects"
    Place.SETTINGS -> "Settings"
    Place.TASK -> "Back"
    Place.FORM -> "${if (screen.task == null) "New" else "Edit"} ${if (screen.project) "project" else "task"}"
}

/** Light icons on a dark theme and the other way round, whatever the phone itself is set to. */
@Composable
private fun MatchSystemBars(dark: Boolean) {
    val activity = LocalActivity.current as? ComponentActivity ?: return
    LaunchedEffect(dark) {
        val clear = Color.Transparent.toArgb()
        val style = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
        activity.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
}

@Composable
private fun KeepUpToDate(model: TodoModel) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                model.refresh()
                delay(MINUTE)
            }
        }
    }
}

@Composable
private fun TopBar(title: String, onBack: (() -> Unit)?, onMenu: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(start = Edge, end = Edge - 12.dp, top = 8.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
) {
    if (onBack != null) {
        BarButton(title, Icons.Back, Modifier.padding(end = 12.dp), onBack)
    } else {
        Text(title, Modifier.semantics { heading() }, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    }
    BarButton("Menu", Icons.Menu, Modifier.padding(horizontal = 12.dp), onMenu)
}

@Composable
private fun BarButton(
    text: String,
    image: ImageVector,
    padding: Modifier,
    onClick: () -> Unit,
) = Row(
    Modifier.heightIn(min = Tap).clickable(role = Role.Button, onClick = onClick).then(padding),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    LineIcon(image)
    Text(text, fontWeight = FontWeight.SemiBold)
}

/** Slides in from the right, over everything. */
@Composable
private fun Menu(open: Boolean, shown: Screen, onClose: () -> Unit, onPick: (Screen) -> Unit) {
    BackHandler(enabled = open, onBack = onClose)
    AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)).clickable(
                interactionSource = null,
                indication = null,
                onClickLabel = "Close menu",
                onClick = onClose,
            ),
        )
    }
    Box(Modifier.fillMaxSize(), Alignment.CenterEnd) {
        AnimatedVisibility(open, enter = slideInHorizontally { it }, exit = slideOutHorizontally { it }) {
            val project = shown.place == Place.PROJECTS || shown.project
            Column(
                Modifier
                    .fillMaxHeight()
                    .widthIn(max = 288.dp)
                    .fillMaxWidth(0.85f)
                    .background(palette.panel)
                    // Taps between the links must not reach what is behind.
                    .clickable(interactionSource = null, indication = null, onClick = {})
                    .semantics { paneTitle = "Menu" }
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 8.dp),
            ) {
                BarButton("Close", Icons.Close, Modifier.align(Alignment.End), onClose)
                MainButton(if (project) "New project" else "New task", Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    onPick(Screen(Place.FORM, project = project))
                }
                MenuLink("To do", shown.place == Place.TODO) { onPick(Screen(Place.TODO)) }
                MenuLink("All tasks", shown.place == Place.ALL) { onPick(Screen(Place.ALL)) }
                MenuLink("Timeline", shown.place == Place.TIMELINE) { onPick(Screen(Place.TIMELINE)) }
                MenuLink("Projects", shown.place == Place.PROJECTS) { onPick(Screen(Place.PROJECTS)) }
                MenuLink("Settings", shown.place == Place.SETTINGS) { onPick(Screen(Place.SETTINGS)) }
            }
        }
    }
}

@Composable
private fun MenuLink(text: String, here: Boolean, onClick: () -> Unit) = Box(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick),
    Alignment.CenterStart,
) {
    Text(
        text,
        fontSize = 18.sp,
        color = if (here) palette.accent else palette.ink,
        fontWeight = if (here) FontWeight.Bold else FontWeight.Normal,
        textDecoration = if (here) TextDecoration.Underline else null,
    )
}

/** What the last action did, with a way back. It stays until the next action or screen. */
@Composable
private fun NoticeBar(notice: Notice, modifier: Modifier, go: Go) = Row(
    modifier
        .padding(12.dp)
        .fillMaxWidth()
        .background(palette.ink, RoundedCornerShape(Corner))
        .heightIn(min = 52.dp)
        .padding(start = 16.dp)
        .semantics { liveRegion = LiveRegionMode.Polite },
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(
        notice.text,
        Modifier.weight(1f).padding(vertical = 8.dp),
        color = palette.paper,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
    val undo = notice.undo
    val edit = notice.edit
    if (undo != null) LinkButton("Undo", Modifier.padding(horizontal = 16.dp), palette.paper, undo)
    if (edit != null) {
        LinkButton("Edit", Modifier.padding(horizontal = 16.dp), palette.paper) {
            go.to(Screen(Place.FORM, edit.id, project = edit.behaviour == Behaviour.SOMEDAY))
        }
    }
}
