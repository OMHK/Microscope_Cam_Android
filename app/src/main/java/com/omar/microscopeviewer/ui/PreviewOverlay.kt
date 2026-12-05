package com.omar.microscopeviewer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omar.microscopeviewer.camera.Resolution
import com.omar.microscopeviewer.settings.GridLabels
import com.omar.microscopeviewer.settings.OverlayColor
import com.omar.microscopeviewer.settings.OverlayStyle
import kotlin.math.roundToInt

private const val FINE_ROWS = 8

private class Grid(val columns: Int, val rows: Int)

// Fine grid cells are as near square as the picture allows while filling it
// exactly. An even number of columns keeps a line through the centre.
private fun gridFor(style: OverlayStyle, aspect: Float): Grid? = when (style) {
    OverlayStyle.Thirds -> Grid(3, 3)
    OverlayStyle.FineGrid -> Grid(maxOf(1, (FINE_ROWS * aspect / 2f).roundToInt()) * 2, FINE_ROWS)
    OverlayStyle.Off, OverlayStyle.Crosshair -> null
}

/**
 * Crosshair or grid drawn over the picture. It isn't saved into captures. A
 * plain overlay sits still on the screen, for centring work. A grid with
 * coordinates belongs to the picture instead: it follows pinch zoom ([zoom],
 * [pan]), so that "C4" stays the same spot.
 */
@Composable
fun PreviewOverlay(
    style: OverlayStyle,
    color: OverlayColor,
    labels: GridLabels,
    video: Resolution,
    zoom: Float,
    pan: Offset,
    modifier: Modifier = Modifier
) {
    val measurer = rememberTextMeasurer()
    Canvas(modifier = modifier) {
        // The preview keeps the video's shape, centred in the space it has.
        val aspect = video.width.toFloat() / video.height
        val fitted = if (size.width / size.height > aspect) {
            Size(size.height * aspect, size.height)
        } else {
            Size(size.width, size.width / aspect)
        }
        val grid = gridFor(style, aspect)
        val labelled = grid != null && labels != GridLabels.Off
        val shown = if (labelled) fitted * zoom else fitted
        val middle = Offset(size.width / 2f, size.height / 2f) + if (labelled) pan else Offset.Zero
        val picture = Rect(middle - Offset(shown.width / 2f, shown.height / 2f), shown)
        val tint = Color(color.argb)

        clipRect {
            if (style == OverlayStyle.Crosshair) drawCrosshair(picture, tint)
            if (grid != null) {
                for (i in 1 until grid.columns) {
                    val x = picture.left + picture.width * i / grid.columns
                    outlinedLine(Offset(x, picture.top), Offset(x, picture.bottom), tint)
                }
                for (i in 1 until grid.rows) {
                    val y = picture.top + picture.height * i / grid.rows
                    outlinedLine(Offset(picture.left, y), Offset(picture.right, y), tint)
                }
            }
            if (grid != null && labelled) {
                val textStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold)
                fun layout(text: String) = measurer.measure(AnnotatedString(text), textStyle)
                fun letter(i: Int) = ('A' + i).toString()
                fun number(i: Int) = (i + 1).toString()
                val lettersAcross = labels == GridLabels.LettersAcross
                val across = List(grid.columns) { layout(if (lettersAcross) letter(it) else number(it)) }
                val down = List(grid.rows) { layout(if (lettersAcross) number(it) else letter(it)) }

                // Along the top and left of the picture, or of the screen once
                // those edges are zoomed out of sight.
                val left = maxOf(picture.left, 0f)
                val top = maxOf(picture.top, 0f)
                val margin = 3.dp.toPx()
                // The corner is left clear so the two sets don't collide.
                val gutterWidth = down.maxOf { it.size.width } + 3 * margin
                val gutterHeight = across.maxOf { it.size.height } + 2 * margin

                across.forEachIndexed { i, text ->
                    val cell = picture.width / grid.columns
                    val from = maxOf(picture.left + cell * i, left + gutterWidth)
                    val to = minOf(picture.left + cell * (i + 1), size.width)
                    if (to - from >= text.size.width + margin) {
                        tag(text, Offset((from + to - text.size.width) / 2f, top + margin), tint)
                    }
                }
                down.forEachIndexed { i, text ->
                    val cell = picture.height / grid.rows
                    val from = maxOf(picture.top + cell * i, top + gutterHeight)
                    val to = minOf(picture.top + cell * (i + 1), size.height)
                    if (to - from >= text.size.height) {
                        tag(text, Offset(left + 2 * margin, (from + to - text.size.height) / 2f), tint)
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawCrosshair(picture: Rect, tint: Color) {
    val centre = picture.center
    // Open in the middle, so the target itself stays visible.
    val gap = 12.dp.toPx()
    val dot = 2.dp.toPx()
    outlinedLine(Offset(picture.left, centre.y), Offset(centre.x - gap, centre.y), tint)
    outlinedLine(Offset(centre.x + gap, centre.y), Offset(picture.right, centre.y), tint)
    outlinedLine(Offset(centre.x, picture.top), Offset(centre.x, centre.y - gap), tint)
    outlinedLine(Offset(centre.x, centre.y + gap), Offset(centre.x, picture.bottom), tint)
    outlinedLine(Offset(centre.x - dot, centre.y), Offset(centre.x + dot, centre.y), tint)
}

// A dark edge keeps the line visible on bright solder and dark boards alike.
private fun DrawScope.outlinedLine(from: Offset, to: Offset, color: Color) {
    drawLine(Color.Black.copy(alpha = 0.5f), from, to, strokeWidth = 3.dp.toPx())
    drawLine(color, from, to, strokeWidth = 1.2.dp.toPx())
}

private fun DrawScope.tag(text: TextLayoutResult, at: Offset, color: Color) {
    val pad = 3.dp.toPx()
    drawRoundRect(
        color = Color.Black.copy(alpha = 0.6f),
        topLeft = at - Offset(pad, 0f),
        size = Size(text.size.width + 2 * pad, text.size.height.toFloat()),
        cornerRadius = CornerRadius(pad)
    )
    drawText(text, color = color, topLeft = at)
}
