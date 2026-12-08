package com.havenapp.fipsnode.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

/**
 * The FIPS Node look, the same tokens as the iOS app's FipsNodeTheme.swift
 * (fips-node-settings-tory), taken from fips.network and the logo
 * (Logen a28238c8): navy page, gray-navy panels, cyan tint, bright cyan for
 * highlights and glow. One accent: no multicolor icons. Green only for On.
 */
object Look {
    /** --bg-page: behind everything. */
    val page = Color(0xFF0D1117)
    /** --bg-surface: every panel and row. */
    val panel = Color(0xFF151525)
    /** --border-subtle: hairlines, the off ring. */
    val border = Color(0xFF404060)

    val textPrimary = Color(0xFFE0E0E0)
    /** 5.6:1 on the panel: fine for small text. */
    val textSecondary = Color(0xFF909090)

    /** --ld-cyan: the tint (buttons, links, the on ring). */
    val cyan = Color(0xFF5AB7E0)
    /** --ld-cyan-bright: highlights and glow. */
    val cyanBright = Color(0xFFA8E0F5)

    val green = Color(0xFF40A060)
    val red = Color(0xFFF87171)
    val amber = Color(0xFFF59E0B)

    val mono = FontFamily.Monospace
}

@Composable
fun FipsNodeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Look.cyan,
            onPrimary = Look.page,
            secondary = Look.cyanBright,
            onSecondary = Look.page,
            background = Look.page,
            onBackground = Look.textPrimary,
            surface = Look.panel,
            onSurface = Look.textPrimary,
            surfaceVariant = Look.panel,
            onSurfaceVariant = Look.textSecondary,
            surfaceContainerHigh = Look.panel,
            outline = Look.border,
            error = Look.red,
        ),
        content = content,
    )
}
