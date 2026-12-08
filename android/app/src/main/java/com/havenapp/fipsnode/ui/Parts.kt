package com.havenapp.fipsnode.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val PanelShape = RoundedCornerShape(14.dp)

/** A gray panel on the navy page, with an optional heading. */
@Composable
fun Panel(title: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().background(Look.panel, PanelShape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        title?.let {
            Text(it, color = Look.textPrimary, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        }
        content()
    }
}

@Composable
fun Note(text: String) = Text(text, color = Look.textSecondary, fontSize = 13.sp, lineHeight = 18.sp)

/** A full-width panel row that opens something: label, quiet hint, chevron. */
@Composable
fun LinkRow(label: String, hint: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(PanelShape).background(Look.panel)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Look.textPrimary, modifier = Modifier.weight(1f))
        hint?.let { Text(it, color = Look.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(end = 8.dp)) }
        Icon(Glyphs.ChevronRight, contentDescription = null, tint = Look.textSecondary, modifier = Modifier.size(18.dp))
    }
}

/** A pushed page: back arrow, title, then scrolling panels. */
@Composable
fun Page(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(Look.page).systemBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Glyphs.Back, contentDescription = "Back", tint = Look.cyan) }
            Text(title, color = Look.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() })
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}
