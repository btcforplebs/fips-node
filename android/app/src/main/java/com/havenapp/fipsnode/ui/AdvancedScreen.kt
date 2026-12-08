package com.havenapp.fipsnode.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.havenapp.fipsnode.AppFiles
import com.havenapp.fipsnode.FipsNative
import com.havenapp.fipsnode.config.NodeSettings
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag

/** Advanced: everything Home leaves out. The node key, and the node config. */
@Composable
fun AdvancedScreen(onBack: () -> Unit, onNodeKey: () -> Unit) {
    val ctx = LocalContext.current
    val configs = remember { AppFiles.configStore(ctx) }
    var yaml by remember { mutableStateOf(configs.load()) }
    var result by remember { mutableStateOf<Result?>(null) }
    val settings = remember { NodeSettings(ctx) }
    var helpRoute by remember { mutableStateOf(settings.helpRoute) }

    Page("Advanced", onBack) {
        LinkRow("Node key", hint = "Show, import, replace", onClick = onNodeKey)
        Note("This phone's own name on the mesh, made on first run and wrapped by Android Keystore. It is not a Nostr account key.")

        Panel("Routing") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(NodeSettings.HELP_ROUTE_TITLE, color = Look.textPrimary, modifier = Modifier.weight(1f))
                Switch(
                    checked = helpRoute,
                    onCheckedChange = { settings.helpRoute = it; helpRoute = it },
                    modifier = Modifier.testTag("help-route"),
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Look.cyan, checkedThumbColor = Look.page,
                        uncheckedTrackColor = Look.page, uncheckedThumbColor = Look.textSecondary, uncheckedBorderColor = Look.border,
                    ),
                )
            }
            Note(NodeSettings.HELP_ROUTE_LINE)
            Note("Applies the next time FIPS is turned on.")
        }

        Panel("Node config") {
            Note("The config stays leaf-only (routing is the switch above), uses a random UDP port and never posts this phone's address on relays, so the node has no peers until you add one. Changes apply the next time FIPS is turned on.")
            Note("To add a peer, replace peers: [] with:")
            Text(PEER_EXAMPLE.trimEnd(), fontFamily = Look.mono, color = Look.cyanBright, fontSize = 12.sp, lineHeight = 16.sp)
            OutlinedTextField(
                value = yaml,
                onValueChange = { yaml = it; result = null },
                modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp),
                textStyle = TextStyle(fontFamily = Look.mono, fontSize = 13.sp, color = Look.textPrimary),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Look.cyan, unfocusedBorderColor = Look.border, cursorColor = Look.cyan,
                ),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { result = Result.of(configs.check(yaml, FipsNative::validateConfig), "Looks good") }) { Text("Check", color = Look.cyan) }
                TextButton(onClick = { result = Result.of(configs.save(yaml, FipsNative::validateConfig), "Saved") }) { Text("Save", color = Look.cyan) }
                TextButton(onClick = { configs.reset(); yaml = configs.load(); result = Result(true, "Back to the starter config") }) { Text("Reset", color = Look.cyan) }
            }
            result?.let { Text(it.text, color = if (it.ok) Look.green else Look.red, fontSize = 13.sp) }
        }
    }
}

private data class Result(val ok: Boolean, val text: String) {
    companion object {
        /** A store answer: null means it worked. */
        fun of(problem: String?, okText: String) = if (problem == null) Result(true, okText) else Result(false, problem)
    }
}

/** How a peer is written in the YAML (shown under Advanced). */
const val PEER_EXAMPLE = "peers:\n  - npub: \"npub1…\"\n    addresses:\n      - transport: udp\n        addr: \"203.0.113.7:2121\"\n"
