package com.havenapp.fipsnode.nearby

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Find phones nearby. The service that runs the node owns one of these: [start] once the node is up, [stop] when it
 * stops. Every 2 s it looks at the "Find phones nearby" switch ([NearbyPrefs], off by default): while it is on, the
 * lanes advertise the mesh npub and the node's UDP port on the local link and hand what they find to the node
 * ([NearbyEngine.connectLocal]). Turned off, the lanes stop within one tick.
 *
 * Local link only: no address goes on a relay, and none is logged. Only the mesh key is advertised. A nearby link is
 * an ordinary FIPS link: Noise proves the npub, and leaf-only and the node's other rules are unchanged. No own
 * foreground service: it lives inside the node's.
 */
class NearbyRunner(context: Context, private val engine: NearbyEngine) {

    private val context = context.applicationContext

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loop: Job? = null
    private var lanes: List<NearbyLane> = emptyList()
    private var runningAs: String? = null
    private val sightings = ConcurrentHashMap<NearbyLaneKind, List<NearbySighting>>()
    private val dialer = NearbyDialer()
    private val dialing = ConcurrentHashMap.newKeySet<String>()

    @Synchronized
    fun start() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            while (isActive) {
                runCatching { step() }.onFailure { Log.w(TAG, "tick: ${it.message}") }
                delay(TICK_MS)
            }
        }
    }

    /** Stops the lanes and the loop. The runner can be started again. */
    @Synchronized
    fun stop() {
        loop?.cancel()
        loop = null
        stopLanes()
        _snapshot.value = NearbySnapshot()
    }

    /** Stop for good (the service is going away). */
    fun close() {
        stop()
        scope.cancel()
    }

    @Synchronized
    private fun step() {
        if (!NearbyPrefs.isEnabled(context)) {
            if (runningAs != null) stopLanes()
            _snapshot.value = NearbySnapshot()
            return
        }
        if (!NearbyLanes.canFindWifiPeers(context)) {
            stopLanes()
            _snapshot.value = NearbySnapshot(NearbyState.NEEDS_PERMISSION)
            return
        }
        val npub = engine.meshNpub()
        if (npub == null) {
            stopLanes()
            _snapshot.value = NearbySnapshot(NearbyState.WAITING_FOR_NODE)
            return
        }
        if (runningAs != npub) {
            stopLanes()
            val port = engine.udpPort()
            if (port <= 0) {
                _snapshot.value = NearbySnapshot(NearbyState.WAITING_FOR_NODE)
                return
            }
            startLanes(npub, port)
        }
        val seen = sightings.values.flatten()
        val linked = engine.linkedNpubs()
        lanes.forEach { it.linkedNow(linked) }
        for (d in dialer.due(npub, seen, linked, System.currentTimeMillis())) dial(d)
        _snapshot.value = NearbySnapshot(NearbyState.LOOKING, peersOf(seen, linked), lanes.map { it.kind })
    }

    private fun startLanes(npub: String, port: Int) {
        runningAs = npub
        lanes = NearbyLanes.all(context).filter { it.isUsable() }
        for (lane in lanes) {
            runCatching { lane.start(npub, port) { list -> sightings[lane.kind] = list } }
                .onFailure { Log.w(TAG, "${lane.kind} start: ${it.message}") }
        }
        Log.i(TAG, "looking on ${lanes.map { it.kind }}")
    }

    private fun stopLanes() {
        lanes.forEach { lane -> runCatching { lane.stop() } }
        lanes = emptyList()
        runningAs = null
        sightings.clear()
        dialer.reset()
    }

    /** Off the tick: a dial blocks up to 10 s. Never logs the address. */
    private fun dial(d: NearbyDialer.Dial) {
        if (!dialing.add(d.npub)) return
        scope.launch(Dispatchers.IO) {
            try {
                if (!engine.connectLocal(d.npub, d.address)) Log.w(TAG, "dial ${d.npub.take(12)} on ${d.lane} not taken")
            } finally {
                dialing.remove(d.npub)
            }
        }
    }

    companion object {
        private const val TAG = "Nearby"
        private const val TICK_MS = 2_000L

        private val _snapshot = MutableStateFlow(NearbySnapshot())

        /** What the home screen shows. */
        val snapshot: StateFlow<NearbySnapshot> = _snapshot.asStateFlow()

        /** One row per npub, by its best lane, linked or not. */
        internal fun peersOf(seen: List<NearbySighting>, linked: Set<String>): List<NearbyPeer> =
            seen.groupBy { it.npub }.map { (p, list) -> NearbyPeer(p, list.minOf { it.lane }, p in linked) }.sortedBy { it.npub }
    }
}

enum class NearbyState { OFF, NEEDS_PERMISSION, WAITING_FOR_NODE, LOOKING }

data class NearbyPeer(val npub: String, val lane: NearbyLaneKind, val linked: Boolean)

data class NearbySnapshot(
    val state: NearbyState = NearbyState.OFF,
    val peers: List<NearbyPeer> = emptyList(),
    val lanes: List<NearbyLaneKind> = emptyList(),
)
