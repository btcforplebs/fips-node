package com.havenapp.fipsnode.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * The few line glyphs the app needs, drawn here so every one has the same
 * stroke and takes the tint it is given (one color, never multicolor).
 */
object Glyphs {
    private fun line(name: String, width: Float = 2f, draw: PathBuilder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.White), strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = draw,
            )
        }.build()

    /** The power mark: an open ring with a bar. */
    val Power = line("power", 2.2f) {
        moveTo(12f, 3f); lineTo(12f, 12f)
        moveTo(7.05f, 7.05f)
        arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = false, x1 = 16.95f, y1 = 7.05f)
    }

    val ChevronRight = line("chevron.right") { moveTo(9f, 5f); lineTo(16f, 12f); lineTo(9f, 19f) }

    val Back = line("back") { moveTo(19f, 12f); lineTo(5f, 12f); moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f) }

    val Copy = line("copy", 1.8f) {
        moveTo(9f, 9f); lineTo(19f, 9f); lineTo(19f, 19f); lineTo(9f, 19f); close()
        moveTo(5f, 15f); lineTo(5f, 5f); lineTo(15f, 5f)
    }

    val Check = line("check") { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f) }
}
