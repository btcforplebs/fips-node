package com.havenapp.fipsnode.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import com.havenapp.fipsnode.AppFiles
import com.havenapp.fipsnode.config.NodeSettings
import com.havenapp.fipsnode.FipsNative

/** Advanced: the node key, and the node YAML. */
@Composable
fun AdvancedScreen(onBack: () -> Unit, onNodeKey: () -> Unit) {
    val ctx = LocalContext.current
    val configs = remember { AppFiles.configStore(ctx) }
    var yaml by remember { mutableStateOf(configs.load()) }
    var note by remember { mutableStateOf<String?>(null) }
    val settings = remember { NodeSettings(ctx) }
    var helpRoute by remember { mutableStateOf(settings.helpRoute) }

    Page("Advanced", onBack) {
        Panel("Node key") {
            Note("This phone's own key on the mesh, made on first run and kept wrapped by Android Keystore. It is not a Nostr account key.")
            TextButton(onClick = onNodeKey) { Text("Show, import or replace…", color = FipsColors.gold) }
        }

        Panel("Routing") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(NodeSettings.HELP_ROUTE_TITLE, color = FipsColors.textPrimary, modifier = Modifier.weight(1f))
                Switch(
                    checked = helpRoute,
                    onCheckedChange = { settings.helpRoute = it; helpRoute = it },
                    modifier = Modifier.testTag("help-route"),
                    colors = SwitchDefaults.colors(checkedTrackColor = FipsColors.green, checkedThumbColor = FipsColors.textPrimary),
                )
            }
            Note(NodeSettings.HELP_ROUTE_LINE)
            Note("Applies the next time FIPS is turned on.")
        }

        Panel("Node config (YAML)") {
            Note("The config stays leaf-only (routing is the switch above), uses a random UDP port, and never posts this phone's address on relays, so it has no peers until you add one. Changes apply the next time FIPS is turned on.")
            Note("To add a peer, replace peers: [] with:")
            Text(PEER_EXAMPLE, fontFamily = FipsColors.mono, color = FipsColors.textPrimary, fontSize = 12.sp)
            OutlinedTextField(
                value = yaml,
                onValueChange = { yaml = it; note = null },
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                textStyle = LocalTextStyle.current.copy(fontFamily = FipsColors.mono, fontSize = 13.sp),
            )
            Row {
                TextButton(onClick = { note = configs.check(yaml, FipsNative::validateConfig) ?: "Looks good" }) { Text("Check") }
                TextButton(onClick = { note = configs.save(yaml, FipsNative::validateConfig) ?: "Saved" }) { Text("Save") }
                TextButton(onClick = { configs.reset(); yaml = configs.load(); note = "Back to the starter config" }) { Text("Reset") }
            }
            note?.let { Text(it, color = if (it == "Saved" || it == "Looks good" || it.startsWith("Back")) FipsColors.green else FipsColors.red, fontSize = 13.sp) }
        }

        Panel("Settings") {
            Note("Friendly settings forms are coming. For now, edit the YAML above.")
        }
    }
}

/** How a peer is written in the YAML (shown under Advanced). */
const val PEER_EXAMPLE = "peers:\n  - npub: \"npub1…\"\n    addresses:\n      - transport: udp\n        addr: \"203.0.113.7:2121\"\n"
