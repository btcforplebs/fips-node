package com.havenapp.fipsnode.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.havenapp.fipsnode.AppFiles
import com.havenapp.fipsnode.FipsNative
import com.havenapp.fipsnode.FipsVpnService
import com.havenapp.fipsnode.NodeStatus
import com.havenapp.fipsnode.nearby.NearbyColors
import com.havenapp.fipsnode.nearby.NearbySwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Status of the node, polled once a second while the screen is up. */
@Composable
fun rememberNodeStatus(): NodeStatus {
    var status by remember { mutableStateOf(NodeStatus.STOPPED) }
    LaunchedEffect(Unit) {
        while (true) {
            status = withContext(Dispatchers.IO) {
                val s = FipsNative.statusJson()
                val running = s.contains("\"running\":true")
                val peers = if (running) FipsNative.control("show_peers", null, 1000) else null
                val engine = if (running) FipsNative.control("show_status", null, 1000) else null
                NodeStatus.parse(s, peers, engine)
            }
            delay(1000)
        }
    }
    return status
}

/** One big switch: on = you have FIPS. */
@Composable
fun HomeScreen(onToggle: (Boolean) -> Unit, onAdvanced: () -> Unit) {
    val state by FipsVpnService.state.collectAsState()
    val error by FipsVpnService.error.collectAsState()
    val status = rememberNodeStatus()
    val on = state != FipsVpnService.State.OFF
    val context = androidx.compose.ui.platform.LocalContext.current
    // Opening the app runs the key migration, so two keys are flagged before the first start.
    val keyIssue = remember(state) {
        AppFiles.keyStore(context)
        AppFiles.migrationProblem
            ?: if (AppFiles.migration == com.havenapp.fipsnode.key.LegacyKeyMigration.Result.KEPT_BOTH)
                "Two node keys were found. Choose one under Advanced, Node key." else null
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("FIPS Node", fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = FipsColors.textPrimary)
        Text("beta", color = FipsColors.gold, fontSize = 14.sp)
        Spacer(Modifier.weight(1f))
        Switch(
            checked = on,
            onCheckedChange = onToggle,
            enabled = state != FipsVpnService.State.STARTING,
            modifier = Modifier.scale(2.4f).testTag("fips-switch"),
            colors = SwitchDefaults.colors(
                checkedTrackColor = FipsColors.green,
                checkedThumbColor = FipsColors.textPrimary,
                uncheckedTrackColor = FipsColors.panel,
                uncheckedBorderColor = FipsColors.border,
            ),
        )
        Spacer(Modifier.height(40.dp))
        Text(
            when (state) {
                FipsVpnService.State.ON -> "You have FIPS"
                FipsVpnService.State.STARTING -> "Starting…"
                FipsVpnService.State.OFF -> "Off"
            },
            fontSize = 22.sp,
            color = if (state == FipsVpnService.State.ON) FipsColors.green else FipsColors.textSecondary,
        )
        // configured_only (A3): a new node has no peers until one is added,
        // which is expected, not broken. Say so plainly.
        if (state == FipsVpnService.State.ON && status.running && status.peers == 0) {
            Text(NO_PEERS, color = FipsColors.gold, modifier = Modifier.padding(top = 8.dp).testTag("no-peers"))
        }
        (error ?: keyIssue)?.let { Text(it, color = FipsColors.red, modifier = Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.weight(1f))
        Panel {
            NearbySwitch(
                nodeOn = state == FipsVpnService.State.ON,
                colors = NearbyColors(FipsColors.textPrimary, FipsColors.textSecondary, FipsColors.green, FipsColors.panel, FipsColors.border),
            )
        }
        Spacer(Modifier.height(12.dp))
        StatusPanel(status)
        Spacer(Modifier.height(16.dp))
        TextButton(onClick = onAdvanced) { Text("Advanced", color = FipsColors.gold) }
    }
}

@Composable
fun StatusPanel(s: NodeStatus) {
    Panel {
        if (!s.running) {
            Text("Node not running", color = FipsColors.textSecondary)
            return@Panel
        }
        Row2("Node", s.npub?.let(NodeStatus::short) ?: "—", mono = true)
        Row2("Address", s.address ?: "—", mono = true)
        Row2("Peers", s.peers?.toString() ?: "—")
        Row2("Routing", when (s.helpsRoute) { true -> "Helps route for others"; false -> "Own traffic only"; null -> "—" })
        Row2("Up", "${s.uptimeS / 60} min ${s.uptimeS % 60} s")
        Row2("Packets", "${s.packetsToMesh} out · ${s.packetsFromMesh} in")
    }
}

/** What Home says when the node is on with no peers. */
const val NO_PEERS = "0 peers: add a peer in Advanced"
