package com.havenapp.fipsnode.nearby

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The colors [NearbySwitch] draws with, so the app's own theme decides. */
data class NearbyColors(val text: Color, val secondary: Color, val on: Color, val track: Color, val border: Color)

/**
 * "Find phones nearby" for the home screen. Off by default. Turning it on asks for the nearby Wi-Fi permission (on
 * Android 12 and older, location: the only way those versions show Wi-Fi peers), then keeps the switch on. The line
 * under it is always shown (Logen's wording). While on, one status line, then one row per phone it sees.
 */
@Composable
fun NearbySwitch(nodeOn: Boolean, colors: NearbyColors, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val enabled by remember { NearbyPrefs.enabled(context) }.collectAsState()
    val snap by NearbyRunner.snapshot.collectAsState()
    val on = enabled == true

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (NearbyLanes.canFindWifiPeers(context)) NearbyPrefs.setEnabled(context, true)
    }

    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(NEARBY_TITLE, color = colors.text, fontSize = 17.sp, modifier = Modifier.weight(1f))
            Switch(
                checked = on,
                onCheckedChange = { want ->
                    when {
                        !want -> NearbyPrefs.setEnabled(context, false)
                        NearbyLanes.canFindWifiPeers(context) -> NearbyPrefs.setEnabled(context, true)
                        else -> ask.launch(NearbyLanes.permissions())
                    }
                },
                modifier = Modifier.testTag("nearby-switch"),
                colors = SwitchDefaults.colors(
                    checkedTrackColor = colors.on,
                    checkedThumbColor = colors.text,
                    uncheckedTrackColor = colors.track,
                    uncheckedBorderColor = colors.border,
                ),
            )
        }
        Text(NEARBY_WARNING, color = colors.secondary, fontSize = 13.sp, lineHeight = 18.sp)
        if (on) {
            Text(
                nearbyLine(nodeOn, snap), color = if (snap.peers.any { it.linked }) colors.on else colors.secondary,
                fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp).testTag("nearby-status"),
            )
            for (p in snap.peers) {
                Text(
                    "${p.npub.take(12)}…${p.npub.takeLast(4)} · ${p.lane.label}" + if (p.linked) " · linked" else "",
                    color = if (p.linked) colors.on else colors.secondary, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** The status line under the switch while it is on. */
fun nearbyLine(nodeOn: Boolean, snap: NearbySnapshot): String = when {
    !nodeOn || snap.state == NearbyState.WAITING_FOR_NODE -> "Turns on with FIPS"
    snap.state == NearbyState.NEEDS_PERMISSION -> "Allow nearby devices in Android settings to look"
    snap.state == NearbyState.OFF -> "Starting…"
    snap.lanes.isEmpty() -> "This phone has no Wi-Fi radio we can use"
    snap.peers.isEmpty() -> "Looking for nearby phones"
    else -> snap.peers.count { it.linked }.let { n ->
        "$n of ${snap.peers.size} nearby ${if (snap.peers.size == 1) "phone" else "phones"} linked"
    }
}

const val NEARBY_TITLE = "Find phones nearby"

/** Logen's line (12-08), word for word. */
const val NEARBY_WARNING = "Nearby devices can see this device is here."
