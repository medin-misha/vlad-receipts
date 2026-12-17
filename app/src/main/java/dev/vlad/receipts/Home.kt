package dev.vlad.receipts

import android.text.format.Formatter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val dayFormat = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)
private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")
private val Receipt.dateTime get() = Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault())

@Composable
fun Home(model: ReceiptsModel, choosePhoto: () -> Unit) {
    var showInfo by remember { mutableStateOf(false) }
    val store = rememberClientStore()
    Column(Modifier.fillMaxSize().padding(horizontal = 22.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.my_receipts), Modifier.weight(1f), fontSize = 32.sp, fontWeight = FontWeight.Bold,
                letterSpacing = (-1).sp)
            TextButton(onClick = { model.server.open() }) { Text(stringResource(R.string.server)) }
            RoundAction(Symbol.Info, stringResource(R.string.scanner_info), { showInfo = true }, background = Leaf)
        }
        val showSeries = model.screen == Screen.SeriesList
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .background(Leaf, RoundedCornerShape(18.dp)).padding(4.dp).selectableGroup()) {
            listOf(Screen.Home to R.string.all_receipts, Screen.SeriesList to R.string.batches,
                Screen.Clients to R.string.clients).forEach { (tab, label) ->
                val selected = model.screen == tab
                Box(Modifier.weight(1f).clip(RoundedCornerShape(15.dp))
                    .background(if (selected) Pine else Color.Transparent)
                    .selectable(selected, role = Role.Tab) {
                        when (tab) {
                            Screen.SeriesList -> model.showSeries()
                            Screen.Clients -> model.showClients()
                            else -> model.back()
                        }
                    }.heightIn(min = 46.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(label), textAlign = TextAlign.Center, fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold, color = if (selected) Color.White else Pine)
                }
            }
        }
        if (model.screen == Screen.Clients) {
            ClientsTab(store)
            Spacer(Modifier.height(10.dp))
            return@Column
        }
        ClientPicker(store, store.directory.selected) { client ->
            store.update(store.directory.select(client.id))
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val receipts = model.receipts
            when {
                receipts == null -> CircularProgressIndicator()
                showSeries -> SeriesList(model.series, model::showSeries)
                receipts.isEmpty() -> EmptyArchive()
                else -> Archive(receipts, model.series, model::open)
            }
        }
        Spacer(Modifier.height(14.dp))
        Primary(if (showSeries) stringResource(R.string.new_batch) else stringResource(R.string.scan_receipt), Symbol.Scan, model::camera)
        if (!showSeries) {
            Spacer(Modifier.height(4.dp))
            Secondary(stringResource(R.string.choose_photo), choosePhoto, Symbol.Photo)
        }
        Spacer(Modifier.height(10.dp))
    }
    if (showInfo) {
        AlertDialog(
            onDismissRequest = { showInfo = false },
            title = { Text(stringResource(R.string.how_to_scan)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.app_version, BuildConfig.VERSION_NAME),
                        modifier = Modifier.padding(bottom = 12.dp), fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.scan_guide))
                }
            },
            confirmButton = { TextButton({ showInfo = false }) { Text(stringResource(R.string.got_it)) } }
        )
    }
}

@Composable
private fun EmptyArchive() {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        ReceiptDrawing()
        Spacer(Modifier.height(28.dp))
        Text(stringResource(R.string.empty_receipts), fontSize = 23.sp, fontWeight = FontWeight.Bold,
            letterSpacing = (-0.5).sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.empty_receipts_hint),
            Modifier.widthIn(max = 316.dp), color = Muted, fontSize = 16.sp,
            lineHeight = 23.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Archive(receipts: List<Receipt>, series: List<ReceiptSeries>, open: (Receipt) -> Unit) {
    val labels = remember(series) {
        series.flatMap { it.items }.filter { it.label.isNotBlank() }.associate { it.receipt.uri to it.label }
    }
    val today = LocalDate.now()
    val days = receipts.groupBy { it.dateTime.toLocalDate() }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        days.forEach { (day, rows) ->
            item {
                val label = when (day) {
                    today -> stringResource(R.string.today)
                    today.minusDays(1) -> stringResource(R.string.yesterday)
                    else -> day.format(dayFormat)
                }
                Text(label, Modifier.padding(top = 15.dp, bottom = 3.dp), color = Muted,
                    fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            }
            items(rows, key = { it.uri.toString() }) { receipt ->
                Surface(shape = RoundedCornerShape(20.dp), color = Color.White) {
                    Row(Modifier.fillMaxWidth().clickable { open(receipt) }.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(50.dp).background(Leaf, RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center) {
                            Text(stringResource(if (receipt.isPhoto) R.string.jpg else R.string.pdf), color = Pine, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            Text(labels[receipt.uri] ?: stringResource(R.string.receipt_at, receipt.dateTime.format(timeFormat)),
                                fontWeight = FontWeight.SemiBold, color = Ink, fontSize = 17.sp,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(Formatter.formatShortFileSize(LocalContext.current, receipt.bytes),
                                fontSize = 14.sp, color = Muted)
                        }
                        Glyph(Symbol.Forward, Modifier.size(20.dp), Muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReceiptDrawing() {
    Canvas(Modifier.size(236.dp, 208.dp)) {
        scale(size.width / 236f, pivot = Offset.Zero) {
            drawCircle(Color(0xFFE2EFDF), 98f, Offset(118f, 104f))
            val round = Stroke(4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            repeat(4) { quadrant ->
                val x = if (quadrant % 2 == 0) 1f else -1f
                val y = if (quadrant < 2) 1f else -1f
                scale(x, y, Offset(118f, 104f)) {
                    drawPath(Path().apply {
                        moveTo(36f, 55f)
                        lineTo(36f, 38f)
                        quadraticTo(36f, 28f, 46f, 28f)
                        lineTo(63f, 28f)
                    }, Pine, style = round)
                }
            }
            rotate(-8f, Offset(118f, 104f)) {
                val slip = Path().apply {
                    moveTo(64f, 180f)
                    lineTo(64f, 36f)
                    quadraticTo(64f, 24f, 76f, 24f)
                    lineTo(160f, 24f)
                    quadraticTo(172f, 24f, 172f, 36f)
                    lineTo(172f, 180f)
                    for (n in 1..12) lineTo(172f - 9 * n, if (n % 2 == 1) 173f else 180f)
                    close()
                }
                translate(2f, 5f) { drawPath(slip, Pine.copy(alpha = .14f)) }
                drawPath(slip, Color.White)
                drawPath(slip, Pine, style = Stroke(2.6f, join = StrokeJoin.Round))
                fun bar(x: Float, y: Float, w: Float, h: Float, color: Color) =
                    drawRoundRect(color, Offset(x, y), Size(w, h), CornerRadius(h / 2))
                bar(93f, 42f, 50f, 7f, Pine)
                for (i in 0..2) {
                    val y = 66f + 14f * i
                    bar(80f, y, if (i == 1) 32f else 44f, 5f, Color(0xFF92AFA2))
                    bar(139f, y, 17f, 5f, Pine)
                }
                for (n in 0..10) bar(80f + 7 * n, 111f, 4f, 2f, Muted)
                var x = 81f
                for (w in listOf(2, 4, 1, 3, 5, 2, 2, 4, 1, 4, 2, 3, 4, 2)) {
                    drawRect(Ink, Offset(x, 129f), Size(w.toFloat(), 22f))
                    x += w + 2.7f
                }
            }
            drawCircle(Pine, 30f, Offset(171f, 149f))
            drawCircle(Mint, 27f, Offset(171f, 149f))
            drawPath(Path().apply {
                moveTo(159f, 149f)
                lineTo(168f, 158f)
                lineTo(184f, 140f)
            }, Pine, style = round)
        }
    }
}
