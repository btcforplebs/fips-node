package com.havenapp.fipsnode.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import com.havenapp.fipsnode.AppFiles
import com.havenapp.fipsnode.FipsNative
import com.havenapp.fipsnode.FipsVpnService
import com.havenapp.fipsnode.key.NodeKeyEditor

/**
 * The node key: show it, import one from another device, or make a new one,
 * each behind a confirm. From Tidy's NodeKeyScreen (fips-node-android-tidy
 * c2f8da8), driven by [NodeKeyEditor] directly.
 */
@Composable
fun NodeKeyScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val editor = remember { NodeKeyEditor(AppFiles.keyStore(context)) { version++ } }
    val current = remember(version) { editor.current() }
    val npub = remember(current) { current?.let { FipsNative.npub(it.nsec) } }
    var revealed by remember { mutableStateOf<String?>(null) }
    var pasted by remember { mutableStateOf("") }
    var askShow by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) } // re-read editor.pending / message
    val running = FipsVpnService.state.collectAsState().value != FipsVpnService.State.OFF

    // No screenshots or screen recording while the secret is on screen.
    DisposableEffect(revealed != null) {
        val window = (context as? Activity)?.window
        if (revealed != null) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    DisposableEffect(Unit) { onDispose { revealed = null } }

    key(tick) {
        Page("Node key", onBack) {
            Panel("This node") {
                Text(npub ?: "The node key cannot be read right now.", fontFamily = FipsColors.mono, color = FipsColors.textPrimary, fontSize = 13.sp)
                Note("The node key is this device's name on the mesh. It was made for you and is kept on this device only, wrapped by Android Keystore. It is not your Nostr account key. Never paste an account key here.")
                if (running && version > 0) Note("Turn FIPS off and on to use the new key.")
            }

            Panel("Show the node key") {
                val secret = revealed
                if (secret != null) {
                    Text(secret, fontFamily = FipsColors.mono, color = FipsColors.textPrimary, fontSize = 13.sp)
                    TextButton(onClick = { copySecret(context, secret) }) { Text("Copy") }
                    TextButton(onClick = { revealed = null }) { Text("Hide") }
                } else {
                    TextButton(enabled = current != null, onClick = { askShow = true }) { Text("Show node key") }
                }
            }

            Panel("Use a node key from another device") {
                OutlinedTextField(
                    value = pasted,
                    onValueChange = { pasted = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("nsec1…") },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = FipsColors.mono, fontSize = 13.sp, color = FipsColors.textPrimary),
                )
                Button(enabled = pasted.isNotBlank(), onClick = { editor.import(pasted); pasted = ""; tick++ }) { Text("Import") }
                Note("Importing gives this device that node's name, so devices paired with it still know it.")
            }

            Panel {
                TextButton(onClick = { editor.generate(); tick++ }) { Text("Make a new node key", color = FipsColors.red) }
            }

            editor.message?.let { Text(it, color = FipsColors.red, fontSize = 13.sp) }
        }

        if (askShow) {
            AlertDialog(
                onDismissRequest = { askShow = false },
                title = { Text("Show the node key?") },
                text = { Text("Anyone who sees it can act as this node. Make sure nobody is looking at your screen.") },
                confirmButton = { TextButton(onClick = { askShow = false; revealed = current?.nsec }) { Text("Show", color = FipsColors.red) } },
                dismissButton = { TextButton(onClick = { askShow = false }) { Text("Cancel") } },
            )
        }
        if (editor.pending != null) {
            AlertDialog(
                onDismissRequest = { editor.cancelReplace(); tick++ },
                title = { Text("Replace this node's key?") },
                text = { Text("The node gets a new name. Devices paired with the old one must pair again. The old key is gone unless you saved it.") },
                confirmButton = { TextButton(onClick = { editor.confirmReplace(); revealed = null; tick++ }) { Text("Replace", color = FipsColors.red) } },
                dismissButton = { TextButton(onClick = { editor.cancelReplace(); tick++ }) { Text("Cancel") } },
            )
        }
    }
}

/** Copies the key, marked sensitive so the system does not show it in the clipboard preview. */
private fun copySecret(context: Context, secret: String) {
    val clip = ClipData.newPlainText("FIPS node key", secret)
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
