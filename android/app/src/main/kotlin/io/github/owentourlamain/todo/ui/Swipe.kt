package io.github.owentourlamain.todo.ui

import androidx.compose.animation.core.animate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private const val FAR_ENOUGH = 0.4f // of the row's width. Any less, and the row springs back

/** A row that slides to the right, over green. Letting go of it far enough along calls `onSwiped`. */
@Composable
fun SwipeRow(enabled: Boolean, onStart: () -> Unit, onSwiped: () -> Unit, content: @Composable () -> Unit) {
    var width by remember { mutableIntStateOf(0) }
    var shift by remember { mutableFloatStateOf(0f) }
    val haptics = LocalHapticFeedback.current
    val drag = rememberDraggableState { delta ->
        val before = shift
        shift = (shift + delta).coerceIn(0f, width.toFloat())
        val line = width * FAR_ENOUGH
        if (before < line && shift >= line) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
    }
    Box(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { width = it.width }
            .clipToBounds()
            .then(if (shift > 0) Modifier.background(palette.doneFill) else Modifier)
            .draggable(
                drag,
                Orientation.Horizontal,
                enabled = enabled,
                onDragStarted = { onStart() },
                onDragStopped = {
                    if (width > 0 && shift >= width * FAR_ENOUGH) onSwiped() else animate(shift, 0f) { value, _ -> shift = value }
                },
            ),
    ) {
        if (shift > 0) {
            Box(Modifier.matchParentSize().padding(start = 24.dp), Alignment.CenterStart) {
                LineIcon(Icons.Tick, 28.dp, palette.onDoneFill)
            }
        }
        Box(Modifier.offset { IntOffset(shift.roundToInt(), 0) }.background(palette.paper)) { content() }
    }
}

/** What a row turns into once it is swiped: nothing is done until the button is pressed. */
@Composable
fun CompleteRow(title: String, onCancel: () -> Unit, onComplete: () -> Unit) {
    var moved by remember { mutableFloatStateOf(0f) }
    val drag = rememberDraggableState { moved += it }
    Column(
        Modifier
            .fillMaxWidth()
            .background(palette.doneFill)
            .draggable(
                drag,
                Orientation.Horizontal,
                onDragStarted = { moved = 0f },
                onDragStopped = { if (moved < 0) onCancel() },
            )
            .padding(horizontal = Edge)
            .padding(top = 8.dp, bottom = 12.dp),
        Arrangement.spacedBy(6.dp),
    ) {
        Text(
            title,
            color = palette.onDoneFill,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onComplete,
                modifier = Modifier.weight(1f).heightIn(min = Tap),
                shape = RoundedCornerShape(Corner),
                colors = ButtonDefaults.buttonColors(palette.done, palette.onDone),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                LineIcon(Icons.Tick, color = palette.onDone)
                Text("Complete", Modifier.padding(start = 8.dp), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedIconButton(
                onClick = onCancel,
                modifier = Modifier.size(Tap),
                shape = RoundedCornerShape(Corner),
                border = BorderStroke(1.dp, palette.onDoneFill),
            ) { Icon(Icons.Close, contentDescription = "Cancel", Modifier.size(20.dp), tint = palette.onDoneFill) }
        }
    }
}
