package dev.vlad.receipts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Paper = Color(0xFFF7F8F3)
val Ink = Color(0xFF142D26)
val Pine = Color(0xFF125844)
val Muted = Color(0xFF596D65)
val Mint = Color(0xFFC5F68F)
val Leaf = Color(0xFFE2EFE5)
val Night = Color(0xFF11231E)
val FailureRed = Color(0xFFFF4949)
val SuccessGreen = Color(0xFF18CF69)

val ReceiptColors = lightColorScheme(
    primary = Pine, onPrimary = Color.White, surface = Paper, background = Paper,
    onSurface = Ink, onBackground = Ink, onSurfaceVariant = Muted, surfaceContainerHigh = Color.White
)

enum class Symbol(val path: String) {
    Client("M16 8a4 4 0 1 1 -8 0a4 4 0 1 1 8 0M4 21V19Q4 14 12 14Q20 14 20 19V21"),
    Plus("M5 12H19M12 5V19"),
    Upload("M12 16V3M6 9L12 3L18 9M4 15V19Q4 21 6 21H18Q20 21 20 19V15"),
    Mail("M4 5H20Q22 5 22 7V17Q22 19 20 19H4Q2 19 2 17V7Q2 5 4 5ZM3 6L12 13L21 6"),
    Stack("M12 3L2 8L12 13L22 8ZM2 12L12 17L22 12M2 16L12 21L22 16"),
    Edit("M4 16L16 4Q17.5 2.5 19 4L20 5Q21.5 6.5 20 8L8 20L3 21ZM14 6L18 10"),
    More("M5 12h.6M11.7 12h.6M18.4 12h.6"),
    Delete("M3 6H21M9 6V3H15V6M5 6L6 21H18L19 6M10 10V17M14 10V17"),
    Scan("M3 8V5Q3 3 5 3H8M16 3H19Q21 3 21 5V8M21 16V19Q21 21 19 21H16M8 21H5Q3 21 3 19V16M2 12H22M8 8H16M8 16H13"),
    Photo("M5 3H19Q21 3 21 5V19Q21 21 19 21H5Q3 21 3 19V5Q3 3 5 3ZM3 17L9 11L13 15L16 12L21 17M15 7.5a1 1 0 1 0 2 0a1 1 0 1 0 -2 0"),
    Info("M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0 -20M12 11V16M12 7.5V7.6"),
    Back("M20 12H4M11 5L4 12L11 19"),
    Close("M6 6L18 18M6 18L18 6"),
    Forward("M10 6L16 12L10 18"),
    Save("M12 2V15M7 10L12 15L17 10M4 16V19Q4 21 6 21H18Q20 21 20 19V16"),
    Check("M4 12L10 18L20 6"),
    Rotate("M3 4V10H9M3 10C5 -1 21 1 21 12C21 22 8 24 4 16"),
    Flash("M13 1L4 14H11L10 23L20 10H13Z"),
    Open("M14 3H21V10M21 3L11 13M10 5H5Q3 5 3 7V19Q3 21 5 21H17Q19 21 19 19V14")
}

@Composable
fun Glyph(symbol: Symbol, modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    val path = remember(symbol) { PathParser().parsePathString(symbol.path).toPath() }
    Canvas(modifier.size(24.dp)) {
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            drawPath(path, color, style = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
fun RoundAction(
    symbol: Symbol, description: String, onClick: () -> Unit,
    background: Color = Color.White, tint: Color = Pine
) {
    IconButton(onClick, Modifier.size(48.dp).clip(CircleShape).background(background)
        .semantics { contentDescription = description }) {
        Glyph(symbol, color = tint)
    }
}

@Composable
fun Primary(label: String, symbol: Symbol, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 60.dp), shape = RoundedCornerShape(20.dp)) {
        Glyph(symbol)
        Spacer(Modifier.width(10.dp))
        Text(label, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
    }
}

@Composable
fun Secondary(label: String, onClick: () -> Unit, symbol: Symbol? = null) {
    TextButton(onClick, Modifier.fillMaxWidth().heightIn(min = 51.dp)) {
        if (symbol != null) {
            Glyph(symbol, Modifier.size(21.dp))
            Spacer(Modifier.width(9.dp))
        }
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun Header(title: String, onBack: () -> Unit, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RoundAction(Symbol.Back, stringResource(R.string.back), onBack)
        Text(title, Modifier.weight(1f).padding(horizontal = 14.dp), fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        action()
    }
}

@Composable
internal fun receiptCount(count: Int): String = pluralStringResource(R.plurals.receipt_count, count, count)
