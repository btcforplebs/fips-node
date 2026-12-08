package com.havenapp.fipsnode

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) FipsVpnService.start(this)
    }
    private val notifyPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            FipsTheme {
                var advanced by remember { mutableStateOf(false) }
                BackHandler(enabled = advanced) { advanced = false }
                Surface(Modifier.fillMaxSize(), color = FipsColors.page) {
                    if (advanced) AdvancedScreen(onBack = { advanced = false })
                    else SwitchScreen(onToggle = ::toggle, onAdvanced = { advanced = true })
                }
            }
        }
    }

    private fun toggle(on: Boolean) {
        if (!on) return FipsVpnService.stop(this)
        val consent = VpnService.prepare(this)
        if (consent != null) vpnConsent.launch(consent) else FipsVpnService.start(this)
    }
}

/** Status of the node, polled once a second while the screen is up. */
@Composable
fun rememberNodeStatus(): NodeStatus {
    var status by remember { mutableStateOf(NodeStatus.STOPPED) }
    LaunchedEffect(Unit) {
        while (true) {
            status = withContext(Dispatchers.IO) {
                val s = FipsNative.statusJson()
                val peers = if (s.contains("\"running\":true")) FipsNative.control("show_peers", null, 1000) else null
                NodeStatus.parse(s, peers)
            }
            delay(1000)
        }
    }
    return status
}

@Composable
fun SwitchScreen(onToggle: (Boolean) -> Unit, onAdvanced: () -> Unit) {
    val state by FipsVpnService.state.collectAsState()
    val error by FipsVpnService.error.collectAsState()
    val status = rememberNodeStatus()
    val on = state != FipsVpnService.State.OFF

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
        error?.let { Text(it, color = FipsColors.red, modifier = Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.weight(1f))
        StatusPanel(status)
        Spacer(Modifier.height(16.dp))
        TextButton(onClick = onAdvanced) { Text("Advanced", color = FipsColors.gold) }
    }
}

@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(FipsColors.panel, RoundedCornerShape(12.dp)).padding(16.dp),
        content = content,
    )
}

@Composable
fun Row2(label: String, value: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, color = FipsColors.textSecondary, modifier = Modifier.width(110.dp))
        Text(value, color = FipsColors.textPrimary, fontFamily = if (mono) FipsColors.mono else null)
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
        Row2("Up", "${s.uptimeS / 60} min ${s.uptimeS % 60} s")
        Row2("Packets", "${s.packetsToMesh} out · ${s.packetsFromMesh} in")
    }
}

@Composable
fun AdvancedScreen(onBack: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val keys = remember { MeshKeyStore.forApp(ctx.filesDir) }
    val configs = remember { NodeConfigStore(ctx.filesDir) }
    val npub = remember { if (keys.exists()) runCatching { FipsNative.npub(keys.loadOrCreate()) }.getOrNull() else null }
    var yaml by remember { mutableStateOf(configs.load()) }
    var note by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(onClick = onBack) { Text("‹ Back", color = FipsColors.gold) }
        Text("Advanced", fontSize = 24.sp, color = FipsColors.textPrimary)

        Panel {
            Text("Mesh key", color = FipsColors.textPrimary, fontWeight = FontWeight.SemiBold)
            Text(
                "This phone's own key on the mesh, made on first run. It is not a Nostr account key.",
                color = FipsColors.textSecondary, fontSize = 13.sp,
            )
            Spacer(Modifier.height(8.dp))
            Text(npub ?: "Not made yet: turn FIPS on once.", fontFamily = FipsColors.mono, color = FipsColors.textPrimary, fontSize = 13.sp)
            Row {
                TextButton(enabled = npub != null, onClick = {
                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("npub", npub))
                }) { Text("Copy npub") }
                TextButton(enabled = false, onClick = {}) { Text("Import key (soon)") }
                TextButton(enabled = false, onClick = {}) { Text("Export (soon)") }
            }
        }

        Panel {
            Text("Node config (YAML)", color = FipsColors.textPrimary, fontWeight = FontWeight.SemiBold)
            Text(
                "The default is one UDP transport with Nostr rendezvous. Unset rendezvous relays are relay.primal.net and relay.btcforplebs.com. Changes apply the next time FIPS is turned on.",
                color = FipsColors.textSecondary, fontSize = 13.sp,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = yaml,
                onValueChange = { yaml = it; note = null },
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                textStyle = LocalTextStyle.current.copy(fontFamily = FipsColors.mono, fontSize = 13.sp),
            )
            Row {
                TextButton(onClick = { note = FipsNative.validateConfig(yaml) ?: "Looks good" }) { Text("Check") }
                TextButton(onClick = { note = configs.save(yaml, FipsNative::validateConfig) ?: "Saved" }) { Text("Save") }
            }
            note?.let { Text(it, color = if (it == "Saved" || it == "Looks good") FipsColors.green else FipsColors.red, fontSize = 13.sp) }
        }

        Panel {
            Text("Settings", color = FipsColors.textPrimary, fontWeight = FontWeight.SemiBold)
            Text("Friendly settings forms are coming. For now, edit the YAML above.", color = FipsColors.textSecondary, fontSize = 13.sp)
        }
    }
}
