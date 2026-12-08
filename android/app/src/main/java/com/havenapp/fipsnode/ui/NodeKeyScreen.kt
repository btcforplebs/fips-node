package com.havenapp.fipsnode.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.havenapp.fipsnode.key.LegacyKeyMigration
import androidx.compose.ui.unit.sp
import com.havenapp.fipsnode.AppFiles
import com.havenapp.fipsnode.FipsNative
import com.havenapp.fipsnode.node.Node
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
    var askSettle by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) } // re-read editor.pending / message
    var settleNote by remember { mutableStateOf<String?>(null) }
    val twoKeys = remember(tick) { AppFiles.migration == LegacyKeyMigration.Result.KEPT_BOTH }
    val oldNpub = remember(tick) {
        if (twoKeys) LegacyKeyMigration.oldKey(AppFiles.legacyKeyFile(context))?.let { FipsNative.npub(it.nsec) } else null
    }
    val running = Node.phase.collectAsState().value != Node.Phase.OFF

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
                Text(npub ?: "The node key cannot be read right now.", fontFamily = Look.mono, color = Look.textPrimary, fontSize = 13.sp)
                Note("The node key is this device's name on the mesh. It was made for you and is kept on this device only, wrapped by Android Keystore. It is not your Nostr account key. Never paste an account key here.")
                if (running && version > 0) Note("Turn FIPS off and on to use the new key.")
            }

            AppFiles.migrationProblem?.let { Panel("The old node key could not be moved") { Note(it); Note("FIPS stays off until this is fixed, so no new key replaces it.") } }

            if (twoKeys) {
                Panel("Two node keys were found") {
                    Note("This phone has the key from the first beta and a newer one. FIPS stays off until you choose. The other key is deleted.")
                    Text("First beta: ${oldNpub ?: "?"}", fontFamily = Look.mono, color = Look.textPrimary, fontSize = 13.sp)
                    Text("Newer: ${npub ?: "?"}", fontFamily = Look.mono, color = Look.textPrimary, fontSize = 13.sp)
                    TextButton(onClick = { askSettle = "old" }) { Text("Keep the first beta key") }
                    TextButton(onClick = { askSettle = "new" }) { Text("Keep the newer key") }
                    settleNote?.let { Text(it, color = Look.red, fontSize = 13.sp) }
                }
            }

            Panel("Show the node key") {
                val secret = revealed
                if (secret != null) {
                    Text(secret, fontFamily = Look.mono, color = Look.textPrimary, fontSize = 13.sp)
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
                    // A password field: the keyboard does not learn or suggest the key, and it is not shown.
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                    textStyle = TextStyle(fontFamily = Look.mono, fontSize = 13.sp, color = Look.textPrimary),
                )
                Button(enabled = pasted.isNotBlank(), onClick = { editor.import(pasted); pasted = ""; tick++ }) { Text("Import") }
                Note("Importing gives this device that node's name, so devices paired with it still know it.")
            }

            Panel {
                TextButton(onClick = { editor.generate(); tick++ }) { Text("Make a new node key", color = Look.red) }
            }

            editor.message?.let { Text(it, color = Look.red, fontSize = 13.sp) }
        }

        askSettle?.let { which ->
            AlertDialog(
                onDismissRequest = { askSettle = null },
                title = { Text(if (which == "old") "Keep the first beta key?" else "Keep the newer key?") },
                text = { Text("The other key is deleted. Devices that knew this phone by it must pair again.") },
                confirmButton = {
                    TextButton(onClick = {
                        askSettle = null
                        settleNote = try {
                            val legacy = AppFiles.legacyKeyFile(context)
                            if (which == "old") LegacyKeyMigration.useOld(legacy, AppFiles.keyStore(context)) else LegacyKeyMigration.dropOld(legacy)
                            AppFiles.migrationSettled()
                            version++
                            null
                        } catch (e: Exception) { e.message }
                        tick++
                    }) { Text("Keep it", color = Look.red) }
                },
                dismissButton = { TextButton(onClick = { askSettle = null }) { Text("Cancel") } },
            )
        }

        if (askShow) {
            AlertDialog(
                onDismissRequest = { askShow = false },
                title = { Text("Show the node key?") },
                text = { Text("Anyone who sees it can act as this node. Make sure nobody is looking at your screen.") },
                confirmButton = { TextButton(onClick = { askShow = false; revealed = current?.nsec }) { Text("Show", color = Look.red) } },
                dismissButton = { TextButton(onClick = { askShow = false }) { Text("Cancel") } },
            )
        }
        if (editor.pending != null) {
            AlertDialog(
                onDismissRequest = { editor.cancelReplace(); tick++ },
                title = { Text(if (editor.replacingLostKey) "Use a new node key?" else "Replace this node's key?") },
                text = {
                    Text(
                        if (editor.replacingLostKey) "Android reset the lock on the old node key, so it cannot be read again. The node gets a new name, and devices paired with the old one must pair again."
                        else "The node gets a new name. Devices paired with the old one must pair again. The old key is gone unless you saved it.",
                    )
                },
                confirmButton = { TextButton(onClick = { editor.confirmReplace(); revealed = null; tick++ }) { Text("Replace", color = Look.red) } },
                dismissButton = { TextButton(onClick = { editor.cancelReplace(); tick++ }) { Text("Cancel") } },
            )
        }
    }
}

/**
 * Copies the key, marked sensitive so the system does not show it in the
 * clipboard preview, and clears it after [CLIPBOARD_CLEAR_MS] if it is still
 * the clipboard's content.
 */
private fun copySecret(context: Context, secret: String) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    val clip = ClipData.newPlainText("FIPS node key", secret)
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    cm.setPrimaryClip(clip)
    Handler(Looper.getMainLooper()).postDelayed({
        val now = runCatching { cm.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull()
        if (now == secret) {
            if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip() else cm.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }, CLIPBOARD_CLEAR_MS)
}

private const val CLIPBOARD_CLEAR_MS = 60_000L
