package com.havenapp.fipsnode.node

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.system.OsConstants
import android.util.Log
import com.havenapp.fipsnode.AppFiles
import com.havenapp.fipsnode.FipsNative
import com.havenapp.fipsnode.MainActivity
import com.havenapp.fipsnode.R
import com.havenapp.fipsnode.config.NodeConfig
import com.havenapp.fipsnode.config.NodeSettings
import com.havenapp.fipsnode.key.LegacyKeyMigration
import com.havenapp.fipsnode.nearby.FipsControlEngine
import com.havenapp.fipsnode.nearby.NearbyRunner
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Runs the FIPS node behind a VPN for the mesh range only ([TunnelPlan]).
 *
 * Every start and stop runs on one background thread, in order, so a quick
 * off-on-off can never overlap two nodes. The Rust library owns the TUN fd
 * once it is handed over and closes it on stop.
 */
class MeshTunnelService : VpnService() {

    private val lane: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "fipsnode-lane") }
    private var watching: ConnectivityManager.NetworkCallback? = null

    /** Find phones nearby (module :nearby): runs with the node, idle while its own switch is off. No FGS of its own. */
    private val nearby by lazy { NearbyRunner(this, FipsControlEngine(FipsNative::statusJson, FipsNative::control, FipsNative::connectLocal)) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_OFF) {
            lane.execute { bringDown(); stopSelfResult(startId) }
            return START_NOT_STICKY
        }
        // ACTION_ON, or a null intent when Android restarts a sticky service.
        // startForegroundService() needs startForeground() within seconds,
        // whatever happens next.
        showOngoing()
        lane.execute(::bringUp)
        return START_STICKY
    }

    private fun bringUp() {
        if (Node.phase.value == Node.Phase.ON) return
        Node.clearProblem()
        Node.moveTo(Node.Phase.TURNING_ON)
        val why = try {
            val nsec = nodeKey()
            val yaml = AppFiles.configStore(this).load()
            NodeConfig.problem(yaml)?.let { error(it) }
            val address = FipsNative.address(nsec) ?: error("The node key could not be read.")
            val tun = establish(TunnelPlan(address)) ?: error("Android did not allow the VPN. Turn FIPS on again to allow it.")
            // From here Rust owns the fd, also on failure.
            FipsNative.start(nsec, yaml, tun.detachFd(), NodeSettings(this).helpRoute)
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
        if (why == null) {
            Node.moveTo(Node.Phase.ON)
            watchNetwork()
            nearby.start()
            Log.i(TAG, "on")
        } else {
            Log.w(TAG, "start failed: $why")
            FipsNative.stop()
            Node.failed(why)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun bringDown() {
        if (Node.phase.value == Node.Phase.OFF) return
        Node.moveTo(Node.Phase.TURNING_OFF)
        nearby.stop()
        unwatchNetwork()
        FipsNative.stop()
        Node.moveTo(Node.Phase.OFF)
        stopForeground(STOP_FOREGROUND_REMOVE)
        Log.i(TAG, "off")
    }

    /** The node key, or an error the user can act on. Never a fresh key over a damaged one. */
    private fun nodeKey(): String {
        val keys = AppFiles.keyStore(this)
        AppFiles.migrationProblem?.let { error(it) }
        if (AppFiles.migration == LegacyKeyMigration.Result.KEPT_BOTH) {
            error("Two node keys were found. Choose one under Advanced, Node key.")
        }
        return keys.loadOrGenerate().nsec
    }

    private fun establish(plan: TunnelPlan) = Builder().apply {
        setSession(plan.session)
        addAddress(plan.address, plan.addressPrefix)
        plan.routes.forEach { (net, bits) -> addRoute(net, bits) }
        setMtu(plan.mtu)
        setBlocking(true)
        if (plan.excludeSelf) addDisallowedApplication(packageName)
        if (plan.ipv4Bypasses) allowFamily(OsConstants.AF_INET)
    }.establish()

    /** Tell the node when the phone moves between networks, so it rebinds and re-finds peers. */
    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            // Not onCapabilitiesChanged: on cellular it fires every few seconds.
            override fun onAvailable(network: Network) = FipsNative.networkChanged()
            override fun onLost(network: Network) = FipsNative.networkChanged()
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = FipsNative.networkChanged()
        }
        if (runCatching { cm.registerDefaultNetworkCallback(cb) }.isSuccess) watching = cb
    }

    private fun unwatchNetwork() {
        val cb = watching ?: return
        watching = null
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
    }

    override fun onRevoke() {
        // Another VPN took over, or the user turned us off in Settings.
        lane.execute { bringDown(); stopSelf() }
    }

    override fun onDestroy() {
        lane.execute { bringDown(); nearby.close() }
        lane.shutdown()
        super.onDestroy()
    }

    private fun showOngoing() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "FIPS Node", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while this phone is a node on the FIPS mesh"
            setShowBadge(false)
        })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val off = PendingIntent.getService(
            this, 1, Intent(this, MeshTunnelService::class.java).setAction(ACTION_OFF), PendingIntent.FLAG_IMMUTABLE,
        )
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_node)
            .setColor(0xFF5AB7E0.toInt())
            .setContentTitle("FIPS is on")
            .setContentText("This phone is a node on the mesh")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Turn off", off).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    companion object {
        private const val TAG = "MeshTunnel"
        private const val CHANNEL = "fipsnode"
        private const val NOTIFICATION_ID = 1
        const val ACTION_ON = "com.havenapp.fipsnode.ON"
        const val ACTION_OFF = "com.havenapp.fipsnode.OFF"
    }
}
