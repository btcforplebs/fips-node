package com.havenapp.fipsnode.node

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The one switch, as the rest of the app sees it. [MeshTunnelService] is
 * the only writer; screens read [phase] and [problem] and call [turnOn] /
 * [turnOff].
 */
object Node {
    enum class Phase { OFF, TURNING_ON, ON, TURNING_OFF }

    private val _phase = MutableStateFlow(Phase.OFF)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** Why the last start failed, in words for the user; cleared on the next start. */
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    /** Off or on, with no change under way. */
    val settled: Boolean get() = _phase.value == Phase.OFF || _phase.value == Phase.ON

    /** Call only after VpnService.prepare() returned null or the user said yes. */
    fun turnOn(context: Context) {
        // Show the change at once; the service confirms ON or reports a problem.
        if (_phase.value == Phase.OFF) { _problem.value = null; _phase.value = Phase.TURNING_ON }
        context.startForegroundService(Intent(context, MeshTunnelService::class.java).setAction(MeshTunnelService.ACTION_ON))
    }

    fun turnOff(context: Context) {
        if (_phase.value == Phase.OFF) return
        _phase.value = Phase.TURNING_OFF
        context.startService(Intent(context, MeshTunnelService::class.java).setAction(MeshTunnelService.ACTION_OFF))
    }

    internal fun moveTo(next: Phase) { _phase.value = next }
    internal fun failed(why: String) { _problem.value = why; _phase.value = Phase.OFF }
    internal fun clearProblem() { _problem.value = null }
}
