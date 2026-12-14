package dev.vlad.receipts

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val seriesFormat = DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm", Locale.forLanguageTag("ru"))
private val ReceiptSeries.date get() = Instant.ofEpochMilli(created).atZone(ZoneId.systemDefault()).format(seriesFormat)
private val ReceiptSeries.mode get() = if (auto) "Автофото" else "Ручной режим"

@Composable
fun SeriesList(groups: List<ReceiptSeries>, open: (ReceiptSeries) -> Unit) {
    if (groups.isEmpty()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(92.dp).background(Leaf, RoundedCornerShape(28.dp)), Alignment.Center) {
                Glyph(Symbol.Stack, Modifier.size(48.dp), Pine)
            }
            Spacer(Modifier.height(20.dp))
            Text("Пока нет серий", fontSize = 23.sp, fontWeight = FontWeight.Bold)
            Text("Снимите один или несколько чеков и нажмите галочку в углу камеры.",
                Modifier.padding(12.dp).widthIn(max = 300.dp), color = Muted, textAlign = TextAlign.Center)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 12.dp)) {
        items(groups, key = { it.id }) { series ->
            Surface(onClick = { open(series) }, shape = RoundedCornerShape(20.dp), color = Color.White) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.widthIn(min = 54.dp).background(Leaf, RoundedCornerShape(15.dp))
                        .padding(9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Glyph(Symbol.Stack, Modifier.size(21.dp), Pine)
                        Text("${series.items.size} PDF", fontSize = 12.sp, color = Pine, fontWeight = FontWeight.Bold)
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(series.title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(series.date, fontSize = 14.sp, color = Muted)
                        Text(series.mode, fontSize = 14.sp, color = Pine)
                    }
                    Glyph(Symbol.Forward, Modifier.size(20.dp), Muted)
                }
            }
        }
    }
}

@Composable
fun SeriesDetailScreen(model: ReceiptsModel, id: String) {
    val series = model.series.firstOrNull { it.id == id }
    if (series == null) {
        Column {
            Header("Серия чеков", model::back)
            Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        }
        return
    }
    var rename by remember(id) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Header("Серия чеков", model::back) {
            RoundAction(Symbol.Edit, "Переименовать серию", { rename = true }, background = Leaf)
        }
        Column(Modifier.weight(1f).padding(horizontal = 20.dp)) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp),
                contentPadding = PaddingValues(vertical = 10.dp)) {
                item {
                    Column(Modifier.fillMaxWidth().background(Pine, RoundedCornerShape(22.dp)).padding(20.dp)) {
                        Text(series.date, color = Leaf, fontSize = 14.sp)
                        Text(series.title, Modifier.padding(vertical = 6.dp), color = Color.White,
                            fontSize = 23.sp, fontWeight = FontWeight.Bold)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Glyph(Symbol.Stack, Modifier.size(19.dp), Mint)
                            Spacer(Modifier.width(8.dp))
                            Text("${series.items.size} PDF   ·   ${series.mode}", color = Mint,
                                fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                itemsIndexed(series.items, key = { _, item -> item.id }) { index, item ->
                    SeriesRow(model, series, item, index + 1)
                }
            }
            Spacer(Modifier.height(6.dp))
            Primary("Продолжить серию", Symbol.Scan) { model.resumeSeries(series) }
            Spacer(Modifier.height(14.dp))
        }
    }
    if (rename) NameDialog("Название серии", series.title, { rename = false }) {
        model.rename(series, null, it)
    }
}

@Composable
private fun SeriesRow(model: ReceiptsModel, series: ReceiptSeries, item: SeriesItem, number: Int) {
    val title = item.label.ifBlank { "Чек №$number" }
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(18.dp), color = Color.White) {
        Row(Modifier.fillMaxWidth().clickable { model.open(item.receipt) }.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).background(Leaf, RoundedCornerShape(14.dp)), Alignment.Center) {
                Text("PDF", color = Pine, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(Formatter.formatShortFileSize(LocalContext.current, item.receipt.bytes),
                    color = Muted, fontSize = 14.sp)
            }
            Box {
                RoundAction(Symbol.More, "Действия с чеком №$number", { menu = true }, background = Paper)
                DropdownMenu(menu, { menu = false }, containerColor = Color.White) {
                    DropdownMenuItem(text = { Text("Переименовать") }, leadingIcon = { Glyph(Symbol.Edit) },
                        onClick = { menu = false; rename = true })
                    DropdownMenuItem(text = { Text("Переснять") }, leadingIcon = { Glyph(Symbol.Scan) },
                        onClick = { menu = false; model.resumeSeries(series, item) })
                    DropdownMenuItem(text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Glyph(Symbol.Delete, color = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; deleting = true })
                }
            }
        }
    }
    if (rename) NameDialog("Название чека", title, { rename = false }) { model.rename(series, item, it) }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("Удалить «$title»?") },
        text = { Text("PDF будет удалён с телефона без возможности восстановления." +
            if (series.items.size == 1) " Это последний чек, поэтому серия тоже исчезнет." else "") },
        confirmButton = {
            TextButton({ deleting = false; model.delete(series, item) }) {
                Text("Удалить", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton({ deleting = false }) { Text("Отмена") } }
    )
}

@Composable
private fun NameDialog(title: String, original: String, close: () -> Unit, save: (String) -> Unit) {
    var value by remember { mutableStateOf(original) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { OutlinedTextField(value, { if (it.length <= 60) value = it }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), label = { Text("Название") }) },
        confirmButton = {
            TextButton({ save(value.trim()); close() }, enabled = value.isNotBlank()) { Text("Сохранить") }
        },
        dismissButton = { TextButton(close) { Text("Отмена") } }
    )
}
