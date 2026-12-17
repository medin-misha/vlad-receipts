package dev.vlad.receipts

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vlad.receipts.AutoShutter.State
import dev.vlad.receipts.AutoShutter.Wait
import java.time.format.DateTimeFormatter
import java.util.Locale

private val sessionTime = DateTimeFormatter.ofPattern("d MMM · HH:mm:ss", Locale.ENGLISH)

@Composable
internal fun SessionLogs(sessions: CameraDebugSessions) {
    val recent = sessions.recent
    if (recent.isEmpty()) {
        if (sessions.current != null) {
            Text(stringResource(R.string.debug_empty), Modifier.padding(12.dp), color = Muted)
        }
        return
    }
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) {
        Text(stringResource(if (expanded) R.string.debug_hide_sessions else R.string.debug_sessions, recent.size))
    }
    if (!expanded) return
    recent.forEach { log ->
        val label = stringResource(if (log === sessions.current) R.string.debug_current_session
            else R.string.debug_session, log.id)
        val copyLabel = stringResource(R.string.debug_copy_session, log.id)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, color = Pine, fontWeight = FontWeight.SemiBold)
                Text(log.started.format(sessionTime), color = Muted, fontSize = 13.sp)
            }
            TextButton(modifier = Modifier.semantics { contentDescription = copyLabel }, onClick = {
                try {
                    val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
                    clipboard.setPrimaryClip(ClipData.newPlainText(label, log.export()))
                    // Android 13 and later show their own copy confirmation.
                    if (Build.VERSION.SDK_INT < 33) {
                        Toast.makeText(context, R.string.debug_copied, Toast.LENGTH_SHORT).show()
                    }
                } catch (_: RuntimeException) {
                    Toast.makeText(context, R.string.debug_copy_failed, Toast.LENGTH_SHORT).show()
                }
            }) { Text(stringResource(R.string.debug_copy)) }
        }
    }
}

private fun State.label() = when (this) {
    State.SEARCHING -> R.string.debug_search
    State.REPOSITION -> R.string.debug_edges
    State.STEADY -> R.string.debug_motion
    State.FOCUSING -> R.string.debug_focus
    State.EXPOSURE -> R.string.debug_light
    State.CAPTURE -> R.string.debug_shot
    State.WAITING -> R.string.debug_wait
    State.REMOVED -> R.string.debug_removed
}

private fun CameraDiagnostics.reason() = when {
    detection == Detection.CLIPPED -> R.string.debug_clipped
    history.last() == State.WAITING -> R.string.debug_unchanged
    history.last() == State.CAPTURE -> R.string.debug_ready
    detection == Detection.PAPER -> R.string.debug_no_print
    detection == Detection.NONE -> R.string.debug_no_paper
    wait == Wait.TIMEOUT -> R.string.debug_timeout
    wait == Wait.LIGHT -> R.string.debug_sampling
    wait == Wait.LIGHT_LOCK -> R.string.debug_lock
    wait == Wait.SETTLING -> R.string.debug_still
    wait == Wait.OUTLINE -> R.string.debug_outline
    wait == Wait.MOTION -> R.string.debug_compare
    lensBusy -> R.string.debug_lens
    pass == FocusPass.CONTINUOUS -> R.string.debug_continuous
    pass == FocusPass.RETRY -> R.string.debug_retry
    pass == FocusPass.SEARCH -> R.string.debug_probe
    else -> R.string.debug_meter
}

@Composable
internal fun CameraDebugOverlay(snapshot: androidx.compose.runtime.State<CameraDiagnostics?>) {
    val frame = snapshot.value ?: return
    val accent = when (frame.detection) {
        Detection.PRINT -> Mint
        Detection.CLIPPED -> Color(0xFFFF7777)
        else -> Color(0xFFFFCE68)
    }
    Canvas(Modifier.fillMaxSize()) {
        fun map(point: FocusTarget): Offset {
            val p = frame.viewport.map(point, size.width, size.height)
            return Offset(p.x, p.y)
        }
        frame.box?.let { box ->
            val a = map(frame.viewport.corner(box.left, box.top))
            val b = map(frame.viewport.corner(box.right, box.bottom))
            // Keep the stroke visible even when the candidate touches the viewport.
            val inset = 2.dp.toPx()
            val x = minOf(a.x, b.x).coerceAtLeast(inset)
            val y = minOf(a.y, b.y).coerceAtLeast(inset)
            val w = maxOf(a.x, b.x).coerceAtMost(size.width - inset) - x
            val h = maxOf(a.y, b.y).coerceAtMost(size.height - inset) - y
            if (w > 0 && h > 0) {
                val origin = Offset(x, y)
                val extent = Size(w, h)
                drawRect(Color.Black.copy(.65f), origin, extent, style = Stroke(4.dp.toPx()))
                drawRect(accent, origin, extent, style = Stroke(2.dp.toPx()))
            }
        }
        frame.target?.let {
            val center = map(it)
            drawCircle(Color.Black.copy(.7f), 11.dp.toPx(), center, style = Stroke(4.dp.toPx()))
            drawCircle(Color.Cyan, 11.dp.toPx(), center, style = Stroke(2.dp.toPx()))
            drawCircle(Color.Cyan, 2.dp.toPx(), center)
        }
    }

    var compact by remember { mutableStateOf(false) }
    val labels = frame.history.map { stringResource(it.label()) }
    Column(Modifier.safeDrawingPadding().padding(start = 16.dp, top = 72.dp, end = 16.dp)
        .widthIn(max = 314.dp).fillMaxWidth().background(Color.Black.copy(.78f), RoundedCornerShape(12.dp))
        .clickable(onClickLabel = stringResource(if (compact) R.string.debug_expand else R.string.debug_hide)) {
            compact = !compact
        }.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(stringResource(R.string.debug_stage, labels.last(), frame.elapsedMs / 1000f, frame.focusSteps),
            color = accent, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold)
        if (!compact) {
            Text(stringResource(frame.reason()), color = Color.White, fontSize = 13.sp, lineHeight = 18.sp)
            val paper = stringResource(when (frame.detection) {
                Detection.PRINT -> R.string.debug_print
                Detection.CLIPPED -> R.string.debug_cut
                Detection.PAPER -> R.string.debug_paper
                Detection.NONE -> R.string.debug_absent
                Detection.FULL_FRAME -> R.string.debug_full
            })
            val light = if (frame.light >= 0) frame.light.toString() else stringResource(R.string.debug_unknown)
            Text(stringResource(R.string.debug_reading, paper, light),
                color = Leaf, fontSize = 12.sp, lineHeight = 17.sp)
            frame.lastReset?.let { reset ->
                val reason = stringResource(when (reset) {
                    FocusReset.EDGE -> R.string.debug_cut
                    FocusReset.PRINT_LOST -> R.string.debug_lost
                    FocusReset.OUTLINE -> R.string.debug_outline
                    FocusReset.MOTION -> R.string.debug_moved
                    FocusReset.TIMEOUT -> R.string.debug_expired
                    FocusReset.GAP -> R.string.debug_gap
                    FocusReset.RETRY -> R.string.debug_refocus
                })
                Text(stringResource(R.string.debug_reset, reason), color = Color(0xFFFFCE68),
                    fontSize = 12.sp, lineHeight = 17.sp)
            }
            if (labels.size > 1) Text(labels.joinToString(stringResource(R.string.debug_arrow)),
                color = Color.White, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
}
