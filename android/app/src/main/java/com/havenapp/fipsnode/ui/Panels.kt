package com.havenapp.fipsnode.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A gray panel on the navy page, with an optional title. */
@Composable
fun Panel(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(FipsColors.panel, RoundedCornerShape(12.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        title?.let { Text(it, color = FipsColors.textPrimary, fontWeight = FontWeight.SemiBold) }
        content()
    }
}

@Composable
fun Row2(label: String, value: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, color = FipsColors.textSecondary, modifier = Modifier.width(110.dp))
        Text(value, color = FipsColors.textPrimary, fontFamily = if (mono) FipsColors.mono else null)
    }
}

@Composable
fun Note(text: String) = Text(text, color = FipsColors.textSecondary, fontSize = 13.sp)

/** A scrolling page with a back link and a title. */
@Composable
fun Page(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(onClick = onBack) { Text("‹ Back", color = FipsColors.gold) }
        Text(title, fontSize = 24.sp, color = FipsColors.textPrimary)
        content()
    }
}
