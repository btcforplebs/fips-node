package com.havenapp.fipsnode

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.system.OsConstants
import com.havenapp.fipsnode.config.NodeConfig
import com.havenapp.fipsnode.config.NodeSettings
import com.havenapp.fipsnode.key.LegacyKeyMigration
import com.havenapp.fipsnode.nearby.FipsControlEngine
import com.havenapp.fipsnode.nearby.NearbyRunner
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Runs the node behind a VPN that routes only fd00::/8 (the mesh). Normal
 * traffic is untouched. The app itself is left out of the VPN, so the
 * node's own UDP goes over the real network without protect().
 */
class FipsVpnService : VpnService() {

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var worker: Thread? = null
    /** Find phones nearby (module :nearby). Runs with the node; does nothing while its switch is off. */
    private val nearby by lazy { NearbyRunner(this, FipsControlEngine(FipsNative::statusJson, FipsNative::control, FipsNative::connectLocal)) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopNode()
                return START_NOT_STICKY
            }
            else -> startNode()
        }
        return START_STICKY
    }

    private fun startNode() {
        goForeground()
        if (worker != null || _state.value == State.ON) return
        _state.value = State.STARTING
        _error.value = null
        worker = Thread({
            val err = try {
                val keys = AppFiles.keyStore(this)
                AppFiles.migrationProblem?.let { error(it) }
                if (AppFiles.migration == LegacyKeyMigration.Result.KEPT_BOTH) {
                    error("Two node keys were found. Choose one under Advanced, Node key.")
                }
                val nsec = keys.loadOrGenerate().nsec
                val yaml = AppFiles.configStore(this).load()
                NodeConfig.problem(yaml)?.let { error(it) }
                val address = FipsNative.address(nsec) ?: error("bad mesh key")
                val pfd = Builder()
                    .setSession("FIPS Node")
                    .addAddress(address, 128)
                    .addRoute("fd00::", 8)
                    .setMtu(MTU)
                    .setBlocking(true)
                    .addDisallowedApplication(packageName)
                    // A VPN that configures only IPv6 blocks IPv4 for every app
                    // (seen on the emulator: 8.8.8.8 "No route to host" with
                    // FIPS on). Let IPv4 bypass it; we route only fd00::/8.
                    .allowFamily(OsConstants.AF_INET)
                    .establish() ?: error("VPN permission not granted")
                // Rust owns the fd from here and closes it on stop.
                FipsNative.start(nsec, yaml, pfd.detachFd(), NodeSettings(this).helpRoute)
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            if (err == null) {
                _state.value = State.ON
                watchNetwork()
                nearby.start()
                Log.i(TAG, "node up")
            } else {
                Log.w(TAG, "start failed: $err")
                _error.value = err
                _state.value = State.OFF
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            worker = null
        }, "fipsnode-start").also { it.start() }
    }

    private fun stopNode() {
        worker?.join(35_000)
        nearby.stop()
        unwatchNetwork()
        FipsNative.stop()
        _state.value = State.OFF
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            // The calls that mean the attachment moved; not onCapabilitiesChanged,
            // which fires every few seconds on cellular.
            override fun onAvailable(network: Network) = FipsNative.networkChanged()
            override fun onLost(network: Network) = FipsNative.networkChanged()
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = FipsNative.networkChanged()
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onSuccess { networkCallback = cb }
    }

    private fun unwatchNetwork() {
        val cb = networkCallback ?: return
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        networkCallback = null
    }

    override fun onRevoke() {
        stopNode()
        super.onRevoke()
    }

    override fun onDestroy() {
        if (_state.value != State.OFF) stopNode()
        super.onDestroy()
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "FIPS Node", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("FIPS is on")
            .setContentText("This phone is a node on the FIPS mesh")
            .setSmallIcon(R.drawable.ic_mesh)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    enum class State { OFF, STARTING, ON }

    companion object {
        private const val TAG = "FipsVpnService"
        private const val CHANNEL = "fipsnode"
        private const val NOTIFICATION_ID = 1
        /** IPv6's minimum; the node carries at least this much (fipsnode status "mtu"). */
        private const val MTU = 1280
        const val ACTION_START = "com.havenapp.fipsnode.START"
        const val ACTION_STOP = "com.havenapp.fipsnode.STOP"

        private val _state = MutableStateFlow(State.OFF)
        val state: StateFlow<State> = _state
        private val _error = MutableStateFlow<String?>(null)
        val error: StateFlow<String?> = _error

        fun start(context: Context) {
            context.startForegroundService(Intent(context, FipsVpnService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, FipsVpnService::class.java).setAction(ACTION_STOP))
        }
    }
}
