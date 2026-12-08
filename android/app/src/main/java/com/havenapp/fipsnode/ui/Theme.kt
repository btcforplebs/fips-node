package com.havenapp.fipsnode.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

/**
 * fips.network colors with gray panels: the same tokens as Tory's
 * FipsNodeTheme.swift (fips-node-settings-tory), so both apps match.
 */
object FipsColors {
    val page = Color(0xFF0D1117)          // --bg-page
    val panel = Color(0xFF1A1D24)         // site neutral panel gray
    val surface = Color(0xFF151525)       // --bg-surface
    val border = Color(0xFF404060)        // --border-subtle
    val textPrimary = Color(0xFFE0E0E0)   // --text-primary
    val textSecondary = Color(0xFF909090) // --text-secondary
    val gold = Color(0xFFD0A040)          // --accent-gold
    val green = Color(0xFF40A060)         // active / connected
    val red = Color(0xFFF87171)
    val amber = Color(0xFFF59E0B)
    val mono = FontFamily.Monospace
}

@Composable
fun FipsTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = FipsColors.gold,
            onPrimary = FipsColors.page,
            background = FipsColors.page,
            onBackground = FipsColors.textPrimary,
            surface = FipsColors.panel,
            onSurface = FipsColors.textPrimary,
            surfaceVariant = FipsColors.panel,
            onSurfaceVariant = FipsColors.textSecondary,
            outline = FipsColors.border,
            error = FipsColors.red,
        ),
        content = content,
    )
}
