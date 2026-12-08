package com.havenapp.fipsnode.ui

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.havenapp.fipsnode.FipsNative
import com.havenapp.fipsnode.NodeStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The node's status, asked once a second while the app is in front (not in
 * the background: nothing on screen needs it there). Peers are asked only
 * while the node runs.
 */
@Composable
fun rememberNodeStatus(): NodeStatus {
    var status by remember { mutableStateOf(NodeStatus.STOPPED) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                status = withContext(Dispatchers.IO) {
                    val s = FipsNative.statusJson()
                    val running = NodeStatus.parse(s).running
                    if (!running) NodeStatus.parse(s)
                    else NodeStatus.parse(s, FipsNative.control("show_peers", null, 1000), FipsNative.control("show_status", null, 1000))
                }
                delay(1000)
            }
        }
    }
    return status
}

/** "Wi-Fi", "Cellular" or "Ethernet" for the phone's own network, or null when there is none. */
@Composable
fun rememberNetworkKind(): String? {
    val context = LocalContext.current
    var kind by remember { mutableStateOf<String?>(null) }
    DisposableEffect(context) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        // This app is left out of its own VPN, so its default network is the real one.
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                kind = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                    else -> null
                }
            }
            override fun onLost(network: Network) { kind = null }
        }
        val ok = cm != null && runCatching { cm.registerDefaultNetworkCallback(cb) }.isSuccess
        onDispose { if (ok) runCatching { cm?.unregisterNetworkCallback(cb) } }
    }
    return kind
}
