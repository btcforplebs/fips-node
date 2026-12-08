package com.havenapp.fipsnode.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.havenapp.fipsnode.AppFiles
import com.havenapp.fipsnode.Format
import com.havenapp.fipsnode.NodeStatus
import com.havenapp.fipsnode.key.LegacyKeyMigration
import com.havenapp.fipsnode.node.Node
import com.havenapp.fipsnode.nearby.NearbyColors
import com.havenapp.fipsnode.nearby.NearbySwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Home: one big switch. No title text (Logen 12-08; the logo is the app
 * icon). Behind the switch, the mesh glows when FIPS is on. Under it, a
 * state line, then only numbers the engine has given (never a made-up 0),
 * who this node is, and Advanced for everything else.
 */
@Composable
fun HomeScreen(onToggle: (Boolean) -> Unit, onAdvanced: () -> Unit) {
    val phase by Node.phase.collectAsState()
    val problem by Node.problem.collectAsState()
    val status = rememberNodeStatus()
    val network = rememberNetworkKind()
    val context = LocalContext.current

    // Opening the app runs the A1 key move, so two keys are flagged before the first start.
    var keyIssue by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(phase) {
        keyIssue = withContext(Dispatchers.IO) {
            AppFiles.keyStore(context)
            AppFiles.migrationProblem
                ?: if (AppFiles.migration == LegacyKeyMigration.Result.KEPT_BOTH) "Two node keys were found. Choose one under Advanced, Node key." else null
        }
    }

    val changing = phase == Node.Phase.TURNING_ON || phase == Node.Phase.TURNING_OFF || status.busy
    val on = phase == Node.Phase.ON && status.running && !changing

    Column(
        Modifier.fillMaxSize().background(Look.page).systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = if (on) 12.dp else 64.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        (problem ?: keyIssue)?.let { Banner(it); Spacer(Modifier.height(12.dp)) }

        Box(Modifier.fillMaxWidth().height(264.dp), contentAlignment = Alignment.Center) {
            MeshBackdrop(on = on, modifier = Modifier.requiredSize(440.dp, 320.dp))
            PowerButton(on = on, changing = changing, turningOff = phase == Node.Phase.TURNING_OFF) { onToggle(!on) }
        }

        Text(
            when {
                phase == Node.Phase.TURNING_OFF -> "Turning off…"
                changing -> "Turning on…"
                on -> "FIPS is on"
                else -> "FIPS is off"
            },
            color = Look.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 18.dp),
        )
        subtitle(on, changing, status)?.let {
            Text(it, color = Look.textSecondary, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp).testTag("subtitle"))
        }
        Spacer(Modifier.height(22.dp))

        if (on) {
            StatsGrid(stats(status, network))
            status.npub?.let { Spacer(Modifier.height(10.dp)); IdentityPanel(it, status.address) }
            Spacer(Modifier.height(10.dp))
        }
        Panel {
            NearbySwitch(
                nodeOn = phase == Node.Phase.ON,
                colors = NearbyColors(text = Look.textPrimary, secondary = Look.textSecondary, on = Look.cyan, track = Look.page, border = Look.border),
            )
        }
        Spacer(Modifier.height(10.dp))
        LinkRow("Advanced", hint = "Node key, peers, config", onClick = onAdvanced)
    }
}

private fun subtitle(on: Boolean, changing: Boolean, s: NodeStatus): String? = when {
    changing -> null
    !on -> "Tap to join the mesh"
    s.peers == null -> null
    // configured_only (A3): the node never posts this phone's address, so
    // with no peers added it will never find one. Say so plainly.
    s.peers == 0 -> NO_PEERS
    s.linkedPeers == 0 -> "Looking for peers"
    else -> null
}

/** What Home says when the node is on with no peers. */
const val NO_PEERS = "0 peers: add a peer in Advanced"

@Composable
private fun Banner(text: String) {
    Text(
        text, color = Look.amber, fontSize = 13.sp,
        modifier = Modifier.fillMaxWidth().background(Look.panel, PanelShape).padding(12.dp),
    )
}

@Composable
private fun PowerButton(on: Boolean, changing: Boolean, turningOff: Boolean, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val ring by animateColorAsState(
        when { changing -> Look.cyan; on -> Look.cyan; else -> Look.border }, tween(200), label = "ring",
    )
    val glyph by animateColorAsState(if (on) Look.cyanBright else Look.textSecondary, tween(200), label = "glyph")
    Box(
        Modifier.size(160.dp)
            .shadow(if (on) 28.dp else 0.dp, CircleShape, ambientColor = Look.cyan, spotColor = Look.cyan)
            .clip(CircleShape)
            .background(Look.page.copy(alpha = 0.85f))
            .border(5.dp, ring, CircleShape)
            .clickable(enabled = !changing, role = Role.Switch) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            }
            .semantics {
                contentDescription = if (on) "Turn FIPS off" else "Turn FIPS on"
                stateDescription = when { turningOff -> "Turning off"; changing -> "Turning on"; on -> "On"; else -> "Off" }
            }
            .testTag("fips-switch"),
        contentAlignment = Alignment.Center,
    ) {
        if (changing) {
            CircularProgressIndicator(color = Look.cyan, strokeWidth = 3.dp, modifier = Modifier.size(44.dp))
        } else {
            Icon(Glyphs.Power, contentDescription = null, tint = glyph, modifier = Modifier.size(64.dp))
        }
    }
}

private data class Stat(val label: String, val value: String, val note: String? = null)

/** Only what the engine and the phone report; a missing number is left out. */
private fun stats(s: NodeStatus, network: String?): List<Stat> = buildList {
    s.linkedPeers?.let { add(Stat("Linked peers", "$it")) }
    add(Stat("Time on", Format.duration(s.uptimeS)))
    s.bestRttMs?.let { add(Stat("Best round trip", Format.ms(it), s.bestRttPeer)) }
    s.helpsRoute?.let { add(Stat("Routing", if (it) "Helps others" else "Own traffic")) }
    network?.let { add(Stat("Network", it)) }
    s.bytesToMesh?.let { add(Stat("Sent", Format.bytes(it))) }
    s.bytesFromMesh?.let { add(Stat("Received", Format.bytes(it))) }
}

@Composable
private fun StatsGrid(stats: List<Stat>) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        stats.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                row.forEach { StatTile(it, Modifier.weight(1f).fillMaxHeight()) }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun StatTile(s: Stat, modifier: Modifier) {
    Column(modifier.background(Look.panel, PanelShape).heightIn(min = 74.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(s.label, color = Look.textSecondary, fontSize = 12.sp)
        Text(s.value, color = Look.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        s.note?.let { Text(it, color = Look.textSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun IdentityPanel(npub: String, address: String?) {
    Column(Modifier.fillMaxWidth().background(Look.panel, PanelShape).padding(horizontal = 14.dp, vertical = 6.dp)) {
        CopyRow("npub", npub, shown = NodeStatus.short(npub))
        address?.let {
            HorizontalDivider(color = Look.border, thickness = 0.5.dp)
            CopyRow("FIPS address", it, shown = it)
        }
    }
}

@Composable
private fun CopyRow(label: String, value: String, shown: String) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1200); copied = false } }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Look.textSecondary, fontSize = 12.sp)
            Text(shown, color = Look.textPrimary, fontFamily = Look.mono, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, value))
            copied = true
        }) {
            Icon(if (copied) Glyphs.Check else Glyphs.Copy, contentDescription = "Copy $label", tint = Look.cyan, modifier = Modifier.size(20.dp))
        }
    }
}
