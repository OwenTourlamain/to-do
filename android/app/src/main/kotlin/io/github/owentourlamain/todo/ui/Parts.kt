package io.github.owentourlamain.todo.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/** Line icons, the same as the web app's. */
object Icons {
    val Repeat = icon("M3.6 12.2A10.6 10.6 0 0 1 23 8.4M24.4 15.8A10.6 10.6 0 0 1 5 19.6M23.6 3.4v5.4h-5.4M4.4 24.6v-5.4h5.4")
    val Routine = icon("M3 14A11 11 0 1 1 25 14A11 11 0 1 1 3 14M14 7.5V14l4.5 3")
    val Fixed = icon("M7.5 12.5h13a2.5 2.5 0 0 1 2.5 2.5v7a2.5 2.5 0 0 1 -2.5 2.5h-13a2.5 2.5 0 0 1 -2.5 -2.5v-7a2.5 2.5 0 0 1 2.5 -2.5M9 12.5V9a5 5 0 0 1 10 0v3.5")
    val Menu = icon("M4 7h20M4 14h20M4 21h20")
    val Calendar = icon("M6.5 6h15a2.5 2.5 0 0 1 2.5 2.5v13a2.5 2.5 0 0 1 -2.5 2.5h-15a2.5 2.5 0 0 1 -2.5 -2.5v-13a2.5 2.5 0 0 1 2.5 -2.5M4 12h20M9.5 3v5M18.5 3v5")
    val Plus = icon("M14 5v18M5 14h18")
    val Close = icon("M6 6l16 16M22 6L6 22")
    val Down = icon("M6 10l8 8l8 -8")
    val Up = icon("M6 18l8 -8l8 8")
    val Back = icon("M12 5l-9 9l9 9M3 14h22")

    private fun icon(path: String) = ImageVector.Builder(
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 28f,
        viewportHeight = 28f,
    ).addPath(
        pathData = addPathNodes(path),
        stroke = SolidColor(Color.Black), // replaced by the tint
        strokeLineWidth = 2.8f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    ).build()
}

@Composable
fun LineIcon(image: ImageVector, size: Dp = 20.dp, color: Color = palette.ink) =
    Icon(image, contentDescription = null, modifier = Modifier.size(size), tint = color)

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(
        text,
        modifier = modifier.padding(top = 24.dp, bottom = 2.dp).semantics { heading() },
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
    )

@Composable
fun Problem(text: String?) {
    if (text != null) Text(text, color = palette.late)
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier = modifier, color = palette.quiet, fontSize = 14.sp, lineHeight = 20.sp)

private val ButtonPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)

@Composable
private fun ButtonText(text: String) =
    Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)

@Composable
fun MainButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) = Button(
    onClick = onClick,
    modifier = modifier.heightIn(min = Tap),
    shape = RoundedCornerShape(Corner),
    contentPadding = ButtonPadding,
) { ButtonText(text) }

@Composable
fun PlainButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) = OutlinedButton(
    onClick = onClick,
    modifier = modifier.heightIn(min = Tap),
    shape = RoundedCornerShape(Corner),
    border = BorderStroke(1.dp, palette.controlLine),
    colors = ButtonDefaults.outlinedButtonColors(contentColor = palette.ink),
    contentPadding = ButtonPadding,
) { ButtonText(text) }

/** One of a few to pick from. */
@Composable
fun Choice(
    text: String,
    picked: Boolean,
    modifier: Modifier = Modifier,
    role: Role = Role.RadioButton,
    padding: Dp = 4.dp,
    onClick: () -> Unit,
) = Box(
    modifier = modifier
        .heightIn(min = Tap)
        .clip(RoundedCornerShape(Corner))
        .background(if (picked) palette.accent else Color.Transparent)
        .border(1.dp, if (picked) palette.accent else palette.controlLine, RoundedCornerShape(Corner))
        .selectable(picked, role = role, onClick = onClick)
        .padding(horizontal = padding, vertical = 6.dp),
    contentAlignment = Alignment.Center,
) {
    Text(
        text,
        color = if (picked) palette.onAccent else palette.ink,
        fontSize = 14.sp,
        fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
        textAlign = TextAlign.Center,
        lineHeight = 18.sp,
    )
}

@Composable
fun LinkButton(text: String, modifier: Modifier = Modifier, color: Color = palette.ink, onClick: () -> Unit) = Box(
    modifier = modifier.heightIn(min = Tap).clickable(role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.CenterStart,
) {
    Text(text, color = color, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline)
}

@Composable
fun Tick(text: String, ticked: Boolean, onChange: (Boolean) -> Unit) = Row(
    modifier = Modifier.heightIn(min = Tap).toggleable(ticked, role = Role.Checkbox, onValueChange = onChange),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Checkbox(ticked, onCheckedChange = null)
    Text(text)
}

/** A text field with its label above it. */
@Composable
fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    placeholder: String = "",
    maxLength: Int = 500,
    lines: Int = 1,
    options: KeyboardOptions = KeyboardOptions.Default,
    after: @Composable () -> Unit = {},
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Label(label)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Input(label, value, onChange, fieldModifier.weight(1f), placeholder, maxLength, lines, options)
        after()
    }
}

@Composable
fun Label(text: String) = Text(text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)

@Composable
fun Input(
    name: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    maxLength: Int = 500,
    lines: Int = 1,
    options: KeyboardOptions = KeyboardOptions.Default,
) = OutlinedTextField(
    value = value,
    onValueChange = { onChange(it.take(maxLength)) },
    modifier = modifier.fillMaxWidth().semantics { contentDescription = name },
    textStyle = LocalTextStyle.current.copy(fontSize = 16.sp),
    placeholder = if (placeholder.isEmpty()) null else ({ Text(placeholder, color = palette.quiet) }),
    singleLine = lines == 1,
    minLines = lines,
    keyboardOptions = options,
    shape = RoundedCornerShape(Corner),
)

/** A line that opens and closes what is under it. */
@Composable
fun Fold(name: String, open: Boolean, modifier: Modifier = Modifier, onToggle: () -> Unit) = Row(
    modifier = modifier.heightIn(min = Tap).clickable(
        onClickLabel = if (open) "Close" else "Open",
        role = Role.Button,
        onClick = onToggle,
    ),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(name, fontWeight = FontWeight.SemiBold)
    LineIcon(if (open) Icons.Up else Icons.Down, size = 14.dp)
}

@Composable
fun Confirm(question: String, yes: String, onNo: () -> Unit, onYes: () -> Unit) = AlertDialog(
    onDismissRequest = onNo,
    text = { Text(question, color = palette.ink, fontSize = 17.sp, lineHeight = 24.sp) },
    confirmButton = { TextButton(onClick = onYes) { Text(yes, color = palette.late, fontWeight = FontWeight.SemiBold) } },
    dismissButton = { TextButton(onClick = onNo) { Text("Cancel", color = palette.ink) } },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickDate(
    start: LocalDate?,
    allowed: (LocalDate) -> Boolean = { true },
    onClose: () -> Unit,
    onPick: (LocalDate) -> Unit,
) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = start?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = allowed(utcDay(utcTimeMillis))
        },
    )
    val picked = state.selectedDateMillis?.let(::utcDay)
    DatePickerDialog(
        onDismissRequest = onClose,
        confirmButton = {
            TextButton(enabled = picked != null, onClick = { picked?.let(onPick) }) { Text("Set") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    ) { DatePicker(state, showModeToggle = false) }
}

private fun utcDay(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickTime(start: LocalTime, onClose: () -> Unit, onPick: (LocalTime) -> Unit) {
    val state = rememberTimePickerState(start.hour, start.minute, is24Hour = true)
    AlertDialog(
        onDismissRequest = onClose,
        text = { TimePicker(state) },
        confirmButton = { TextButton(onClick = { onPick(LocalTime.of(state.hour, state.minute)) }) { Text("Set") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}
